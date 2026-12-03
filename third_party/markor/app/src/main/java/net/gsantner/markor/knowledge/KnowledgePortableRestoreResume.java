/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import org.json.JSONException;
import java.io.IOException;

/** Restart recovery entry point. Caller must freshly authenticate the ZIP,
 * obtain a new root/epoch and display the pending preview before confirmation.
 * No journal repair, deletion, settings application or activation. */
final class KnowledgePortableRestoreResume {
    private KnowledgePortableRestoreResume() { }

    static KnowledgePortableRestorePreview inspect(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri destination,
            final String confirmedRootKey, final long expectedEpoch) throws IOException, JSONException {
        return KnowledgePortableRestorePreview.inspectPending(context, verified, destination,
                confirmedRootKey, expectedEpoch);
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
            preview.recheck(context, verified, destination);
            return KnowledgePortableRestoreFiles.install(context, verified, destination, preview,
                    confirmedPackageSha, confirmed, access);
        }
    }
}
