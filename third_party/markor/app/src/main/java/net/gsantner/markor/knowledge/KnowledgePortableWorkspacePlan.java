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
    final boolean missingJournal;

    private KnowledgePortableWorkspacePlan(final String workspace, final String hash,
            final String rootKey, final long selectionEpoch, final boolean pending, final String packageSha,
            final boolean missingJournal) {
        this.missingJournal = missingJournal;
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
        return inspectMode(verified, privateDirectory, selectedRoot, confirmedRootKey, expectedEpoch, false, () -> true);
    }

    /** Reconstruct only from a freshly authenticated package and a matching
     * blocked destination. A missing journal is allowed only in an exact early-reservation layout. */
    static KnowledgePortableWorkspacePlan inspectPending(
            final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot, final String confirmedRootKey, final long expectedEpoch) throws IOException {
        return inspectMode(verified, privateDirectory, selectedRoot, confirmedRootKey, expectedEpoch, true, () -> true);
    }

    static KnowledgePortableWorkspacePlan inspectMode(
            final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot, final String confirmedRootKey, final long expectedEpoch,
            final boolean pending,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        requireEpoch(expectedEpoch);
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)
                || !KnowledgeWorkspaceRoute.rootKey(selectedRoot).equals(confirmedRootKey)) {
            throw new IOException("Portable workspace requires exact root confirmation");
        }
        final String packageSha = KnowledgePortablePackageBinding.digest(verified, access);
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
            KnowledgeWorkspaceOperations.requireReadAccess(access);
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
        final String hash = checkHash(source, journal.bytes, access);
        if (!hash.equals(journal.sha256)) throw new IOException("Staged journal changed");
        boolean missingJournal = false;
        if (pending) {
            final File scoped = KnowledgeWorkspaceRoute.pendingRecoveryPath(privateDirectory, selectedRoot);
            if (!workspace.equals(scoped.getAbsolutePath())) throw new IOException("Pending route changed");
            final File marker = new File(scoped.getParentFile(),
                    scoped.getName() + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
            KnowledgePortableRestoreFiles.requireMarker(marker, hash, packageSha);
            final File installed = new File(scoped, "data/formal/journal.jsonl");
            if (!present(installed)) {
                requireEarlyLayout(scoped);
                missingJournal = true;
            } else if (!KnowledgePortableNotebookPlan.matches(installed, journal,
                    () -> access.allowed() && KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch))) {
                throw new IOException("Installed pending journal changed");
            }
            KnowledgePortableRestoreFiles.requireMarker(marker, hash, packageSha);
        } else if (!workspace.equals(session.requirePath(selectedRoot)) || new File(workspace).exists()) {
            throw new IOException("Destination changed during inspection");
        }
        requireEpoch(expectedEpoch);
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        return new KnowledgePortableWorkspacePlan(workspace, hash, confirmedRootKey, expectedEpoch, pending, packageSha, missingJournal);
    }

    void recheck(final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot) throws IOException {
        recheck(verified, privateDirectory, selectedRoot, () -> true);
    }

    void recheck(final KnowledgeMigrationPackage.Verified verified, final File privateDirectory,
            final File selectedRoot, final KnowledgeWorkspaceOperations.Access access) throws IOException {
        final KnowledgePortableWorkspacePlan current =
                inspectMode(verified, privateDirectory, selectedRoot, rootKey, selectionEpoch, pending, access);
        if (!workspace.equals(current.workspace) || !journalSha256.equals(current.journalSha256)
                || missingJournal != current.missingJournal || !packageSha.equals(current.packageSha)) {
            throw new IOException("Portable workspace preview changed");
        }
    }

    // File.exists alone hides dangling links and unreadable parent listings.
    private static boolean present(final File file) throws IOException {
        if (!file.equals(file.getCanonicalFile())) throw new IOException("Pending path redirected");
        final File parent = file.getParentFile();
        if (parent == null) throw new IOException("Pending parent unavailable");
        if (!parent.exists()) return false;
        final String[] names = parent.list();
        if (names == null) throw new IOException("Pending parent unavailable");
        final boolean listed = java.util.Arrays.asList(names).contains(file.getName());
        if (listed != file.exists()) throw new IOException("Pending path unavailable or changed");
        return listed;
    }

    private static void requireEarlyLayout(final File scoped) throws IOException {
        final File data = new File(scoped, "data");
        final File formal = new File(data, "formal");
        final File lock = new File(formal, ".journal.jsonl.lock");
        requireOnly(scoped, "data");
        requireOnly(data, "formal");
        requireOnly(formal, lock.getName());
        if (present(lock) && (!lock.isFile() || lock.length() != 0)) {
            throw new IOException("Invalid pending journal lock");
        }
    }

    private static void requireOnly(final File directory, final String allowed) throws IOException {
        if (!present(directory)) return;
        final String[] names = directory.list();
        if (names == null || !directory.isDirectory()) throw new IOException("Invalid pending directory");
        for (String name : names) {
            if (!allowed.equals(name) || !present(new File(directory, name))) {
                throw new IOException("Unexpected pending workspace contents");
            }
        }
    }

    static void requireEpoch(final long expectedEpoch) throws IOException {
        if (Thread.currentThread().isInterrupted()
                || !KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)) {
            throw new IOException("Selected notebook confirmation expired");
        }
    }

    private static String checkHash(final File source, final long expected,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long total = 0;
            try (FileInputStream input = new FileInputStream(source)) {
                final byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    KnowledgeWorkspaceOperations.requireReadAccess(access);
                    if (count > expected - total) {
                        throw new IOException("Staged journal changed or inspection cancelled");
                    }
                    digest.update(buffer, 0, count);
                    total += count;
                }
            }
            KnowledgeWorkspaceOperations.requireReadAccess(access);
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
