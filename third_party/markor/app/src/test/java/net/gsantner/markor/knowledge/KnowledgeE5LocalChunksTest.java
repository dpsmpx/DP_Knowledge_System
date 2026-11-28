/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class KnowledgeE5LocalChunksTest {
    @Test public void splitsLongPassagesWithoutChangingOriginalOffsets() throws Exception {
        final String source = "## Heading\n" + new String(new char[820]).replace('\0', 'я');
        final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                KnowledgeE5LocalChunks.fromNote(source, text -> text.length() <= 128);
        assertTrue(chunks.size() > 2);
        for (final KnowledgeEmbeddingChunks.Chunk part : chunks) {
            assertEquals(part.text, source.substring(part.start, part.end()));
            assertTrue(part.text.length() <= 128);
        }
        assertFalse(KnowledgeEmbeddingChunks.coverageTruncated(source, chunks));
    }

    @Test public void neverSplitsUnicodeSurrogatePair() throws Exception {
        final String source = "🙂".repeat(300);
        final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                KnowledgeE5LocalChunks.fromNote(source, text -> text.length() <= 150);
        assertFalse(chunks.isEmpty());
        for (final KnowledgeEmbeddingChunks.Chunk part : chunks) {
            assertFalse(Character.isLowSurrogate(part.text.charAt(0)));
            assertFalse(Character.isHighSurrogate(part.text.charAt(part.text.length() - 1)));
        }
    }

    @Test public void pathologicalTokenizationFailsClosed() {
        assertThrows(IOException.class, () -> KnowledgeE5LocalChunks.fromNote(
                "ordinary source content in this note", text -> false));
    }

    @Test public void cancellationDuringRecursiveTokenizationStopsImmediately() {
        final AtomicInteger attempts = new AtomicInteger();
        assertThrows(InterruptedIOException.class, () -> KnowledgeE5LocalChunks.fromNote(
                "A long manual indexing passage " + "z".repeat(820), text -> {
                    if (attempts.incrementAndGet() == 3) {
                        throw new InterruptedIOException("Manual local E5 operation cancelled");
                    }
                    return text.length() <= 128;
                }));
        assertEquals(3, attempts.get());
    }

    @Test public void capReportsPartialCoverageInsteadOfSilentlyTruncating() throws Exception {
        final String source = "abc ".repeat(25_000);
        final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                KnowledgeE5LocalChunks.fromNote(source, text -> text.length() <= 100);
        assertEquals(KnowledgeEmbeddingChunks.MAX_CHUNKS_PER_NOTE, chunks.size());
        assertTrue(KnowledgeEmbeddingChunks.coverageTruncated(source, chunks));
    }
}
