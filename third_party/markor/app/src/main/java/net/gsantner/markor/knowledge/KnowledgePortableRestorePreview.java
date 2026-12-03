/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;

import net.gsantner.markor.model.AppSettings;
import net.gsantner.markor.activity.AppLockManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

/** Read-only portable restore preflight. No UI, install, root selection or
 * migration side effects. Write coordination remains a separate gate.
 */
final class KnowledgePortableRestorePreview {
    final String rootKey;
    final String journalSha256;
    final String head;
    final int count;
    final KnowledgePortableNotebookPlan notebook;
    final KnowledgePortablePrivatePlan privateData;
    final KnowledgePortableSourceReport sources;
    final String workspace;
    final long selectionEpoch;
    final boolean pending;
    final boolean missingJournal;
    final String packageSha;

    private KnowledgePortableRestorePreview(final String rootKey,
            final KnowledgePortableWorkspacePlan plan, final String head, final int count,
            final long selectionEpoch, final KnowledgePortableNotebookPlan notebook,
            final KnowledgePortablePrivatePlan privateData, final KnowledgePortableSourceReport sources,
            final boolean pending) {
        this.pending = pending;
        this.missingJournal = plan.missingJournal;
        this.packageSha = plan.packageSha;
        this.selectionEpoch = selectionEpoch;
        this.rootKey = rootKey;
        this.journalSha256 = plan.journalSha256;
        this.workspace = plan.workspace;
        this.head = head;
        this.count = count;
        this.notebook = notebook;
        this.privateData = privateData;
        this.sources = sources;
    }

    static KnowledgePortableRestorePreview inspect(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final String confirmedRootKey, final long expectedEpoch) throws IOException, JSONException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            return inspectLocked(context, verified, destination, confirmedRootKey, expectedEpoch, false);
        }
    }

    static KnowledgePortableRestorePreview inspectPending(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final String confirmedRootKey, final long expectedEpoch) throws IOException, JSONException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            return inspectLocked(context, verified, destination, confirmedRootKey, expectedEpoch, true);
        }
    }

    private static KnowledgePortableRestorePreview inspectLocked(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final String confirmedRootKey, final long expectedEpoch, final boolean pending) throws IOException, JSONException {
        requireAccess(context, expectedEpoch);
        final File root = KnowledgePortableSafRoot.requireSelectedRoot(context, destination,
                AppSettings.get(context).getNotebookDirectory());
        final KnowledgePortableWorkspacePlan plan = pending
                ? KnowledgePortableWorkspacePlan.inspectPending(
                        verified, context.getNoBackupFilesDir(), root, confirmedRootKey, expectedEpoch)
                : KnowledgePortableWorkspacePlan.inspect(
                        verified, context.getNoBackupFilesDir(), root, confirmedRootKey, expectedEpoch);
        final String text = KnowledgePortableJournalText.read(verified, plan.journalSha256);
        requireAccess(context, expectedEpoch);
        final JSONObject result = KnowledgePythonBridge.portableJournalValidate(context,
                text, plan.journalSha256, KnowledgePortableSourceReport.manifest(verified));
        final String head = result.getString("head");
        final int count = result.getInt("count");
        final KnowledgePortableSourceReport sources = KnowledgePortableSourceReport.parse(result);
        if (!"dpksys.portable_sources.v1".equals(result.getString("protocol"))
                || !plan.journalSha256.equals(result.getString("sha256"))
                || count < 1 || head.isEmpty() || !head.startsWith("J:")) {
            throw new IOException("Invalid portable journal validation response");
        }
        final KnowledgePortableNotebookPlan notebook = KnowledgePortableNotebookPlan.inspect(
                verified, root, () -> KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)
                        && !AppLockManager.needsAuthentication(context));
        final KnowledgePortablePrivatePlan privateData = KnowledgePortablePrivatePlan.inspect(
                context, verified, root, () -> KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)
                        && !AppLockManager.needsAuthentication(context));
        final File current = KnowledgePortableSafRoot.requireSelectedRoot(context, destination,
                AppSettings.get(context).getNotebookDirectory());
        plan.recheck(verified, context.getNoBackupFilesDir(), current);
        requireAccess(context, expectedEpoch);
        return new KnowledgePortableRestorePreview(confirmedRootKey, plan, head, count, expectedEpoch, notebook, privateData, sources, pending);
    }

    private static void requireAccess(final Context context, final long expectedEpoch) throws IOException {
        KnowledgePortableWorkspacePlan.requireEpoch(expectedEpoch);
        if (AppLockManager.needsAuthentication(context)) throw new IOException("App access locked");
    }

    void recheck(final Context context, final KnowledgeMigrationPackage.Verified verified,
            final Uri destination) throws IOException, JSONException {
        final KnowledgePortableRestorePreview current = pending
                ? inspectPending(context, verified, destination, rootKey, selectionEpoch)
                : inspect(context, verified, destination, rootKey, selectionEpoch);
        requireSame(current, missingJournal);
    }

    /** Only the explicitly repaired journal state may change. */
    void requireAfterRepair(final KnowledgePortableRestorePreview current) throws IOException {
        if (!pending || !missingJournal) throw new IOException("Missing journal confirmation required");
        requireSame(current, false);
    }

    private void requireSame(final KnowledgePortableRestorePreview current,
            final boolean expectedMissing) throws IOException {
        if (!rootKey.equals(current.rootKey) || selectionEpoch != current.selectionEpoch
                || expectedMissing != current.missingJournal || !workspace.equals(current.workspace) || !head.equals(current.head)
                || count != current.count || !journalSha256.equals(current.journalSha256)
                || pending != current.pending || !packageSha.equals(current.packageSha)) {
            throw new IOException("Portable restore preview changed");
        }
        notebook.requireUnchanged(current.notebook);
        privateData.requireUnchanged(current.privateData);
        sources.requireUnchanged(current.sources);
    }
}
