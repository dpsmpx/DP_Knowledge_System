/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import net.gsantner.markor.activity.AppLockManager;
import org.json.JSONException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Internal mixed restore file phase. Never activates the workspace, applies
 * preferences or installs deferred database files. Confirmed pending previews
 * can be reconstructed after restart; partial/conflicting files block retry. */
final class KnowledgePortableRestoreFiles {
    static final class Result {
        final int written, retained, deferredDatabaseFiles, deferredSettingsEntries;
        Result(int written, int retained, int deferredDatabaseFiles, int deferredSettingsEntries) {
            this.written = written;
            this.retained = retained;
            this.deferredDatabaseFiles = deferredDatabaseFiles;
            this.deferredSettingsEntries = deferredSettingsEntries;
        }
    }

    private KnowledgePortableRestoreFiles() { }

    static Result install(final Context context, final KnowledgeMigrationPackage.Verified verified,
            final Uri destination, final KnowledgePortableRestorePreview preview,
            final String confirmedPackageSha, final boolean confirmed,
            final KnowledgeWorkspaceOperations.Access access) throws IOException, JSONException {
        if (!confirmed || preview == null || confirmedPackageSha == null
                || !confirmedPackageSha.equals(preview.packageSha)
                || !confirmedPackageSha.equals(KnowledgePortablePackageBinding.digest(verified))) {
            throw new IOException("Confirmed restore package required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final KnowledgeWorkspaceOperations.Access live = () -> access != null && access.allowed()
                    && KnowledgeWorkspaceOperations.isSelectionCurrent(preview.selectionEpoch)
                    && !AppLockManager.needsAuthentication(context);
            final File root = requirePending(context, destination, preview, confirmedPackageSha, live);
            requireJournal(verified, preview, live);
            final KnowledgePortableNotebookPlan notebook = KnowledgePortableNotebookPlan.inspect(verified, root, live);
            final KnowledgePortablePrivatePlan privateData = KnowledgePortablePrivatePlan.inspect(context, verified, root, live);
            preview.notebook.requireCompatible(notebook, true);
            preview.privateData.requireCompatible(privateData, true);
            if (notebook.conflicts != 0 || privateData.conflicts != 0) {
                throw new IOException("Restore conflicts require resolution");
            }
            final Result copied = installPlanned(verified, root, notebook, privateData, live,
                    () -> requirePending(context, destination, preview, confirmedPackageSha, live), null);
            final File current = requirePending(context, destination, preview, confirmedPackageSha, live);
            final KnowledgePortableNotebookPlan completed = KnowledgePortableNotebookPlan.inspect(verified, current, live);
            final KnowledgePortablePrivatePlan completedPrivate = KnowledgePortablePrivatePlan.inspect(context, verified, current, live);
            notebook.requireCompatible(completed, true);
            privateData.requireCompatible(completedPrivate, true);
            if (completed.missing != 0 || completed.conflicts != 0) {
                throw new IOException("Notebook restore is incomplete");
            }
            for (KnowledgePortablePrivatePlan.Item item : completedPrivate.items) {
                if (!item.databaseDeferred && item.status != KnowledgePortableNotebookPlan.Status.IDENTICAL) {
                    throw new IOException("Private restore is incomplete");
                }
            }
            requireJournal(verified, preview, live);
            requirePending(context, destination, preview, confirmedPackageSha, live);
            return new Result(copied.written, copied.retained, completedPrivate.databaseFiles, completedPrivate.settingsEntries);
        }
    }

    interface PendingGuard { void check() throws IOException; }

    /** The same exclusive-copy loop is exercised with a JVM filesystem writer.
     * Caller holds the workspace monitor and validates complete plans/route.
     * This helper never clears the pending marker or commits preferences. */
    static Result installPlanned(final KnowledgeMigrationPackage.Verified verified, final File root,
            final KnowledgePortableNotebookPlan notebook, final KnowledgePortablePrivatePlan privateData,
            final KnowledgeWorkspaceOperations.Access access, final PendingGuard guard,
            final KnowledgePortableFileInstall.ExclusiveWriter writer) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (!KnowledgeWorkspaceOperations.isHeldByCurrentThread() || guard == null
                || notebook.conflicts != 0 || privateData.conflicts != 0)
            throw new IOException("Confirmed conflict-free file plans required");
        guard.check();
        int written = 0, retained = 0;
        for (KnowledgePortableNotebookPlan.Item item : notebook.items) {
            guard.check();
            if (copy(verified, item.entry, new File(root, item.relative), access, writer)) written++;
            else retained++;
        }
        for (KnowledgePortablePrivatePlan.Item item : privateData.items) {
            if (item.databaseDeferred) continue;
            guard.check();
            if (copy(verified, item.entry, item.target, access, writer)) written++;
            else retained++;
        }
        guard.check();
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        return new Result(written, retained, privateData.databaseFiles, privateData.settingsEntries);
    }

    private static boolean copy(final KnowledgeMigrationPackage.Verified verified,
            final KnowledgeMigrationPackage.Entry entry, final File target,
            final KnowledgeWorkspaceOperations.Access access,
            final KnowledgePortableFileInstall.ExclusiveWriter writer) throws IOException {
        return writer == null
                ? KnowledgePortableFileInstall.install(verified.stagedFile(entry), target, entry, access)
                : KnowledgePortableFileInstall.install(verified.stagedFile(entry), target, entry, access, writer);
    }

    private static File requirePending(final Context context, final Uri destination,
            final KnowledgePortableRestorePreview preview, final String packageSha,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        final File root = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
        final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(context.getNoBackupFilesDir(), root);
        if (!workspace.getAbsolutePath().equals(preview.workspace)) throw new IOException("Restore route changed");
        final File marker = new File(workspace.getParentFile(), workspace.getName()
                + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        requireMarker(marker, preview.journalSha256, packageSha);
        return root;
    }

    static void requireMarker(final File marker, final String journalSha, final String packageSha) throws IOException {
        final byte[] expected = ("v2:" + journalSha + ":" + packageSha).getBytes(StandardCharsets.US_ASCII);
        if (expected.length != 132 || !marker.isFile() || !marker.equals(marker.getCanonicalFile())
                || marker.length() != expected.length) throw new IOException("Invalid mixed restore marker");
        final byte[] actual = new byte[expected.length];
        final long stamp = marker.lastModified();
        try (FileInputStream input = new FileInputStream(marker)) {
            int offset = 0;
            while (offset < actual.length) {
                final int count = input.read(actual, offset, actual.length - offset);
                if (count < 0) throw new IOException("Truncated mixed restore marker");
                offset += count;
            }
            if (input.read() != -1) throw new IOException("Oversized mixed restore marker");
        }
        if (!Arrays.equals(expected, actual) || marker.lastModified() != stamp
                || marker.length() != expected.length || !marker.equals(marker.getCanonicalFile())) {
            throw new IOException("Mixed restore marker changed");
        }
    }

    private static void requireJournal(final KnowledgeMigrationPackage.Verified verified,
            final KnowledgePortableRestorePreview preview, final KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            if (!KnowledgeMigrationPackage.PORTABLE_JOURNAL.equals(entry.path)) continue;
            if (!preview.journalSha256.equals(entry.sha256)
                    || !KnowledgePortableNotebookPlan.matches(verified.stagedFile(entry), entry, access)
                    || !KnowledgePortableNotebookPlan.matches(
                            new File(preview.workspace, "data/formal/journal.jsonl"), entry, access)) {
                throw new IOException("Pending journal changed");
            }
            return;
        }
        throw new IOException("Pending journal not authenticated");
    }
}
