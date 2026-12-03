/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.List;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

/** Preserve the published v2 segmentation contract, including its limitations. */
public final class KnowledgeEmbeddingChunksParityTest {
    private static void check(final String text) {
        final List<KnowledgeEmbeddingChunksV2Reference.Chunk> expected =
                KnowledgeEmbeddingChunksV2Reference.fromNote(text);
        final List<KnowledgeEmbeddingChunks.Chunk> actual = KnowledgeEmbeddingChunks.fromNote(text);
        assertEquals(expected.size(), actual.size());
        assertEquals(KnowledgeEmbeddingChunksV2Reference.coverageTruncated(text, expected),
                KnowledgeEmbeddingChunks.coverageTruncated(text, actual));
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(expected.get(i).start, actual.get(i).start);
            assertEquals(expected.get(i).text, actual.get(i).text);
        }
    }

    private static String repeat(final String text, final int count) {
        final StringBuilder out = new StringBuilder(text.length() * count);
        for (int i = 0; i < count; i++) out.append(text);
        return out.toString();
    }

    @Test public void exactV2ParityOnLargeAndAdversarialDocuments() {
        assertEquals(2, KnowledgeEmbeddingChunks.CHUNKER_VERSION);
        check(null);
        check("");
        check(repeat("\r\n\t ", 500));
        check(repeat("x\n", 1_000_000));
        check(repeat(" ", 1_000_000) + "x");
        check(repeat("# title\r\n😀", 100_000));
        final Random rng = new Random(42);
        final String[] lines = {"# heading", "## other", " ", "  ```java", "```",
                "~~~~", "~x", "  # \t", "\t# hello", "abc😀", repeat("x", 900),
                "\r", "\u2003", "\u0000", "#\u2003x"};
        for (int i = 0; i < 2000; i++) {
            final StringBuilder out = new StringBuilder();
            final int count = rng.nextInt(500);
            for (int j = 0; j < count; j++) {
                out.append(lines[rng.nextInt(lines.length)]);
                if (rng.nextBoolean()) out.append('\r');
                out.append('\n');
            }
            check(out.toString());
        }
    }
}
