/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Read-only workspace routing policy for a selected canonical vault.
 * The legacy journal is never claimed from the last indexed root, nor copied.
 * A future explicit owner-confirmed binding must persist the exact root digest
 * before routing any existing legacy data. No directories are created here.
 */
final class KnowledgeWorkspaceRoute {
    static final String LEGACY = "knowledge_workspace_v1";
    static final String NAMESPACES = "knowledge_workspaces_v2";
    static final String OWNER = "knowledge_workspace_v1.owner";
    static final String RESTORE_PENDING_SUFFIX = ".restore-pending";

    enum Status { SCOPED, LEGACY_BOUND, LEGACY_UNBOUND, RESTORE_PENDING, UNAVAILABLE }

    static final class Selection {
        final Status status;
        final File workspace;

        Selection(final Status status, final File workspace) {
            this.status = status;
            this.workspace = workspace;
        }
    }

    private KnowledgeWorkspaceRoute() { }

    static String rootKey(final File root) throws IOException {
        final File canonical = KnowledgeVaultBinding.capture(root);
        if (canonical == null || !canonical.isDirectory()) {
            throw new IOException("Selected vault unavailable");
        }
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getPath().getBytes(StandardCharsets.UTF_8));
            final StringBuilder key = new StringBuilder(64);
            for (byte b : digest) {
                key.append(Character.forDigit((b >>> 4) & 15, 16));
                key.append(Character.forDigit(b & 15, 16));
            }
            return key.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("Root digest unavailable", impossible);
        }
    }

    static Selection inspect(final File privateDirectory, final File selectedRoot) {
        return inspect(privateDirectory, selectedRoot, false);
    }

    /** Recovery-only route: never grants normal workspace activation. */
    static File pendingRecoveryPath(final File privateDirectory, final File selectedRoot)
            throws IOException {
        if (inspect(privateDirectory, selectedRoot).status != Status.RESTORE_PENDING) {
            throw new IOException("No pending restore");
        }
        final Selection underlying = inspect(privateDirectory, selectedRoot, true);
        if (underlying.status != Status.SCOPED || underlying.workspace == null) {
            throw new IOException("Pending restore has conflicting workspace authority");
        }
        return underlying.workspace;
    }

    private static Selection inspect(final File privateDirectory, final File selectedRoot,
            final boolean recoveryOnly) {
        try {
            if (privateDirectory == null) return unavailable();
            final File base = privateDirectory.getCanonicalFile();
            if (!base.isDirectory()) return unavailable();
            final File root = KnowledgeVaultBinding.capture(selectedRoot);
            if (root == null || !root.isDirectory()
                    || contains(base, root) || contains(root, base)) return unavailable();
            final String key = rootKey(root);
            final File legacy = exactChild(base, LEGACY);
            final File owner = exactChild(base, OWNER);
            final File namespaces = exactChild(base, NAMESPACES);
            final File scoped = exactChild(namespaces, key);
            if ((namespaces.exists() && !namespaces.isDirectory())
                    || (scoped.exists() && !scoped.isDirectory())
                    || (legacy.exists() && !legacy.isDirectory())) return unavailable();
            final File pending = exactChild(namespaces, key + RESTORE_PENDING_SUFFIX);
            if (!recoveryOnly) {
                if (pending.exists()) return new Selection(Status.RESTORE_PENDING, null);
            } else if (!pending.exists()) return unavailable();
            if (owner.exists()) {
                final String bound = readOwner(owner);
                if (bound.equals(key)) {
                    // Neither silently recreate missing authority nor pick
                    // between two stores for the same selected root.
                    if (!legacy.isDirectory() || scoped.exists()) return unavailable();
                    return new Selection(Status.LEGACY_BOUND, legacy);
                }
                return new Selection(Status.SCOPED, scoped);
            }
            if (legacy.exists()) {
                final String[] entries = legacy.list();
                if (entries == null) return unavailable();
                // Even a derived-only existing workspace is ambiguous.
                // No inference from index metadata or the selected preference.
                if (entries.length != 0) return new Selection(Status.LEGACY_UNBOUND, null);
            }
            return new Selection(Status.SCOPED, scoped);
        } catch (IOException | SecurityException invalid) {
            return unavailable();
        }
    }

    private static boolean contains(final File parent, final File child) {
        final String path = parent.getPath();
        final String prefix = path.endsWith(File.separator) ? path : path + File.separator;
        return parent.equals(child) || child.getPath().startsWith(prefix);
    }

    private static File exactChild(final File parent, final String name) throws IOException {
        final File child = new File(parent, name);
        if (!child.equals(child.getCanonicalFile())) {
            throw new IOException("Workspace path is redirected");
        }
        return child;
    }

    private static String readOwner(final File marker) throws IOException {
        if (!marker.isFile() || marker.length() != 64) {
            throw new IOException("Invalid workspace binding");
        }
        final byte[] bytes = new byte[64];
        try (FileInputStream in = new FileInputStream(marker)) {
            int offset = 0;
            while (offset < bytes.length) {
                final int count = in.read(bytes, offset, bytes.length - offset);
                if (count < 0) throw new IOException("Truncated workspace binding");
                offset += count;
            }
            if (in.read() != -1) throw new IOException("Oversized workspace binding");
        }
        final String value = new String(bytes, StandardCharsets.US_ASCII);
        if (!value.matches("[0-9a-f]{64}")) throw new IOException("Invalid workspace binding");
        return value;
    }

    private static Selection unavailable() {
        return new Selection(Status.UNAVAILABLE, null);
    }
}
