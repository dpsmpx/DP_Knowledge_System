/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Read-only destination plan for the authenticated single-vault journal.
 * Not an authorization to write: the journal chain must still be verified
 * through the existing restore preview/commit and all writers coordinated.
 */
final class KnowledgePortableWorkspacePlan {
    final String workspace;
    final String journalSha256;
    private final String rootKey;
    private final long selectionEpoch;
    private final boolean pending;
    final String packageSha;

    private KnowledgePortableWorkspacePlan(final String workspace, final String hash,
            final String rootKey, final long selectionEpoch, final boolean pending, final String packageSha) {
        this.pending = pending;
        this.packageSha = packageSha;
        this.selectionEpoch = selectionEpoch;
        this.workspace = workspace;
        this.journalSha256 = hash;
        this.rootKey = rootKey;
    }

    static KnowledgePortableWorkspacePlan inspect(
            final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot, final String confirmedRootKey, final long expectedEpoch) throws IOException {
        return inspectMode(verified, privateDirectory, selectedRoot, confirmedRootKey, expectedEpoch, false);
    }

    /** Reconstruct only from a freshly authenticated package and a matching
     * blocked destination. A missing or corrupt installed journal is refused. */
    static KnowledgePortableWorkspacePlan inspectPending(
            final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot, final String confirmedRootKey, final long expectedEpoch) throws IOException {
        return inspectMode(verified, privateDirectory, selectedRoot, confirmedRootKey, expectedEpoch, true);
    }

    private static KnowledgePortableWorkspacePlan inspectMode(
            final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot, final String confirmedRootKey, final long expectedEpoch,
            final boolean pending) throws IOException {
        requireEpoch(expectedEpoch);
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)
                || !KnowledgeWorkspaceRoute.rootKey(selectedRoot).equals(confirmedRootKey)) {
            throw new IOException("Portable workspace requires exact root confirmation");
        }
        final String packageSha = KnowledgePortablePackageBinding.digest(verified);
        final KnowledgeWorkspaceSession session = pending ? null :
                KnowledgeWorkspaceSession.open(privateDirectory, selectedRoot);
        final String workspace = pending
                ? KnowledgeWorkspaceRoute.pendingRecoveryPath(privateDirectory, selectedRoot).getAbsolutePath()
                : session.requirePath(selectedRoot);
        // Never merge into a live workspace, even if its journal happens to be empty.
        if (!pending && new File(workspace).exists()) {
            throw new IOException("Portable journal requires a fresh workspace");
        }
        KnowledgeMigrationPackage.Entry journal = null;
        for (final KnowledgeMigrationPackage.Entry entry : verified.entries) {
            if (KnowledgeMigrationPackage.PORTABLE_JOURNAL.equals(entry.path)) {
                if (journal != null) throw new IOException("Duplicate portable journal");
                journal = entry;
            }
        }
        if (journal == null || journal.bytes < 1
                || journal.bytes > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES) {
            throw new IOException("Missing or invalid portable journal");
        }
        final File source = verified.stagedFile(journal);
        final String hash = checkHash(source, journal.bytes);
        if (!hash.equals(journal.sha256)) throw new IOException("Staged journal changed");
        if (pending) {
            final File scoped = KnowledgeWorkspaceRoute.pendingRecoveryPath(privateDirectory, selectedRoot);
            if (!workspace.equals(scoped.getAbsolutePath())) throw new IOException("Pending route changed");
            final File marker = new File(scoped.getParentFile(),
                    scoped.getName() + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
            KnowledgePortableRestoreFiles.requireMarker(marker, hash, packageSha);
            if (!KnowledgePortableNotebookPlan.matches(new File(scoped, "data/formal/journal.jsonl"),
                    journal, () -> KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch))) {
                throw new IOException("Installed pending journal missing or changed");
            }
            KnowledgePortableRestoreFiles.requireMarker(marker, hash, packageSha);
        } else if (!workspace.equals(session.requirePath(selectedRoot)) || new File(workspace).exists()) {
            throw new IOException("Destination changed during inspection");
        }
        requireEpoch(expectedEpoch);
        return new KnowledgePortableWorkspacePlan(workspace, hash, confirmedRootKey, expectedEpoch, pending, packageSha);
    }

    void recheck(final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot) throws IOException {
        final KnowledgePortableWorkspacePlan current =
                inspectMode(verified, privateDirectory, selectedRoot, rootKey, selectionEpoch, pending);
        if (!workspace.equals(current.workspace) || !journalSha256.equals(current.journalSha256)
                || !packageSha.equals(current.packageSha)) {
            throw new IOException("Portable workspace preview changed");
        }
    }

    static void requireEpoch(final long expectedEpoch) throws IOException {
        if (Thread.currentThread().isInterrupted()
                || !KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)) {
            throw new IOException("Selected notebook confirmation expired");
        }
    }

    private static String checkHash(final File source, final long expected) throws IOException {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long total = 0;
            try (FileInputStream input = new FileInputStream(source)) {
                final byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted() || count > expected - total) {
                        throw new IOException("Staged journal changed or inspection cancelled");
                    }
                    digest.update(buffer, 0, count);
                    total += count;
                }
            }
            if (total != expected) throw new IOException("Staged journal changed");
            final StringBuilder hash = new StringBuilder(64);
            for (byte b : digest.digest()) {
                hash.append(Character.forDigit((b >>> 4) & 15, 16));
                hash.append(Character.forDigit(b & 15, 16));
            }
            return hash.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }
}
