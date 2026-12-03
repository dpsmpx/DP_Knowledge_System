/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import net.gsantner.markor.activity.AppLockManager;
import net.gsantner.markor.model.AppSettings;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;

/** Worker-only export coordinator for an explicitly selected single notebook.
 * The UI must separately disclose that ZIP payloads (including the journal)
 * are open and obtain approval. This does not claim global DB consistency.
 */
final class KnowledgePortableMigrationExport {
    private KnowledgePortableMigrationExport() { }

    static int write(final Context context, final File confirmedRoot,
            final String confirmedRootKey, final long expectedEpoch,
            final KnowledgeWorkspaceOperations.Access access,
            final OutputStream destination, final char[] password,
            final KnowledgeMigrationPackage.Progress progress)
            throws IOException, JSONException, GeneralSecurityException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            requireAccess(context, confirmedRoot, confirmedRootKey, expectedEpoch, access);
            final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.openSelected(
                    context.getNoBackupFilesDir(), confirmedRoot, expectedEpoch,
                    () -> AppSettings.get(context).getNotebookDirectory());
            final String workspace = session.requirePath(confirmedRoot);
            final File source = journalFile(new File(workspace));
            final JSONObject metadata = KnowledgePythonBridge.journalExportInfo(context, workspace);
            final String sha = metadata.getString("sha256");
            final String head = metadata.getString("head");
            final int count = metadata.getInt("count");
            final String journal = KnowledgePortableJournalText.readSnapshot(source, source.length(), sha);
            final JSONObject checked = KnowledgePythonBridge.portableJournalValidate(context, journal, sha);
            if (count < 1 || !head.startsWith("J:")
                    || !"dpksys.backup.v1".equals(checked.getString("protocol"))
                    || !sha.equals(checked.getString("sha256"))
                    || !head.equals(checked.getString("head")) || count != checked.getInt("count")) {
                throw new IOException("Portable journal validation mismatch");
            }
            final File staged = File.createTempFile("workspace-journal-", ".tmp",
                    context.getCacheDir());
            try {
                stageJournal(staged, journal, sha);
                final List<KnowledgeMigrationPackage.Source> sources =
                        KnowledgeMigrationInventory.collectPortable(context, confirmedRoot);
                sources.add(new KnowledgeMigrationPackage.Source(
                        KnowledgeMigrationPackage.PORTABLE_JOURNAL, staged, "open"));
                final byte[] prefs = KnowledgeMigrationPreferences.snapshot(context);
                try {
                    requireAccess(context, confirmedRoot, confirmedRootKey, expectedEpoch, access);
                    if (!workspace.equals(session.requirePath(confirmedRoot))) {
                        throw new IOException("Workspace route changed");
                    }
                    KnowledgeMigrationPackage.writePortableWorkspace(destination, sources, prefs,
                            password, progress);
                    return sources.size();
                } finally {
                    Arrays.fill(prefs, (byte) 0);
                }
            } finally {
                // App-private staging only; never delete the live journal.
                staged.delete();
            }
        }
    }

    private static void requireAccess(final Context context, final File root, final String rootKey,
            final long epoch, final KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgePortableWorkspacePlan.requireEpoch(epoch);
        if (access == null || !access.allowed() || AppLockManager.needsAuthentication(context)
                || !KnowledgeVaultBinding.matches(root, AppSettings.get(context).getNotebookDirectory())
                || !KnowledgeWorkspaceRoute.rootKey(root).equals(rootKey)) {
            throw new IOException("Portable export confirmation expired");
        }
    }

    static File journalFile(final File workspace) throws IOException {
        final File journal = new File(workspace, "data/formal/journal.jsonl");
        if (!journal.equals(journal.getCanonicalFile()) || !journal.isFile()
                || journal.length() < 1 || journal.length() > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES) {
            throw new IOException("Missing or redirected portable journal");
        }
        return journal;
    }

    static void stageJournal(final File stage, final String text, final String sha) throws IOException {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        try {
            if (bytes.length < 1 || bytes.length > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES) {
                throw new IOException("Invalid portable journal snapshot size");
            }
            try (FileOutputStream out = new FileOutputStream(stage)) {
                out.write(bytes);
                out.getFD().sync();
            }
            KnowledgePortableJournalText.readSnapshot(stage, bytes.length, sha);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
