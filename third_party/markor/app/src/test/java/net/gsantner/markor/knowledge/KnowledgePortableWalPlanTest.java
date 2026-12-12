/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class KnowledgePortableWalPlanTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private byte[] fixture(boolean little, int commit) {
        byte[] all = new byte[32 + 24 + 512];
        ByteBuffer b = ByteBuffer.wrap(all);
        b.putInt(little ? 0x377f0682 : 0x377f0683).putInt(3007000).putInt(512)
                .putInt(0).putInt(123).putInt(456);
        int[] s = {0, 0};
        sum(all, 0, 24, little, s);
        b.putInt(s[0]).putInt(s[1]);
        b.putInt(1).putInt(commit).putInt(123).putInt(456);
        for (int i = 56; i < all.length; i++) all[i] = (byte) i;
        sum(all, 32, 8, little, s);
        sum(all, 56, 512, little, s);
        b.putInt(s[0]).putInt(s[1]);
        return all;
    }

    private static void sum(byte[] bytes, int offset, int count, boolean little, int[] s) {
        ByteBuffer b = ByteBuffer.wrap(bytes).order(little ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        for (int i = offset; i < offset + count; i += 8) {
            s[0] += b.getInt(i) + s[1];
            s[1] += b.getInt(i + 4) + s[0];
        }
    }

    private void rejects(File f, byte[] bytes, int page, boolean allowed) throws Exception {
        Files.write(f.toPath(), bytes);
        try {
            KnowledgePortableWalPlan.scan(f, bytes.length, page, () -> allowed);
            fail("Invalid WAL accepted");
        } catch (IOException expected) { }
    }

    @Test public void bothChecksumOrdersAndInvalidTails() throws Exception {
        File f = temp.newFile().getCanonicalFile();
        for (boolean little : new boolean[]{true, false}) {
            byte[] good = fixture(little, 2);
            Files.write(f.toPath(), good);
            KnowledgePortableWalPlan.Result result = KnowledgePortableWalPlan.scan(f, good.length, 512, () -> true);
            assertEquals(1, result.frames);
            assertEquals(2, result.committedPages);
            rejects(f, good, 1024, true);
            rejects(f, good, 512, false);
            byte[] bad = good.clone(); bad[100] ^= 1;
            rejects(f, bad, 512, true);
            bad = good.clone(); bad[40] ^= 1;
            rejects(f, bad, 512, true);
            rejects(f, java.util.Arrays.copyOf(good, good.length - 1), 512, true);
            rejects(f, fixture(little, 0), 512, true);
        }
    }

    @Test public void staleCleanupOnlyOwnedRecognizedFiles() throws Exception {
        File cache = temp.newFolder().getCanonicalFile();
        long now = System.currentTimeMillis(), old = now - 13L * 60 * 60 * 1000;
        File stale = new File(cache, "dpks-db-check-12345678-1234-1234-1234-123456789abc");
        File unknown = new File(cache, "dpks-db-check-12345678-1234-1234-1234-123456789abd");
        File fresh = new File(cache, "dpks-db-check-12345678-1234-1234-1234-123456789abe");
        assertTrue(stale.mkdir()); assertTrue(unknown.mkdir()); assertTrue(fresh.mkdir());
        File copy = new File(stale, "snapshot.sqlite");
        File other = new File(unknown, "keep");
        Files.write(copy.toPath(), new byte[]{1});
        Files.write(other.toPath(), new byte[]{2});
        assertTrue(copy.setLastModified(old)); assertTrue(other.setLastModified(old));
        assertTrue(stale.setLastModified(old)); assertTrue(unknown.setLastModified(old));
        KnowledgePortableDatabaseOffline.purgeOldChecks(cache, now);
        assertFalse(stale.exists()); assertTrue(other.exists()); assertTrue(fresh.exists());
    }
}
