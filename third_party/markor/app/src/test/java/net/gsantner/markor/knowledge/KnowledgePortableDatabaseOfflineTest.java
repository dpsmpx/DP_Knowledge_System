/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgePortableDatabaseOfflineTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private File stage, cache, source;
    private byte[] bytes;
    private final String base = "files/db";
    private final List<KnowledgeMigrationPackage.Entry> entries = new ArrayList<>();
    private final KnowledgePortableDatabasePlan.Family family = new KnowledgePortableDatabasePlan.Family(
            base, Collections.singletonList(base), KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED);
    private static final KnowledgePortableFileInstall.ExclusiveWriter WRITER = (target, copy) -> {
        try (OutputStream out = Files.newOutputStream(target.toPath(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) { copy.to(out); }
    };

    private void setup() throws Exception {
        stage = temp.newFolder("stage").getCanonicalFile();
        cache = temp.newFolder("cache").getCanonicalFile();
        bytes = new byte[512];
        final byte[] magic = "SQLite format 3\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, bytes, 0, magic.length);
        bytes[16] = 2; bytes[18] = 1; bytes[19] = 1;
        source = add(base, bytes);
    }

    private File add(String path, byte[] data) throws Exception {
        final File f = new File(stage, path);
        if (!f.getParentFile().isDirectory()) assertTrue(f.getParentFile().mkdirs());
        Files.write(f.toPath(), data);
        final StringBuilder sha = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
            sha.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        }
        entries.add(new KnowledgeMigrationPackage.Entry(path, "open", data.length, sha.toString()));
        return f;
    }

    private boolean check(KnowledgeWorkspaceOperations.Access access,
            KnowledgePortableDatabaseOffline.Inspector inspector) throws IOException {
        return KnowledgePortableDatabaseOffline.check(new KnowledgeMigrationPackage.Verified(
                stage, entries, 0, KnowledgeMigrationPackage.WORKSPACE_FORMAT),
                family, cache, access, inspector, WRITER);
    }

    private interface Checked { void run() throws Exception; }
    private void rejects(Checked task) throws Exception {
        try { task.run(); fail("Expected refusal"); } catch (IOException expected) { }
        assertEquals(0, cache.list().length);
    }

    @Test public void storageAdmissionIsBoundedAndOverflowSafe() throws Exception {
        long reserve = KnowledgePortableDatabaseOffline.FREE_RESERVE;
        long max = KnowledgePortableDatabaseOffline.MAX_BYTES;
        long extra = KnowledgePortableDatabaseOffline.WAL_EXTRA_BYTES;
        KnowledgePortableDatabaseOffline.requireCapacity(reserve + max, max, 0);
        KnowledgePortableDatabaseOffline.requireCapacity(reserve + max + extra, max, extra);
        KnowledgePortableDatabaseOffline.requireCapacity(reserve, 0, 0);
        for (long[] bad : new long[][]{
                {0, 0, 0}, {reserve - 1, 0, 0}, {reserve + max - 1, max, 0},
                {reserve + extra - 1, 0, extra}, {reserve + max + extra - 1, max, extra},
                {Long.MAX_VALUE, -1, 0}, {Long.MAX_VALUE, 0, -1},
                {Long.MAX_VALUE, Long.MAX_VALUE, 0}, {Long.MAX_VALUE, 0, Long.MAX_VALUE}}) {
            try {
                KnowledgePortableDatabaseOffline.requireCapacity(bad[0], bad[1], bad[2]);
                fail("Invalid or insufficient diagnostic capacity accepted");
            } catch (IOException expected) { }
        }
    }

    @Test public void isolatedCopyAndCleanupOnSuccessAndNegativeVerdict() throws Exception {
        setup();
        for (boolean verdict : new boolean[]{true, false}) {
            assertEquals(verdict, check(() -> true, copy -> {
                assertNotEquals(source, copy);
                assertEquals(cache, copy.getParentFile().getParentFile());
                assertArrayEquals(bytes, Files.readAllBytes(copy.toPath()));
                return verdict;
            }));
            assertEquals(0, cache.list().length);
            assertArrayEquals(bytes, Files.readAllBytes(source.toPath()));
        }
    }

    @Test public void changedCopyUnexpectedSidecarAndCancellationFailClosed() throws Exception {
        setup();
        rejects(() -> check(() -> true, copy -> { Files.write(copy.toPath(), new byte[]{1}); return true; }));
        rejects(() -> check(() -> true, copy -> {
            Files.write(new File(copy.getParentFile(), "snapshot.sqlite-wal").toPath(), new byte[]{1});
            return true;
        }));
        final boolean[] allowed = {true};
        rejects(() -> check(() -> allowed[0], copy -> { allowed[0] = false; return true; }));
        assertArrayEquals(bytes, Files.readAllBytes(source.toPath()));
    }

    @Test public void activeScratchLeaseSurvivesStalePurgeAndRejectsSecondDiagnostic() throws Exception {
        setup();
        try (KnowledgePortableDatabaseOffline.Scratch active = KnowledgePortableDatabaseOffline.Scratch.create(cache)) {
            File dir = active.directory;
            File file = new File(dir, "snapshot.sqlite");
            Files.write(file.toPath(), bytes);
            long now = System.currentTimeMillis(), old = now - 13L * 60 * 60 * 1000;
            assertTrue(file.setLastModified(old));
            assertTrue(dir.setLastModified(old));
            KnowledgePortableDatabaseOffline.purgeOldChecks(cache, now);
            assertTrue(file.exists());
            try {
                KnowledgePortableDatabaseOffline.Scratch.create(cache).close();
                fail("Concurrent scratch admitted");
            } catch (IOException expected) { }
            assertCleanupRefused(dir);
            assertTrue(file.exists());
        }
        assertEquals(0, cache.list().length);
        try (KnowledgePortableDatabaseOffline.Scratch next = KnowledgePortableDatabaseOffline.Scratch.create(cache)) {
            assertTrue(next.directory.isDirectory());
        }
        assertEquals(0, cache.list().length);
    }

    @Test public void cleanupPreservesUnexpectedEntriesAndKnownSiblings() throws Exception {
        setup();
        File dir = new File(cache, "dpks-db-check-12345678-1234-1234-1234-123456789abc");
        assertTrue(dir.mkdir());
        File known = new File(dir, "snapshot.sqlite");
        File unknown = new File(dir, "unexpected");
        Files.write(known.toPath(), bytes);
        Files.write(unknown.toPath(), new byte[]{7});
        assertCleanupRefused(dir);
        assertArrayEquals(bytes, Files.readAllBytes(known.toPath()));
        assertArrayEquals(new byte[]{7}, Files.readAllBytes(unknown.toPath()));
        assertTrue(unknown.delete());
        File nested = new File(dir, "snapshot.sqlite-wal");
        assertTrue(nested.mkdir());
        assertCleanupRefused(dir);
        assertTrue(known.exists()); assertTrue(nested.isDirectory());
        assertTrue(nested.delete());
        Files.createSymbolicLink(nested.toPath(), source.toPath());
        assertCleanupRefused(dir);
        assertTrue(known.exists()); assertTrue(Files.isSymbolicLink(nested.toPath()));
        assertArrayEquals(bytes, Files.readAllBytes(source.toPath()));
        Files.delete(nested.toPath());
        new KnowledgePortableDatabaseOffline.Scratch(dir).close();
        assertFalse(dir.exists());
    }

    @Test public void cleanupRejectsUnownedOrRedirectedDirectory() throws Exception {
        setup();
        File unowned = new File(cache, "ordinary-directory");
        assertTrue(unowned.mkdir());
        File known = new File(unowned, "snapshot.sqlite");
        Files.write(known.toPath(), bytes);
        assertCleanupRefused(unowned);
        File link = new File(cache, "dpks-db-check-12345678-1234-1234-1234-123456789abc");
        Files.createSymbolicLink(link.toPath(), unowned.toPath());
        assertCleanupRefused(link);
        assertArrayEquals(bytes, Files.readAllBytes(known.toPath()));
        assertTrue(Files.isSymbolicLink(link.toPath()));
        Files.delete(link.toPath());
    }

    private void assertCleanupRefused(File dir) throws Exception {
        try {
            new KnowledgePortableDatabaseOffline.Scratch(dir).close();
            fail("Unexpected diagnostic content deleted");
        } catch (IOException expected) { }
    }

    @Test public void archiveSidecarAndChangedSourceNeverReachInspector() throws Exception {
        setup();
        add(base + "-WAL", new byte[]{1});
        rejects(() -> check(() -> true, copy -> { fail("Sidecar accepted"); return true; }));
        entries.remove(entries.size() - 1);
        Files.write(source.toPath(), new byte[]{1});
        rejects(() -> check(() -> true, copy -> { fail("Changed source accepted"); return true; }));
    }
}
