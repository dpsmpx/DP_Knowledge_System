/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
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
            final KnowledgeLocalIndex.IndexHealth before = index.healthReport();
            assertEquals(staleCount, before.links);
            assertEquals(1, before.embeddedNotes);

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
            assertEquals(0, after.embeddedNotes);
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
