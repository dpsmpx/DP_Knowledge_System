/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Versioned E5-specific refinement of the original Markdown source spans.
 * The actual SentencePiece tokenizer decides the 512-token bound. A long
 * passage is split on source offsets, never clipped or summarized silently.
 * The existing index's 128-chunk cap is retained and incomplete coverage is
 * explicitly reported through the same source-span end check.
 */
final class KnowledgeE5LocalChunks {
    interface Fits { boolean accepts(String text) throws IOException; }

    private KnowledgeE5LocalChunks() { }

    static List<KnowledgeEmbeddingChunks.Chunk> fromNote(final String source,
                                                         final Fits tokenizer) throws IOException {
        if (tokenizer == null) throw new IOException("Missing E5 token-limit contract");
        final List<KnowledgeEmbeddingChunks.Chunk> checked = new ArrayList<>();
        for (final KnowledgeEmbeddingChunks.Chunk candidate :
                KnowledgeEmbeddingChunks.fromNote(source)) {
            if (!append(candidate, tokenizer, checked)) break;
        }
        return checked;
    }

    private static boolean append(final KnowledgeEmbeddingChunks.Chunk fragment,
                                  final Fits tokenizer,
                                  final List<KnowledgeEmbeddingChunks.Chunk> result)
            throws IOException {
        if (result.size() == KnowledgeEmbeddingChunks.MAX_CHUNKS_PER_NOTE) return false;
        if (tokenizer.accepts(fragment.text)) {
            result.add(fragment);
            return true;
        }
        final String text = fragment.text;
        if (text.length() < 12) {
            throw new IOException("E5 cannot represent this source span without truncation");
        }
        int midpoint = text.length() / 2;
        if (Character.isLowSurrogate(text.charAt(midpoint))) midpoint--;
        if (midpoint < 1 || midpoint >= text.length()
                || text.substring(0, midpoint).trim().isEmpty()
                || text.substring(midpoint).trim().isEmpty()) {
            throw new IOException("E5 cannot split a long source span safely");
        }
        return append(new KnowledgeEmbeddingChunks.Chunk(fragment.start,
                        text.substring(0, midpoint)), tokenizer, result)
                && append(new KnowledgeEmbeddingChunks.Chunk(fragment.start + midpoint,
                        text.substring(midpoint)), tokenizer, result);
    }
}
