/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;
import static org.junit.Assert.*;

public class KnowledgeScopedBackupSnapshotTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static void write(File file, String text) throws IOException {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha(File file) throws Exception {
        final byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath()));
        StringBuilder result = new StringBuilder(64);
        for (byte b : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    private static File journal(File workspace, String text) throws IOException {
        final File file = new File(workspace, "data/formal/journal.jsonl");
        assertTrue(file.getParentFile().mkdirs());
        write(file, text);
        return file;
    }

    private static String grant(File base, File root, long epoch) throws IOException {
        return KnowledgeBackupScope.confirm(base, root, KnowledgeWorkspaceRoute.rootKey(root),
                epoch, () -> root, () -> true).encode();
    }

    private static final char[] PASSWORD = "synthetic-scoped-fixture".toCharArray();

    @Test public void archiveIncludesOnlyPinnedNotebookAndItsOwnJournal() throws Exception {
        final File base = temp.newFolder("private"), cache = temp.newFolder("cache");
        final File a = temp.newFolder("a"), b = temp.newFolder("b");
        write(new File(a, "a.md"), "A only");
        write(new File(b, "b.md"), "B only");
        final File aw = KnowledgeWorkspaceRoute.inspect(base, a).workspace;
        final File bw = KnowledgeWorkspaceRoute.inspect(base, b).workspace;
        final File aj = journal(aw, "synthetic chain A");
        journal(bw, "synthetic chain B");
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final String grant = grant(base, a, epoch);
        // Replay verification is injected in this JVM fixture. Production
        // uses the real journalExportInfo bridge; no synthetic chain is trusted.
        try (KnowledgeScopedBackupSnapshot.Prepared prepared = KnowledgeScopedBackupSnapshot.prepare(
                base, cache, a, epoch, grant, () -> a, () -> grant, () -> true, PASSWORD, workspace -> {
                    assertEquals(aw, workspace);
                    assertTrue(Thread.holdsLock(KnowledgeWorkspaceOperations.LOCK));
                    return sha(aj);
                })) {
            assertEquals(1, prepared.summary.sources);
            assertTrue(prepared.summary.journal);
            assertEquals(1, cache.list().length); // ciphertext only
            final File plain;
            try (FileInputStream in = new FileInputStream(prepared.ciphertext)) {
                plain = KnowledgePortableCipher.decryptToVerifiedStaging(in, cache, PASSWORD, () -> false);
            }
            try (ZipFile zip = new ZipFile(plain)) {
                assertNotNull(zip.getEntry("notes/a.md"));
                assertNull(zip.getEntry("notes/b.md"));
                assertArrayEquals(Files.readAllBytes(aj.toPath()),
                        zip.getInputStream(zip.getEntry(KnowledgePortableArchive.JOURNAL)).readAllBytes());
                assertNull(zip.getEntry(KnowledgePortableArchive.SECRETS));
                assertNull(zip.getEntry(KnowledgePortableArchive.PEER));
            } finally { assertTrue(plain.delete()); }
        }
        assertEquals(0, cache.list().length);
    }

    @Test public void changedGrantSelectionPendingAndAmbiguousLegacyRefuseBeforeCapture() throws Exception {
        final File base = temp.newFolder("private"), cache = temp.newFolder("cache");
        final File a = temp.newFolder("a"), b = temp.newFolder("b");
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final String grant = grant(base, a, epoch);
        final AtomicReference<File> selected = new AtomicReference<>(a);
        final AtomicReference<String> current = new AtomicReference<>(grant);
        KnowledgeScopedBackupSnapshot.JournalSeal noSeal = ws -> { fail("Unexpected journal access"); return null; };
        final Checked capture = () -> KnowledgeScopedBackupSnapshot.prepare(base, cache, a, epoch,
                grant, selected::get, current::get, () -> true, PASSWORD, noSeal);
        selected.set(b);
        refuses(capture);
        selected.set(a);
        current.set(grant(base, a, epoch));
        refuses(capture);
        current.set(grant);
        final File workspace = KnowledgeWorkspaceRoute.inspect(base, a).workspace;
        assertTrue(workspace.getParentFile().mkdirs());
        final File pending = new File(workspace.getParentFile(), workspace.getName()
                + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        assertTrue(pending.createNewFile());
        refuses(capture);
        assertTrue(pending.delete());
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        write(new File(legacy, "existing"), "unbound");
        refuses(capture);
        assertEquals(0, cache.list().length);
    }

    @Test public void freshWorkspaceMayBeNotesOnlyButMissingExistingJournalRefuses() throws Exception {
        final File base = temp.newFolder("private"), cache = temp.newFolder("cache"), root = temp.newFolder("root");
        write(new File(root, "n.md"), "fixture");
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final String grant = grant(base, root, epoch);
        final KnowledgeScopedBackupSnapshot.JournalSeal noSeal = ws -> { fail("Unexpected journal access"); return null; };
        try (KnowledgeScopedBackupSnapshot.Prepared prepared = KnowledgeScopedBackupSnapshot.prepare(
                base, cache, root, epoch, grant, () -> root, () -> grant, () -> true, PASSWORD, noSeal)) {
            assertFalse(prepared.summary.journal);
            assertEquals(1, prepared.summary.sources);
        }
        assertTrue(KnowledgeWorkspaceRoute.inspect(base, root).workspace.mkdirs());
        refuses(() -> KnowledgeScopedBackupSnapshot.prepare(base, cache, root, epoch, grant,
                () -> root, () -> grant, () -> true, PASSWORD, noSeal));
        assertEquals(0, cache.list().length);
    }

    @Test public void differentJournalSealAndRevocationNeverYieldPreparedArchive() throws Exception {
        final File base = temp.newFolder("private"), cache = temp.newFolder("cache"), root = temp.newFolder("root");
        write(new File(root, "n.md"), "fixture");
        final File journal = journal(KnowledgeWorkspaceRoute.inspect(base, root).workspace, "chain");
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final String grant = grant(base, root, epoch);
        final AtomicReference<String> current = new AtomicReference<>(grant);
        refuses(() -> KnowledgeScopedBackupSnapshot.prepare(base, cache, root, epoch, grant,
                () -> root, current::get, () -> true, PASSWORD,
                ws -> "0000000000000000000000000000000000000000000000000000000000000000"));
        refuses(() -> KnowledgeScopedBackupSnapshot.prepare(base, cache, root, epoch, grant,
                () -> root, current::get, () -> true, PASSWORD, ws -> {
                    current.set(null);
                    return sha(journal);
                }));
        assertEquals(0, cache.list().length);
    }

    @Test public void explicitlyBoundLegacyGrantCannotFollowNewScopedAuthority() throws Exception {
        final File base = temp.newFolder("private"), root = temp.newFolder("root"), other = temp.newFolder("other");
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        final File owner = new File(base, KnowledgeWorkspaceRoute.OWNER);
        write(owner, KnowledgeWorkspaceRoute.rootKey(root));
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final String grant = grant(base, root, epoch);
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final KnowledgeBackupScope scope = KnowledgeBackupScope.decode(grant);
            assertEquals(legacy, scope.require(base, root, epoch, () -> root, () -> grant, () -> true));
            write(owner, KnowledgeWorkspaceRoute.rootKey(other));
            refuses(() -> scope.require(base, root, epoch, () -> root, () -> grant, () -> true));
        }
    }

    private interface Checked { void run() throws Exception; }
    private static void refuses(Checked work) throws Exception {
        try { work.run(); fail("Expected backup refusal"); } catch (IOException expected) { }
    }
}
