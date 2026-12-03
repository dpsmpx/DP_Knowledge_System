/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import net.gsantner.markor.model.AppSettings;
import net.gsantner.markor.activity.AppLockManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

/** Worker-only recovery coordinator. No UI, automatic cleanup or activation. */
final class KnowledgePendingRestore {
    private KnowledgePendingRestore() { }

    private static File requireRoot(final Context context, final String confirmedRootKey,
            final long expectedEpoch) throws IOException {
        KnowledgePortableWorkspacePlan.requireEpoch(expectedEpoch);
        if (AppLockManager.needsAuthentication(context)) throw new IOException("App access locked");
        final File root = KnowledgeVaultBinding.capture(
                AppSettings.get(context).getNotebookDirectory());
        if (!KnowledgeWorkspaceRoute.rootKey(root).equals(confirmedRootKey)) {
            throw new IOException("Selected notebook changed");
        }
        return root;
    }

    static JSONObject inspect(final Context context, final String confirmedRootKey, final long expectedEpoch)
            throws IOException, JSONException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final File root = requireRoot(context, confirmedRootKey, expectedEpoch);
            final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(
                    context.getNoBackupFilesDir(), root);
            final JSONObject report = KnowledgePythonBridge.portableRestorePendingInspect(
                    context, workspace.getAbsolutePath());
            requireRoot(context, confirmedRootKey, expectedEpoch);
            if (!workspace.equals(KnowledgeWorkspaceRoute.pendingRecoveryPath(
                    context.getNoBackupFilesDir(), root))) {
                throw new IOException("Pending restore route changed");
            }
            return report;
        }
    }

    static JSONObject finish(final Context context, final String confirmedRootKey, final long expectedEpoch,
            final String sha256, final String head, final int count, final boolean confirmed)
            throws IOException, JSONException {
        if (!confirmed || sha256 == null || !sha256.matches("[0-9a-f]{64}")
                || head == null || !head.startsWith("J:") || count < 1) {
            throw new IOException("Explicit complete restore confirmation required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final File root = requireRoot(context, confirmedRootKey, expectedEpoch);
            final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(
                    context.getNoBackupFilesDir(), root);
            final JSONObject report = inspect(context, confirmedRootKey, expectedEpoch);
            if (!"dpksys.backup.v1".equals(report.getString("protocol"))
                    || !"ready".equals(report.getString("status"))
                    || !sha256.equals(report.getString("sha256"))
                    || !head.equals(report.getString("head")) || count != report.getInt("count")
                    || !workspace.equals(KnowledgeWorkspaceRoute.pendingRecoveryPath(
                            context.getNoBackupFilesDir(), requireRoot(context, confirmedRootKey, expectedEpoch)))) {
                throw new IOException("Pending restore confirmation changed");
            }
            final JSONObject finished = KnowledgePythonBridge.portableRestorePendingFinish(
                    context, workspace.getAbsolutePath(), sha256, head, count);
            final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(
                    context.getNoBackupFilesDir(), requireRoot(context, confirmedRootKey, expectedEpoch));
            if (!"finished".equals(finished.getString("status"))
                    || !sha256.equals(finished.getString("sha256"))
                    || !head.equals(finished.getString("head")) || count != finished.getInt("count")
                    || route.status != KnowledgeWorkspaceRoute.Status.SCOPED
                    || !workspace.equals(route.workspace)) {
                throw new IOException("Recovery outcome requires inspection");
            }
            return finished;
        }
    }
}
