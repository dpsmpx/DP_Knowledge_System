/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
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
            assertCoverage(index, 1, 1, 0);
            result = index.synchronize(vault, KnowledgeVaultScanner.scan(vault, 10, null), null);
            assertEquals(0, result.indexed);
            assertEquals(2, result.reused);
            assertEquals(1, result.oversized);
            assertCoverage(index, 1, 1, 0);
            assertEquals((long) KnowledgeLocalIndex.MAX_INDEX_BYTES_PER_NOTE + 1, large.length());

            write(large, "# Large\nSynthetic violet.");
            result = index.synchronize(vault, KnowledgeVaultScanner.scan(vault, 10, null), null);
            assertEquals(1, result.indexed);
            assertEquals(1, result.reused);
            assertEquals(0, result.oversized);
            assertEquals(1, index.search("violet", 8).size());
            assertCoverage(index, 2, 0, 0);

            // Two different model keys: unfinished metadata belongs to its
            // exact model, not to the other model's coverage denominator.
            final byte[] largeSha = KnowledgeLlmEvidence.rawSha256(
                    "# Large\nSynthetic violet.".getBytes(StandardCharsets.UTF_8));
            final byte[] smallSha = KnowledgeLlmEvidence.rawSha256(
                    "# Small\nSynthetic amber.".getBytes(StandardCharsets.UTF_8));
            index.beginEmbedding("large.md", large.lastModified(), large.length(),
                    "model-a", 1, false, largeSha);
            index.beginEmbedding("small.md", small.lastModified(), small.length(),
                    "model-b", 1, false, smallSha);
            assertArrayEquals(new int[]{0, 0, 1, 1},
                    index.healthReport("model-a").configuredModelCoverage);
            assertArrayEquals(new int[]{0, 0, 1, 1},
                    index.healthReport("model-b").configuredModelCoverage);
            assertArrayEquals(new int[]{0, 0, 0, 2},
                    index.healthReport("other-model").configuredModelCoverage);
            assertEquals(2, index.healthReport().vectorIncomplete);
            assertNull(index.healthReport().configuredModelCoverage);

            result = index.synchronize(vault, KnowledgeVaultScanner.scan(vault, 1, null), null);
            assertTrue(result.keptMissingEntries);
            final KnowledgeLocalIndex.IndexHealth partial = index.healthReport();
            assertEquals(1, partial.scannedBodyRows);
            assertEquals(1, partial.unverifiedSources);
            assertEquals(1, partial.vectorIncomplete);
            assertEquals(0, partial.vectorNotCurrent);
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            large.delete();
            small.delete();
            vault.delete();
            sandbox.delete();
        }
    }

    @Test public void pagedReconciliationRollsBackAcrossPageBoundary() throws Exception {
        final Context context = getInstrumentation().getTargetContext();
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        assertTrue(sandbox.mkdir());
        final File vault = new File(sandbox, "vault");
        final File database = new File(sandbox, "qa-index.sqlite");
        final File retained = new File(vault, "retained.md");
        final int staleCount = 520;
        final File[] stale = new File[staleCount];
        final String staleText = "# Synthetic\nobsoleteword [[retained]]";
        final String retainedText = "# Retained\nkeepword";
        try {
            assertTrue(vault.mkdir());
            write(retained, retainedText);
            for (int i = 0; i < staleCount; i++) {
                stale[i] = new File(vault, "stale-" + i + ".md");
                write(stale[i], staleText);
            }
            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(database);
            assertEquals(staleCount + 1, index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, staleCount + 2, null), null).indexed);
            final File embeddingSource = stale[0];
            final byte[] seal = KnowledgeLlmEvidence.rawSha256(
                    staleText.getBytes(StandardCharsets.UTF_8));
            index.beginEmbedding(embeddingSource.getName(), embeddingSource.lastModified(),
                    embeddingSource.length(), "synthetic-model", 1, false, seal);
            final float[][] vector = {{1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f}};
            index.appendEmbeddingBatch(embeddingSource.getName(), embeddingSource.lastModified(),
                    embeddingSource.length(), "synthetic-model",
                    KnowledgeEmbeddingChunks.fromNote(staleText), 0, vector, seal);
            final byte[] retainedSeal = KnowledgeLlmEvidence.rawSha256(
                    retainedText.getBytes(StandardCharsets.UTF_8));
            index.beginEmbedding(retained.getName(), retained.lastModified(), retained.length(),
                    "synthetic-model", 1, false, retainedSeal);
            index.appendEmbeddingBatch(retained.getName(), retained.lastModified(), retained.length(),
                    "synthetic-model", KnowledgeEmbeddingChunks.fromNote(retainedText),
                    0, vector, retainedSeal);
            final KnowledgeLocalIndex.IndexHealth before = index.healthReport();
            assertEquals(staleCount, before.links);
            assertEquals(2, before.embeddedNotes);
            assertEquals(2, before.embeddedChunks);
            assertEquals(2 * KnowledgeEmbeddingLsh.TABLES, before.lshRows);

            // Delete only synthetic source fixtures, then reconcile their projections.
            for (final File f : stale) assertTrue(f.delete());
            final KnowledgeVaultScanner.Snapshot snapshot =
                    KnowledgeVaultScanner.scan(vault, 10, null);
            final int[] checks = {0};
            try {
                index.synchronize(vault, snapshot, () -> ++checks[0] == 300);
                fail("Expected reconciliation cancellation");
            } catch (InterruptedIOException expected) {
                assertEquals(300, checks[0]);
            }
            final KnowledgeLocalIndex.IndexHealth rolledBack = index.healthReport();
            assertEquals(before.sources, rolledBack.sources);
            assertEquals(before.textRows, rolledBack.textRows);
            assertEquals(before.links, rolledBack.links);
            assertEquals(before.embeddedNotes, rolledBack.embeddedNotes);
            assertEquals(before.embeddedChunks, rolledBack.embeddedChunks);
            assertEquals(before.lshRows, rolledBack.lshRows);
            assertEquals(before.lastScanMillis, rolledBack.lastScanMillis);
            assertEquals(before.lastScanCount, rolledBack.lastScanCount);
            assertEquals(0, rolledBack.unverifiedSources);
            assertEquals(staleCount, index.search("obsoleteword", staleCount + 1).size());

            final KnowledgeLocalIndex.SyncResult result = index.synchronize(vault, snapshot, null);
            assertEquals(staleCount, result.removed);
            assertEquals(1, result.reused);
            final KnowledgeLocalIndex.IndexHealth after = index.healthReport();
            assertEquals(1, after.sources);
            assertEquals(1, after.textRows);
            assertEquals(0, after.links);
            assertEquals(1, after.embeddedNotes);
            assertEquals(1, after.embeddedChunks);
            assertEquals(KnowledgeEmbeddingLsh.TABLES, after.lshRows);
            assertTrue(after.isStructurallyHealthy());
            assertTrue(index.search("obsoleteword", 8).isEmpty());
            assertEquals(1, index.search("keepword", 8).size());
            assertEquals(0, index.synchronize(vault, snapshot, null).removed);
            assertTrue(index.matchesIndexedEvidenceSource(retained.getName(),
                    retained.lastModified(), retained.length(),
                    retainedText.getBytes(StandardCharsets.UTF_8)));
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            for (final File f : stale) if (f != null) f.delete();
            retained.delete();
            vault.delete();
            sandbox.delete();
        }
    }

    @Test public void cancellationDuringLinkWritesRollsBackNoteAndFts() throws Exception {
        final Context context = getInstrumentation().getTargetContext();
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        assertTrue(sandbox.mkdir());
        final File vault = new File(sandbox, "vault");
        final File database = new File(sandbox, "qa-index.sqlite");
        final File note = new File(vault, "note.md");
        try {
            assertTrue(vault.mkdir());
            write(note, "# Old\noldword [[oldtarget]]");
            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(database);
            assertEquals(1, index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null).indexed);
            final StringBuilder changed = new StringBuilder("# New\nnewword ");
            for (int i = 0; i < 100; i++) changed.append("[[target").append(i).append("]] ");
            final String updated = changed.toString();
            write(note, updated);
            final KnowledgeVaultScanner.Snapshot snapshot = KnowledgeVaultScanner.scan(vault, 10, null);
            // One per-note check, three checks in the single-block file read,
            // then the link-write checkpoint after 64 inserts. The fixture
            // has fewer than 128 matches and 256 lines.
            final int[] checks = {0};
            try {
                index.synchronize(vault, snapshot, () -> ++checks[0] == 5);
                fail("Expected cancellation inside link writes");
            } catch (InterruptedIOException expected) {
                assertEquals(5, checks[0]);
            }
            assertEquals(1, index.healthReport().links);
            assertEquals(1, index.search("oldword", 8).size());
            assertTrue(index.search("newword", 8).isEmpty());
            assertEquals(1, index.synchronize(vault, snapshot, null).indexed);
            assertEquals(100, index.healthReport().links);
            assertTrue(index.search("oldword", 8).isEmpty());
            assertEquals(1, index.search("newword", 8).size());
            assertTrue(index.matchesIndexedEvidenceSource(note.getName(), note.lastModified(),
                    note.length(), updated.getBytes(StandardCharsets.UTF_8)));
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            note.delete();
            vault.delete();
            sandbox.delete();
        }
    }

    @Test public void rejectsForeignSnapshotAndPostScanSymlinkReplacement() throws Exception {
        final Context context = getInstrumentation().getTargetContext();
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        assertTrue(sandbox.mkdir());
        final File vault = new File(sandbox, "vault");
        final File other = new File(sandbox, "other");
        final File database = new File(sandbox, "qa-index.sqlite");
        final File note = new File(vault, "note.md");
        final File external = new File(other, "external.md");
        try {
            assertTrue(vault.mkdir());
            assertTrue(other.mkdir());
            write(note, "# Old\noldword");
            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(database);
            assertEquals(1, index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null).indexed);
            final KnowledgeVaultScanner.Snapshot foreign = KnowledgeVaultScanner.scan(other, 10, null);
            try {
                index.synchronize(vault, foreign, null);
                fail("A foreign empty snapshot must not clear the current index");
            } catch (IOException expected) {
                assertEquals("Notebook changed during indexing; retry scan", expected.getMessage());
            }
            assertEquals(1, index.search("oldword", 8).size());

            write(note, "# New\nnewword!");
            write(external, "# Ext\nextword!");
            assertEquals(note.length(), external.length());
            assertTrue(external.setLastModified(note.lastModified()));
            assertEquals(note.lastModified(), external.lastModified());
            final KnowledgeVaultScanner.Snapshot changed = KnowledgeVaultScanner.scan(vault, 10, null);
            assertTrue(note.delete());
            android.system.Os.symlink(external.getAbsolutePath(), note.getAbsolutePath());
            try {
                index.synchronize(vault, changed, null);
                fail("A post-scan external symlink must not be indexed");
            } catch (IOException expected) {
                assertEquals("Source changed during indexing; retry scan", expected.getMessage());
            }
            assertEquals(1, index.search("oldword", 8).size());
            assertTrue(index.search("extword", 8).isEmpty());
            assertTrue(note.delete());
            write(note, "# New\nnewword!");
            assertEquals(1, index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null).indexed);
            assertTrue(index.search("oldword", 8).isEmpty());
            assertEquals(1, index.search("newword", 8).size());
            assertTrue(index.search("extword", 8).isEmpty());
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            note.delete();
            external.delete();
            vault.delete();
            other.delete();
            sandbox.delete();
        }
    }

    @Test public void reusedStatementsKeepSourcesAndTargetsDistinctAcrossSyncs() throws Exception {
        final Context context = getInstrumentation().getTargetContext();
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        assertTrue(sandbox.mkdir());
        final File vault = new File(sandbox, "vault");
        final File database = new File(sandbox, "qa-index.sqlite");
        final File a = new File(vault, "a.md");
        final File b = new File(vault, "b.md");
        final File c = new File(vault, "c.md");
        try {
            assertTrue(vault.mkdir());
            write(a, "# A\n[[b]] [[b]] [[c]]");
            write(b, "# B\n[[a]]");
            write(c, "# C\nNo links");
            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(database);
            assertEquals(3, index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null).indexed);
            assertEquals(3, index.healthReport().links);
            assertEquals(3, index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null).reused);
            assertEquals(3, index.healthReport().links);
            write(a, "# A revised\nNo links remain");
            write(c, "# C revised\n[[a]] [[b]]");
            final KnowledgeLocalIndex.SyncResult changed = index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null);
            assertEquals(2, changed.indexed);
            assertEquals(1, changed.reused);
            assertEquals(3, index.healthReport().links);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(database.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY);
                 android.database.Cursor rows = db.rawQuery(
                         "SELECT source_path, target_key FROM links ORDER BY source_path,target_key", null)) {
                final String[][] expected = {{"b.md", "a"}, {"c.md", "a"}, {"c.md", "b"}};
                for (final String[] pair : expected) {
                    assertTrue(rows.moveToNext());
                    assertEquals(pair[0], rows.getString(0));
                    assertEquals(pair[1], rows.getString(1));
                }
                assertFalse(rows.moveToNext());
            }
            assertEquals(3, index.healthReport().scannedBodyRows);
            assertEquals(0, index.healthReport().unverifiedSources);
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            a.delete();
            b.delete();
            c.delete();
            vault.delete();
            sandbox.delete();
        }
    }

    @Test public void embeddingBatchPreparedBindingsRollbackAndResume() throws Exception {
        final Context context = getInstrumentation().getTargetContext();
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        assertTrue(sandbox.mkdir());
        final File vault = new File(sandbox, "vault");
        final File database = new File(sandbox, "qa-index.sqlite");
        final File note = new File(vault, "vectors.md");
        final String model = "synthetic-model";
        try {
            assertTrue(vault.mkdir());
            final StringBuilder fixture = new StringBuilder();
            for (int i = 0; i < 160; i++) fixture.append("synthetic vector line ").append(i).append('\n');
            final String text = fixture.toString();
            write(note, text);
            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(database);
            assertEquals(1, index.synchronize(vault,
                    KnowledgeVaultScanner.scan(vault, 10, null), null).indexed);
            final java.util.List<KnowledgeEmbeddingChunks.Chunk> chunks =
                    KnowledgeEmbeddingChunks.fromNote(text);
            assertTrue(chunks.size() >= 3);
            final byte[] seal = KnowledgeLlmEvidence.rawSha256(text.getBytes(StandardCharsets.UTF_8));
            final long modified = note.lastModified();
            final long size = note.length();
            final String path = note.getName();
            assertEquals(0, index.beginEmbedding(path, modified, size, model,
                    chunks.size(), false, seal));
            final float[][] vectors = new float[chunks.size()][8];
            for (int i = 0; i < vectors.length; i++) vectors[i][i % 8] = 1f;
            index.appendEmbeddingBatch(path, modified, size, model, chunks, 0,
                    new float[][]{vectors[0]}, seal);
            try {
                index.appendEmbeddingBatch(path, modified, size, model, chunks, 1,
                        new float[][]{vectors[1], new float[7]}, seal);
                fail("A mixed-dimension batch must roll back");
            } catch (IllegalArgumentException expected) {
                assertEquals(1, index.previewEmbeddingResumeOffset(path, modified, size, model,
                        chunks.size(), false, seal));
            }
            assertEquals(1, index.healthReport().embeddedChunks);
            assertEquals(KnowledgeEmbeddingLsh.TABLES, index.healthReport().lshRows);
            for (int from = 1; from < vectors.length; from += KnowledgeEmbeddingClient.MAX_BATCH) {
                final int to = Math.min(vectors.length, from + KnowledgeEmbeddingClient.MAX_BATCH);
                index.appendEmbeddingBatch(path, modified, size, model, chunks, from,
                        java.util.Arrays.copyOfRange(vectors, from, to), seal);
            }
            assertTrue(index.hasEmbeddings(path, modified, size, model));
            assertEquals(chunks.size(), index.healthReport().embeddedChunks);
            assertEquals(chunks.size() * KnowledgeEmbeddingLsh.TABLES, index.healthReport().lshRows);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(database.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY);
                 android.database.Cursor rows = db.rawQuery(
                         "SELECT chunk, offset, length, vector FROM embedding_chunks WHERE path=? ORDER BY chunk",
                         new String[]{path})) {
                for (int i = 0; i < chunks.size(); i++) {
                    assertTrue(rows.moveToNext());
                    assertEquals(i, rows.getInt(0));
                    assertEquals(chunks.get(i).start, rows.getInt(1));
                    assertEquals(chunks.get(i).text.length(), rows.getInt(2));
                    assertArrayEquals(KnowledgeEmbeddingVectors.encode(vectors[i]), rows.getBlob(3));
                    try (android.database.Cursor buckets = db.rawQuery(
                            "SELECT bucket FROM embedding_lsh WHERE path=? AND chunk=? ORDER BY bucket",
                            new String[]{path, Integer.toString(i)})) {
                        for (final int bucket : KnowledgeEmbeddingLsh.buckets(vectors[i])) {
                            assertTrue(buckets.moveToNext());
                            assertEquals(bucket, buckets.getInt(0));
                        }
                        assertFalse(buckets.moveToNext());
                    }
                }
                assertFalse(rows.moveToNext());
            }
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            note.delete();
            vault.delete();
            sandbox.delete();
        }
    }

    private static void assertCoverage(final KnowledgeLocalIndex index, final int body,
                                       final int filenameOnly, final int retained) {
        final KnowledgeLocalIndex.IndexHealth health = index.healthReport();
        assertEquals(body, health.scannedBodyRows);
        assertEquals(filenameOnly, health.scannedFilenameOnlyRows);
        assertEquals(0, health.scannedMissingFts);
        assertEquals(retained, health.unverifiedSources);
        assertEquals(body + filenameOnly, health.lastScanCount);
        // No embeddings were generated for this fixture.
        assertEquals(0, health.vectorComplete);
        assertEquals(0, health.vectorTruncated);
        assertEquals(0, health.vectorIncomplete);
        assertEquals(body, health.vectorNotCurrent);
    }

    private static void write(final File file, final String text) throws Exception {
        try (FileOutputStream stream = new FileOutputStream(file)) {
            stream.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
