/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;

/** Restart recovery entry point. Caller must freshly authenticate the ZIP,
 * obtain a new root/epoch and display the pending preview before confirmation.
 * Repairs missing journal publication only; no deletion, settings or activation. */
final class KnowledgePortableRestoreResume {
    private KnowledgePortableRestoreResume() { }

    static KnowledgePortableRestorePreview inspect(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final String confirmedRootKey, final long expectedEpoch) throws IOException, JSONException {
        return KnowledgePortableRestorePreview.inspectPending(context, verified, destination,
                confirmedRootKey, expectedEpoch);
    }

    static KnowledgePortableRestorePreview inspect(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final String confirmedRootKey, final long expectedEpoch,
            final KnowledgeWorkspaceOperations.Access access) throws IOException, JSONException {
        return KnowledgePortableRestorePreview.inspectPending(context, verified, destination,
                confirmedRootKey, expectedEpoch, access);
    }

    static KnowledgePortableRestoreFiles.Result resume(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final KnowledgePortableRestorePreview preview, final String confirmedPackageSha,
            final boolean confirmed, final KnowledgeWorkspaceOperations.Access access)
            throws IOException, JSONException {
        if (!confirmed || preview == null || !preview.pending || confirmedPackageSha == null
                || !confirmedPackageSha.equals(preview.packageSha) || access == null || !access.allowed()) {
            throw new IOException("Explicit pending restore confirmation required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            preview.recheck(context, verified, destination, access);
            if (preview.notebook.conflicts != 0 || preview.privateData.conflicts != 0) {
                throw new IOException("Restore conflicts require resolution");
            }
            KnowledgePortableRestorePreview ready = preview;
            if (preview.missingJournal) {
                final String text = KnowledgePortableJournalText.read(verified, preview.journalSha256, access);
                final File root = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
                if (!preview.workspace.equals(KnowledgeWorkspaceRoute.pendingRecoveryPath(
                        context.getNoBackupFilesDir(), root).getAbsolutePath())) {
                    throw new IOException("Pending restore route changed");
                }
                final JSONObject result = KnowledgePythonBridge.portableJournalRepairCoordinated(
                        context, preview.workspace, text, preview.journalSha256, confirmedPackageSha);
                KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
                if (!"dpksys.backup.v1".equals(result.getString("protocol"))
                        || !"coordinated_pending".equals(result.getString("status"))
                        || !preview.journalSha256.equals(result.getString("sha256"))
                        || !preview.head.equals(result.getString("head"))
                        || preview.count != result.getInt("count")
                        || !confirmedPackageSha.equals(result.getString("package_sha256"))) {
                    throw new IOException("Repaired journal outcome requires inspection");
                }
                ready = inspect(context, verified, destination, preview.rootKey, preview.selectionEpoch, access);
                preview.requireAfterRepair(ready);
            }
            return KnowledgePortableRestoreFiles.install(context, verified, destination, ready,
                    confirmedPackageSha, confirmed, access);
        }
    }
}
