/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Private, verified capture only. Never schedules, publishes, restores or
 * transfers a backup. The caller must implement consent/persistence and a
 * separately revalidated exclusive publication boundary. */
final class KnowledgeScopedBackupSnapshot {
    private static final byte[] SAFE_SETTINGS = ("{\"schema\":\"dpks-safe-settings-v2\","
            + "\"secrets_exported\":false,\"derived_indexes_exported\":false}").getBytes(StandardCharsets.UTF_8);

    static boolean matchesMinimalSettings(byte[] bytes) {
        return java.util.Arrays.equals(SAFE_SETTINGS, bytes);
    }

    interface JournalSeal { String verify(File workspace) throws Exception; }

    static final class Prepared implements AutoCloseable {
        final File ciphertext;
        final KnowledgePortableArchive.Summary summary;
        private Prepared(File ciphertext, KnowledgePortableArchive.Summary summary) {
            this.ciphertext = ciphertext;
            this.summary = summary;
        }
        @Override public void close() throws IOException {
            if (ciphertext.exists() && !ciphertext.delete())
                throw new IOException("Private encrypted staging cleanup failed");
        }
    }

    private KnowledgeScopedBackupSnapshot() { }

    /** Production bridge: validate the full replayable journal, not just its hash. */
    static Prepared prepare(Context context, File expectedRoot, long epoch, String queuedGrant,
            KnowledgeWorkspaceSession.RootSelection selected, KnowledgeBackupScope.GrantSelection liveGrant,
            KnowledgeWorkspaceOperations.Access access, char[] password) throws Exception {
        return prepare(context.getNoBackupFilesDir(), KnowledgeDailyBackupFiles.staging(context.getCacheDir()), expectedRoot, epoch,
                queuedGrant, selected, liveGrant, access, password, workspace -> {
                    final JSONObject info = KnowledgePythonBridge.journalExportInfo(context, workspace.getAbsolutePath());
                    if (!"dpksys.backup.v1".equals(info.getString("protocol")))
                        throw new IOException("Unexpected journal verification protocol");
                    return info.getString("sha256");
                });
    }

    static Prepared prepare(File base, File privateCache, File expectedRoot, long epoch, String queuedGrant,
            KnowledgeWorkspaceSession.RootSelection selected, KnowledgeBackupScope.GrantSelection liveGrant,
            KnowledgeWorkspaceOperations.Access access, char[] password, JournalSeal seal) throws Exception {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final KnowledgeBackupScope scope = KnowledgeBackupScope.decode(queuedGrant);
            final File workspace = scope.require(base, expectedRoot, epoch, selected, liveGrant, access);
            final File cache = privateCache.getCanonicalFile();
            if (!cache.isDirectory() || overlaps(cache, expectedRoot) || overlaps(cache, workspace)
                    || overlaps(cache, base.getCanonicalFile()) || seal == null)
                throw new IOException("Private backup staging unavailable");
            // A fresh nonexistent workspace is the only notes-only case.
            // Never omit an existing workspace's missing/empty journal silently.
            final File journal = journalFor(workspace);
            final String journalSha = journal == null ? null : requireSeal(seal, workspace);
            final KnowledgePortableArchive.Cancellation cancelled = () -> {
                if (Thread.currentThread().isInterrupted() || access == null || !access.allowed()
                        || !KnowledgeWorkspaceOperations.isSelectionCurrent(epoch)
                        || liveGrant == null || !queuedGrant.equals(liveGrant.current())) return true;
                return !KnowledgeVaultBinding.matches(expectedRoot, selected.current());
            };
            File ciphertext = null;
            File staged = null;
            boolean keep = false;
            try {
                ciphertext = File.createTempFile("dpks-backup-", ".partial", cache);
                final KnowledgePortableArchive.Summary created;
                try (FileOutputStream output = new FileOutputStream(ciphertext)) {
                    created = KnowledgePortableArchive.write(expectedRoot, journal, SAFE_SETTINGS,
                            KnowledgePortableCipher.encrypt(output, password), cancelled);
                }
                try (FileInputStream input = new FileInputStream(ciphertext)) {
                    staged = KnowledgePortableCipher.decryptToVerifiedStaging(input, cache, password, cancelled);
                }
                final KnowledgePortableArchive.Summary checked = KnowledgePortableArchive.verifySnapshot(
                        staged, expectedRoot, journal, journalSha, SAFE_SETTINGS, cancelled);
                if (created.sources != checked.sources || created.bytes != checked.bytes
                        || created.journal != checked.journal || checked.journal != (journal != null)
                        || !checked.settings || checked.secrets || checked.highWater
                        || !workspace.equals(scope.require(base, expectedRoot, epoch, selected, liveGrant, access))
                        || !java.util.Objects.equals(journal, journalFor(workspace))
                        || (journal != null && !journalSha.equals(requireSeal(seal, workspace))))
                    throw new IOException("Backup changed before verification");
                scope.require(base, expectedRoot, epoch, selected, liveGrant, access);
                // Remove decrypted data before handing the ciphertext to the caller.
                if (!staged.delete()) throw new IOException("Private decrypted staging cleanup failed");
                staged = null;
                keep = true;
                return new Prepared(ciphertext, checked);
            } finally {
                if (staged != null && staged.exists()) staged.delete();
                if (!keep && ciphertext != null && ciphertext.exists()) ciphertext.delete();
            }
        }
    }

    private static String requireSeal(JournalSeal seal, File workspace) throws Exception {
        final String sha = seal.verify(workspace);
        if (sha == null || !sha.matches("[0-9a-f]{64}")) throw new IOException("Invalid journal seal");
        return sha;
    }

    private static File journalFor(File workspace) throws IOException {
        if (!workspace.equals(workspace.getCanonicalFile()))
            throw new IOException("Redirected workspace");
        if (!workspace.exists()) return null;
        final File journal = new File(workspace, "data/formal/journal.jsonl");
        if (!journal.equals(journal.getCanonicalFile()) || !journal.isFile()
                || journal.length() < 1 || journal.length() > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES)
            throw new IOException("Authoritative journal unavailable");
        return journal;
    }

    private static boolean overlaps(File a, File b) {
        return a.equals(b) || a.getPath().startsWith(b.getPath() + File.separator)
                || b.getPath().startsWith(a.getPath() + File.separator);
    }
}
