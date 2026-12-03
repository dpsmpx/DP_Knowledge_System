/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Explicit one-time legacy owner binding. This is not a migration or a
 * permission grant. Callers must confirm the displayed canonical root and
 * serialize workspace activation with binding; no production caller yet.
 */
final class KnowledgeWorkspaceOwner {
    interface Publisher {
        // Atomically publish the complete file, failing if target exists.
        void publish(File temporary, File target) throws IOException;
    }

    private KnowledgeWorkspaceOwner() { }

    /** Worker-only entry for future owner UI. The selection and access guard
     * must be live, not values captured before the worker entered the queue. */
    static KnowledgeWorkspaceRoute.Selection confirmSelected(final File privateDirectory,
            final File expectedRoot, final String confirmedRootKey, final long expectedEpoch,
            final KnowledgeWorkspaceSession.RootSelection selection,
            final AccessGuard access) throws IOException {
        return confirmSelected(privateDirectory, expectedRoot, confirmedRootKey, expectedEpoch, selection, access,
                (temporary, target) -> {
                    try {
                        // API 21+; link never replaces an existing destination.
                        Os.link(temporary.getPath(), target.getPath());
                    } catch (ErrnoException failure) {
                        throw new IOException("Workspace owner publication failed", failure);
                    }
                });
    }

    interface AccessGuard {
        boolean allowed();
    }

    static KnowledgeWorkspaceRoute.Selection confirmSelected(final File privateDirectory,
            final File expectedRoot, final String confirmedRootKey, final long expectedEpoch,
            final KnowledgeWorkspaceSession.RootSelection selection,
            final AccessGuard access, final Publisher publisher) throws IOException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final File root = KnowledgeVaultBinding.capture(expectedRoot);
            requireCurrent(root, expectedEpoch, selection, access);
            return confirmInternal(privateDirectory, root, confirmedRootKey, publisher,
                    () -> requireCurrent(root, expectedEpoch, selection, access));
        }
    }

    private static void requireCurrent(final File root, final long expectedEpoch,
            final KnowledgeWorkspaceSession.RootSelection selection,
            final AccessGuard access) throws IOException {
        if (Thread.currentThread().isInterrupted() || selection == null || access == null
                || !KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)
                || !access.allowed() || !KnowledgeVaultBinding.matches(root, selection.current())) {
            throw new IOException("Workspace owner confirmation no longer current");
        }
    }

    private interface Recheck {
        void run() throws IOException;
    }

    // Test seam for the low-level atomic no-replace publication primitive.
    // Production callers must use confirmSelected with a live selection.
    static KnowledgeWorkspaceRoute.Selection confirm(final File privateDirectory,
            final File selectedRoot, final String confirmedRootKey,
            final Publisher publisher) throws IOException {
        return confirmInternal(privateDirectory, selectedRoot, confirmedRootKey, publisher, () -> { });
    }

    private static KnowledgeWorkspaceRoute.Selection confirmInternal(final File privateDirectory,
            final File selectedRoot, final String confirmedRootKey,
            final Publisher publisher, final Recheck recheck) throws IOException {
        final File root = KnowledgeVaultBinding.capture(selectedRoot);
        if (privateDirectory == null || root == null || publisher == null
                || !KnowledgeWorkspaceRoute.rootKey(root).equals(confirmedRootKey)) {
            throw new IOException("Workspace owner confirmation does not match");
        }
        final File base = privateDirectory.getCanonicalFile();
        final KnowledgeWorkspaceRoute.Selection before = KnowledgeWorkspaceRoute.inspect(base, root);
        recheck.run();
        if (before.status == KnowledgeWorkspaceRoute.Status.LEGACY_BOUND) return before;
        if (before.status != KnowledgeWorkspaceRoute.Status.LEGACY_UNBOUND) {
            throw new IOException("No unbound legacy workspace");
        }
        final File scoped = new File(new File(base, KnowledgeWorkspaceRoute.NAMESPACES),
                confirmedRootKey);
        final File marker = new File(base, KnowledgeWorkspaceRoute.OWNER);
        if (scoped.exists() || marker.exists()) {
            throw new IOException("Competing workspace or owner");
        }
        final File temporary = File.createTempFile("workspace-owner-", ".tmp", base);
        try {
            try (FileOutputStream stream = new FileOutputStream(temporary)) {
                stream.write(confirmedRootKey.getBytes(StandardCharsets.US_ASCII));
                stream.getFD().sync();
            }
            if (!KnowledgeVaultBinding.matches(root, selectedRoot)
                    || KnowledgeWorkspaceRoute.inspect(base, root).status
                    != KnowledgeWorkspaceRoute.Status.LEGACY_UNBOUND
                    || scoped.exists() || marker.exists()) {
                throw new IOException("Workspace changed before confirmation");
            }
            recheck.run();
            publisher.publish(temporary, marker);
            final KnowledgeWorkspaceRoute.Selection after = KnowledgeWorkspaceRoute.inspect(base, root);
            if (after.status != KnowledgeWorkspaceRoute.Status.LEGACY_BOUND) {
                // Publication may have happened. Never remove or rewrite the marker.
                throw new IOException("Workspace owner outcome requires inspection");
            }
            return after;
        } finally {
            // Only our staging file is eligible for cleanup.
            // A process death may leave an inert temporary file in private storage.
            temporary.delete();
        }
    }
}
