/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import net.gsantner.markor.activity.AppLockManager;
import net.gsantner.markor.model.AppSettings;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;

/** Worker-only first write phase. Not called by UI until mixed installation
 * and recovery are implemented. Never removes the pending marker. */
final class KnowledgePortableRestorePrepare {
    private KnowledgePortableRestorePrepare() { }

    static JSONObject prepare(final Context context, final KnowledgeMigrationPackage.Verified verified,
            final Uri destination, final KnowledgePortableRestorePreview preview,
            final String confirmedPackageSha, final boolean confirmed,
            final KnowledgeWorkspaceOperations.Access access) throws IOException, JSONException {
        if (!confirmed || preview == null || preview.pending || confirmedPackageSha == null
                || !confirmedPackageSha.equals(preview.packageSha)
                || !confirmedPackageSha.matches("[0-9a-f]{64}")) {
            throw new IOException("Explicit coordinated restore confirmation required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            requireRoot(context, destination, preview, access);
            if (!confirmedPackageSha.equals(KnowledgePortablePackageBinding.digest(verified, access))) {
                throw new IOException("Confirmed package changed");
            }
            preview.recheck(context, verified, destination, access);
            if (preview.notebook.conflicts != 0 || preview.privateData.conflicts != 0) {
                throw new IOException("Restore conflicts require resolution");
            }
            final String text = KnowledgePortableJournalText.read(verified, preview.journalSha256, access);
            final File root = requireRoot(context, destination, preview, access);
            final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(
                    context.getNoBackupFilesDir(), root);
            if (route.status != KnowledgeWorkspaceRoute.Status.SCOPED || route.workspace == null
                    || !preview.workspace.equals(route.workspace.getAbsolutePath()) || route.workspace.exists()) {
                throw new IOException("Fresh scoped destination required");
            }
            final JSONObject result = KnowledgePythonBridge.portableJournalPrepareCoordinated(
                    context, preview.workspace, text, preview.journalSha256, confirmedPackageSha);
            final File current = requireRoot(context, destination, preview, access);
            if (!"dpksys.backup.v1".equals(result.getString("protocol"))
                    || !"coordinated_pending".equals(result.getString("status"))
                    || !preview.journalSha256.equals(result.getString("sha256"))
                    || !preview.head.equals(result.getString("head"))
                    || preview.count != result.getInt("count")
                    || !confirmedPackageSha.equals(result.getString("package_sha256"))
                    || !preview.workspace.equals(KnowledgeWorkspaceRoute.pendingRecoveryPath(
                            context.getNoBackupFilesDir(), current).getAbsolutePath())) {
                throw new IOException("Coordinated restore outcome requires inspection");
            }
            return result;
        }
    }

    static File requireRoot(final Context context, final Uri destination,
            final KnowledgePortableRestorePreview preview, final KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        KnowledgePortableWorkspacePlan.requireEpoch(preview.selectionEpoch);
        if (access == null || !access.allowed() || AppLockManager.needsAuthentication(context)) {
            throw new IOException("Restore approval expired");
        }
        final File root = KnowledgePortableSafRoot.requireSelectedRoot(context, destination,
                AppSettings.get(context).getNotebookDirectory());
        if (!preview.rootKey.equals(KnowledgeWorkspaceRoute.rootKey(root))) {
            throw new IOException("Selected notebook changed");
        }
        return root;
    }
}
