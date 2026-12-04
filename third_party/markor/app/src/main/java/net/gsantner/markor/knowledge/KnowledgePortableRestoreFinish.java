/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import net.gsantner.markor.activity.AppLockManager;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;

/** Worker-only activation gate, separate from file installation and UI.
 * Caller must show a fresh completed pending preview and obtain confirmation.
 * Deferred data is never applied here; its omission needs explicit approval. */
final class KnowledgePortableRestoreFinish {
    private KnowledgePortableRestoreFinish() { }

    static JSONObject finish(final Context context, final KnowledgeMigrationPackage.Verified verified,
            final Uri destination, final KnowledgePortableRestorePreview preview,
            final String confirmedPackageSha, final boolean confirmed,
            final boolean confirmedDeferred, final KnowledgeWorkspaceOperations.Access access)
            throws IOException, JSONException {
        if (!confirmed || preview == null || !preview.pending || preview.missingJournal
                || confirmedPackageSha == null || !confirmedPackageSha.equals(preview.packageSha)
                || !confirmedPackageSha.equals(KnowledgePortablePackageBinding.digest(verified, access))) {
            throw new IOException("Explicit completed restore confirmation required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final KnowledgeWorkspaceOperations.Access live = () -> access != null && access.allowed()
                    && KnowledgeWorkspaceOperations.isSelectionCurrent(preview.selectionEpoch)
                    && !AppLockManager.needsAuthentication(context);
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, live);
            requireComplete(preview.notebook, preview.privateData, confirmedDeferred);
            // Full package/source/chain and destination digest recheck, not a cached file-phase result.
            preview.recheck(context, verified, destination, live);
            final File root = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, live);
            final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(context.getNoBackupFilesDir(), root);
            if (!preview.workspace.equals(workspace.getAbsolutePath())) {
                throw new IOException("Pending restore route changed");
            }
            final File marker = new File(workspace.getParentFile(), workspace.getName()
                    + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
            KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, confirmedPackageSha);
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, live);
            final JSONObject result = KnowledgePythonBridge.portableRestoreCoordinatedFinish(
                    context, preview.workspace, preview.journalSha256, preview.head, preview.count, confirmedPackageSha);
            // This is a post-commit check. A failure here requires inspection, not automatic retry.
            final File current = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, live);
            final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(
                    context.getNoBackupFilesDir(), current);
            if (!"dpksys.backup.v1".equals(result.getString("protocol"))
                    || !"coordinated_finished".equals(result.getString("status"))
                    || !preview.journalSha256.equals(result.getString("sha256"))
                    || !preview.head.equals(result.getString("head"))
                    || preview.count != result.getInt("count")
                    || !confirmedPackageSha.equals(result.getString("package_sha256"))
                    || route.status != KnowledgeWorkspaceRoute.Status.SCOPED || route.workspace == null
                    || !preview.workspace.equals(route.workspace.getAbsolutePath())) {
                throw new IOException("Coordinated finish outcome requires inspection");
            }
            return result;
        }
    }

    static void requireComplete(final KnowledgePortableNotebookPlan notebook,
            final KnowledgePortablePrivatePlan privateData, final boolean confirmedDeferred) throws IOException {
        if (notebook == null || privateData == null || notebook.missing != 0 || notebook.conflicts != 0
                || privateData.conflicts != 0) {
            throw new IOException("Restore has missing or conflicting required files");
        }
        for (KnowledgePortablePrivatePlan.Item item : privateData.items) {
            if (!item.databaseDeferred && item.status != KnowledgePortableNotebookPlan.Status.IDENTICAL) {
                throw new IOException("Private restore is incomplete");
            }
        }
        if ((privateData.databaseFiles != 0 || privateData.settingsEntries != 0) && !confirmedDeferred) {
            throw new IOException("Explicit deferred payload acknowledgement required");
        }
    }
}
