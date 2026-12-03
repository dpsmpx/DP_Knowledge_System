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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Worker-only export coordinator for an explicitly selected single notebook.
 * The UI must separately disclose that ZIP payloads (including the journal)
 * are open and obtain approval. This does not claim global DB consistency.
 */
final class KnowledgePortableMigrationExport {
    private KnowledgePortableMigrationExport() { }

    private static final String STAGE_PREFIX = "dpks-portable-export-";

    static final class Preview {
        final File root;
        final long epoch;
        final int count;
        final int fileCount;
        private final String rootKey, workspace, sha, head;
        private final List<KnowledgeMigrationPackage.Source> inventory;

        private Preview(final File root, final long epoch, final String rootKey,
                final String workspace, final String sha, final String head, final int count,
                final List<KnowledgeMigrationPackage.Source> inventory) {
            this.root = root;
            this.epoch = epoch;
            this.rootKey = rootKey;
            this.workspace = workspace;
            this.sha = sha;
            this.head = head;
            this.count = count;
            this.inventory = Collections.unmodifiableList(new ArrayList<>(inventory));
            this.fileCount = inventory.size() + 1;
        }
    }

    static Preview preview(final Context context, final File root, final long epoch,
            final KnowledgeWorkspaceOperations.Access access) throws IOException, JSONException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final String key = KnowledgeWorkspaceRoute.rootKey(root);
            requireAccess(context, root, key, epoch, access);
            final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.openSelected(
                    context.getNoBackupFilesDir(), root, epoch,
                    () -> AppSettings.get(context).getNotebookDirectory());
            final String workspace = session.requirePath(root);
            final File source = journalFile(new File(workspace));
            final JSONObject metadata = KnowledgePythonBridge.journalExportInfo(context, workspace);
            final String sha = metadata.getString("sha256");
            final String head = metadata.getString("head");
            final int count = metadata.getInt("count");
            final String text = KnowledgePortableJournalText.readSnapshot(source, source.length(), sha);
            requireVerified(context, text, sha, head, count);
            // Capture the inventory before SAF creates the destination document.
            final List<KnowledgeMigrationPackage.Source> inventory =
                    KnowledgeMigrationInventory.collectPortable(context, root);
            requireAccess(context, root, key, epoch, access);
            session.requirePath(root);
            return new Preview(root, epoch, key, workspace, sha, head, count, inventory);
        }
    }

    static int write(final Context context, final Preview preview,
            final KnowledgeWorkspaceOperations.Access access,
            final KnowledgeJournalExportWriter.Destination destination, final char[] password,
            final KnowledgeMigrationPackage.Progress progress)
            throws IOException, JSONException, GeneralSecurityException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            requireAccess(context, preview.root, preview.rootKey, preview.epoch, access);
            final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.openSelected(
                    context.getNoBackupFilesDir(), preview.root, preview.epoch,
                    () -> AppSettings.get(context).getNotebookDirectory());
            final String workspace = session.requirePath(preview.root);
            if (!workspace.equals(preview.workspace)) throw new IOException("Workspace route changed");
            final File source = journalFile(new File(workspace));
            final String journal = KnowledgePortableJournalText.readSnapshot(
                    source, source.length(), preview.sha);
            requireVerified(context, journal, preview.sha, preview.head, preview.count);
            final File staged = File.createTempFile(STAGE_PREFIX, ".tmp", context.getCacheDir());
            try {
                stageJournal(staged, journal, preview.sha);
                final List<KnowledgeMigrationPackage.Source> sources = new ArrayList<>(preview.inventory);
                sources.add(new KnowledgeMigrationPackage.Source(
                        KnowledgeMigrationPackage.PORTABLE_JOURNAL, staged, "open"));
                final byte[] prefs = KnowledgeMigrationPreferences.snapshot(context);
                try {
                    requireAccess(context, preview.root, preview.rootKey, preview.epoch, access);
                    session.requirePath(preview.root);
                    KnowledgePortableExportDestination.writeAndVerify(destination,
                            () -> access.allowed() && !AppLockManager.needsAuthentication(context),
                            out -> KnowledgeMigrationPackage.writePortableWorkspace(
                                    out, sources, prefs, password, progress));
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

    private static void requireVerified(final Context context, final String journal,
            final String sha, final String head, final int count) throws IOException, JSONException {
        final JSONObject checked = KnowledgePythonBridge.portableJournalValidate(context, journal, sha);
        if (count < 1 || !head.startsWith("J:")
                || !"dpksys.backup.v1".equals(checked.getString("protocol"))
                || !sha.equals(checked.getString("sha256"))
                || !head.equals(checked.getString("head")) || count != checked.getInt("count")) {
            throw new IOException("Portable journal validation mismatch");
        }
    }

    static void purgeOldStages(final File cacheDirectory) {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            try {
                final File cache = cacheDirectory.getCanonicalFile();
                final File[] entries = cache.listFiles();
                if (entries == null) return;
                for (File file : entries) {
                    if (file.getName().startsWith(STAGE_PREFIX) && file.getName().endsWith(".tmp")
                            && file.equals(file.getCanonicalFile()) && file.isFile()
                            && System.currentTimeMillis() - file.lastModified() > 12 * 60 * 60_000L) {
                        file.delete();
                    }
                }
            } catch (IOException | SecurityException ignored) { }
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
