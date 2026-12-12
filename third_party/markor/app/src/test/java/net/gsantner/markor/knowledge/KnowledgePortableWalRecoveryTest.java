/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgePortableWalRecoveryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private File stage, cache, source, wal, shm;
    private byte[] dbBytes, walBytes, shmBytes;
    private final String base = "files/db";
    private final List<KnowledgeMigrationPackage.Entry> entries = new ArrayList<>();
    private static final KnowledgePortableFileInstall.ExclusiveWriter WRITER = (target, copy) -> {
        try (OutputStream out = Files.newOutputStream(target.toPath(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) { copy.to(out); }
    };

    private void setup() throws Exception {
        stage = temp.newFolder("stage").getCanonicalFile();
        cache = temp.newFolder("cache").getCanonicalFile();
        dbBytes = new byte[512];
        byte[] magic = "SQLite format 3\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, dbBytes, 0, magic.length);
        dbBytes[16] = 2; dbBytes[18] = 2; dbBytes[19] = 2;
        walBytes = new byte[32 + 24 + 512];
        ByteBuffer b = ByteBuffer.wrap(walBytes);
        b.putInt(0x377f0682).putInt(3007000).putInt(512).putInt(0).putInt(123).putInt(456);
        int[] s = {0, 0};
        sum(walBytes, 0, 24, s);
        b.putInt(s[0]).putInt(s[1]);
        b.putInt(1).putInt(1).putInt(123).putInt(456);
        System.arraycopy(dbBytes, 0, walBytes, 56, 512);
        sum(walBytes, 32, 8, s); sum(walBytes, 56, 512, s);
        b.putInt(s[0]).putInt(s[1]);
        shmBytes = new byte[]{9, 8};
        source = add(base, dbBytes); wal = add(base + "-wal", walBytes); shm = add(base + "-shm", shmBytes);
    }

    private static void sum(byte[] bytes, int offset, int count, int[] s) {
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = offset; i < offset + count; i += 8) {
            s[0] += b.getInt(i) + s[1]; s[1] += b.getInt(i + 4) + s[0];
        }
    }

    private File add(String path, byte[] bytes) throws Exception {
        File f = new File(stage, path);
        if (!f.getParentFile().isDirectory()) assertTrue(f.getParentFile().mkdirs());
        Files.write(f.toPath(), bytes);
        StringBuilder sha = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
            sha.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        entries.add(new KnowledgeMigrationPackage.Entry(path, "open", bytes.length, sha.toString()));
        return f;
    }

    private boolean check(KnowledgeWorkspaceOperations.Access access,
            KnowledgePortableWalRecovery.Recoverer recoverer) throws IOException {
        return KnowledgePortableWalRecovery.check(new KnowledgeMigrationPackage.Verified(stage, entries, 0,
                        KnowledgeMigrationPackage.WORKSPACE_FORMAT),
                new KnowledgePortableDatabasePlan.Family(base, Arrays.asList(base, base + "-wal", base + "-shm"),
                        KnowledgePortableDatabasePlan.Status.RECOVERY_REQUIRED), cache, access, recoverer, WRITER);
    }

    private void assertUnchanged() throws Exception {
        assertArrayEquals(dbBytes, Files.readAllBytes(source.toPath()));
        assertArrayEquals(walBytes, Files.readAllBytes(wal.toPath()));
        assertArrayEquals(shmBytes, Files.readAllBytes(shm.toPath()));
        assertEquals(0, cache.list().length);
    }

    private void fakeCheckpoint(File copy) throws IOException {
        byte[] standalone = dbBytes.clone();
        standalone[18] = 1; standalone[19] = 1;
        Files.write(copy.toPath(), standalone);
        Files.delete(new File(copy.getParentFile(), "snapshot.sqlite-wal").toPath());
    }

    @Test public void isolatedRecoveryNeverCopiesShmAndCleansUp() throws Exception {
        setup();
        assertTrue(check(() -> true, (copy, expected) -> {
            assertEquals(1, expected.frames); assertEquals(1, expected.committedPages);
            assertEquals(512, expected.pageSize);
            assertNotEquals(source, copy);
            assertArrayEquals(dbBytes, Files.readAllBytes(copy.toPath()));
            assertArrayEquals(walBytes, Files.readAllBytes(new File(copy.getParentFile(), "snapshot.sqlite-wal").toPath()));
            assertFalse(new File(copy.getParentFile(), "snapshot.sqlite-shm").exists());
            fakeCheckpoint(copy);
            return true;
        }));
        assertUnchanged();
        assertFalse(check(() -> true, (copy, expected) -> false));
        assertUnchanged();
    }

    @Test public void falseStandaloneClaimAndRevokedAccessAreRejected() throws Exception {
        setup();
        try { check(() -> true, (copy, expected) -> true); fail("WAL sidecar accepted"); }
        catch (IOException expected) { }
        assertUnchanged();
        final boolean[] allowed = {true};
        try {
            check(() -> allowed[0], (copy, expected) -> {
                fakeCheckpoint(copy); allowed[0] = false; return true;
            });
            fail("Expired recovery accepted");
        } catch (IOException expected) { }
        assertUnchanged();
    }
}
