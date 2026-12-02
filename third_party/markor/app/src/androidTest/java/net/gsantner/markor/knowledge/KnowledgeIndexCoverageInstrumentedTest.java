/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static androidx.test.platform.app.InstrumentationRegistry.getInstrumentation;
import static org.junit.Assert.*;

/** Synthetic files in private cache only; no user vault or index. */
@RunWith(AndroidJUnit4.class)
public final class KnowledgeIndexCoverageInstrumentedTest {
    @Test public void oversizedCoverageSurvivesIncrementalSyncAndShrink() throws Exception {
        final Context context = getInstrumentation().getTargetContext();
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        assertTrue(sandbox.mkdir());
        final File vault = new File(sandbox, "vault");
        final File database = new File(sandbox, "qa-index.sqlite");
        final File large = new File(vault, "large.md");
        final File small = new File(vault, "small.md");
        try {
            assertTrue(vault.mkdir());
            try (RandomAccessFile out = new RandomAccessFile(large, "rw")) {
                out.setLength((long) KnowledgeLocalIndex.MAX_INDEX_BYTES_PER_NOTE + 1);
            }
            write(small, "# Small\nSynthetic amber.");
            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(database);
            KnowledgeLocalIndex.SyncResult result = index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null);
            assertEquals(2, result.indexed);
            assertEquals(1, result.oversized);
            result = index.synchronize(vault, KnowledgeVaultScanner.scan(vault, 10, null), null);
            assertEquals(0, result.indexed);
            assertEquals(2, result.reused);
            assertEquals(1, result.oversized);
            assertEquals((long) KnowledgeLocalIndex.MAX_INDEX_BYTES_PER_NOTE + 1, large.length());

            write(large, "# Large\nSynthetic violet.");
            result = index.synchronize(vault, KnowledgeVaultScanner.scan(vault, 10, null), null);
            assertEquals(1, result.indexed);
            assertEquals(1, result.reused);
            assertEquals(0, result.oversized);
            assertEquals(1, index.search("violet", 8).size());
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            large.delete();
            small.delete();
            vault.delete();
            sandbox.delete();
        }
    }

    private static void write(final File file, final String text) throws Exception {
        try (FileOutputStream stream = new FileOutputStream(file)) {
            stream.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
