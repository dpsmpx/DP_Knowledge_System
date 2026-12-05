/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Canonical digest of every authenticated manifest entry, not ZIP metadata.
 * Entries are sorted; fields cannot contain separators. No file reads/writes. */
final class KnowledgePortablePackageBinding {
    private KnowledgePortablePackageBinding() { }

    static String digest(final KnowledgeMigrationPackage.Verified verified) throws IOException {
        return digest(verified, () -> true);
    }

    static String digest(final KnowledgeMigrationPackage.Verified verified,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)) {
            throw new IOException("Portable package required");
        }
        return verified.portableBinding(access);
    }

    /** Called only by the owning Verified instance; no filesystem results cached. */
    static String compute(final KnowledgeMigrationPackage.Verified verified,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((verified.format + "\n").getBytes(StandardCharsets.UTF_8));
            // Different package family, stable across decrypt/reopen of the same
            // authenticated daily payload; never re-encrypt synthetic settings.
            if (verified.dailyBackup)
                digest.update("dpks-daily-backup-restore-v1\n".getBytes(StandardCharsets.UTF_8));
            final List<KnowledgeMigrationPackage.Entry> entries = new ArrayList<>(verified.entries);
            entries.sort(Comparator.comparing(e -> e.path));
            final Set<String> seen = new HashSet<>();
            for (KnowledgeMigrationPackage.Entry e : entries) {
                KnowledgeWorkspaceOperations.requireReadAccess(access);
                if (!KnowledgeMigrationPackage.validPath(e.path)
                        || !seen.add(e.path) || e.bytes < 0 || e.sha256 == null
                        || !e.sha256.matches("[0-9a-f]{64}") || e.kind == null
                        || !e.kind.matches("open|opaque|trained|encrypted")) {
                    throw new IOException("Invalid portable package binding");
                }
                digest.update((e.path + "\n" + e.kind + "\n" + e.bytes + "\n" + e.sha256 + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            final StringBuilder out = new StringBuilder(64);
            for (byte b : digest.digest()) {
                out.append(Character.forDigit((b >>> 4) & 15, 16));
                out.append(Character.forDigit(b & 15, 16));
            }
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }
}
