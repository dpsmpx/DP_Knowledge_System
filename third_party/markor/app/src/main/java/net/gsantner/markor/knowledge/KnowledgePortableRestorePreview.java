/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;

import net.gsantner.markor.model.AppSettings;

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
    private final String workspace;

    private KnowledgePortableRestorePreview(final String rootKey,
            final KnowledgePortableWorkspacePlan plan, final String head, final int count) {
        this.rootKey = rootKey;
        this.journalSha256 = plan.journalSha256;
        this.workspace = plan.workspace;
        this.head = head;
        this.count = count;
    }

    static KnowledgePortableRestorePreview inspect(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final String confirmedRootKey) throws IOException, JSONException {
        final File root = KnowledgePortableSafRoot.requireSelectedRoot(context, destination,
                AppSettings.get(context).getNotebookDirectory());
        final KnowledgePortableWorkspacePlan plan = KnowledgePortableWorkspacePlan.inspect(
                verified, context.getNoBackupFilesDir(), root, confirmedRootKey);
        final String text = KnowledgePortableJournalText.read(verified, plan.journalSha256);
        final JSONObject result = KnowledgePythonBridge.portableJournalValidate(context,
                text, plan.journalSha256);
        final String head = result.getString("head");
        final int count = result.getInt("count");
        if (!"dpksys.backup.v1".equals(result.getString("protocol"))
                || !plan.journalSha256.equals(result.getString("sha256"))
                || count < 1 || head.isEmpty() || !head.startsWith("J:")) {
            throw new IOException("Invalid portable journal validation response");
        }
        final File current = KnowledgePortableSafRoot.requireSelectedRoot(context, destination,
                AppSettings.get(context).getNotebookDirectory());
        plan.recheck(verified, context.getNoBackupFilesDir(), current);
        return new KnowledgePortableRestorePreview(confirmedRootKey, plan, head, count);
    }

    void recheck(final Context context, final KnowledgeMigrationPackage.Verified verified,
            final Uri destination) throws IOException, JSONException {
        final KnowledgePortableRestorePreview current = inspect(context, verified,
                destination, rootKey);
        if (!workspace.equals(current.workspace) || !head.equals(current.head)
                || count != current.count || !journalSha256.equals(current.journalSha256)) {
            throw new IOException("Portable restore preview changed");
        }
    }
}
