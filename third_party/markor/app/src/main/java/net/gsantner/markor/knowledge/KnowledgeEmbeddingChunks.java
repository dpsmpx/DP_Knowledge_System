/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import java.util.ArrayList;
import java.util.List;

/**
 * Versioned, Markdown-boundary-aware passage segmentation.
 * Offsets always address the unchanged original Markdown, never normalized text.
 */
public final class KnowledgeEmbeddingChunks {
    public static final int CHUNKER_VERSION = 2;
    public static final int CHUNK_CHARS = 850;
    public static final int CHUNK_OVERLAP = 80;
    public static final int MAX_CHUNKS_PER_NOTE = 128;
    private static final int MIN_CHUNK_CHARS = 350;

    public static final class Chunk {
        public final int start;
        public final String text;

        Chunk(final int offset, final String content) {
            start = offset;
            text = content;
        }

        public int end() {
            return start + text.length();
        }
    }

    private KnowledgeEmbeddingChunks() {
    }

    /** Traverse from beginning to end, preserving headings and paragraphs where possible. */
    public static List<Chunk> fromNote(final String markdown) {
        final List<Chunk> chunks = new ArrayList<>();
        if (markdown == null || isTrimEmpty(markdown, 0, markdown.length())) {
            return chunks;
        }
        final BoundaryCursor boundaries = new BoundaryCursor(markdown);
        int offset = 0;
        while (offset < markdown.length() && chunks.size() < MAX_CHUNKS_PER_NOTE) {
            final int maximum = Math.min(markdown.length(), offset + CHUNK_CHARS);
            final int end = maximum == markdown.length() ? maximum
                    : boundaries.choose(offset + MIN_CHUNK_CHARS, maximum);
            final int actualEnd = end > offset ? end : maximum;
            if (!isTrimEmpty(markdown, offset, actualEnd)) {
                chunks.add(new Chunk(offset, markdown.substring(offset, actualEnd)));
            }
            if (actualEnd == markdown.length()) {
                break;
            }
            offset = Math.max(offset + 1, actualEnd - CHUNK_OVERLAP);
        }
        return chunks;
    }

    /** Explicit signal for text that needs a future higher-capacity indexing stage. */
    public static boolean coverageTruncated(final String original, final List<Chunk> chunks) {
        return original != null && !isTrimEmpty(original, 0, original.length())
                && (chunks.isEmpty() || chunks.get(chunks.size() - 1).end() < original.length());
    }

    public static String atOffset(final String markdown, final int start) {
        return atOffset(markdown, start, CHUNK_CHARS);
    }

    public static String atOffset(final String markdown, final int start, final int length) {
        if (markdown == null || start < 0 || start >= markdown.length()
                || length < 1 || length > CHUNK_CHARS) {
            return "";
        }
        final int end = Math.min(markdown.length(), start + length);
        return (start > 0 ? "…\n" : "") + markdown.substring(start, end)
                + (end < markdown.length() ? "\n…" : "");
    }

    /** Same whitespace rule as String.trim(), without allocating a substring. */
    private static boolean isTrimEmpty(final String text, final int start, final int end) {
        for (int i = start; i < end; i++) {
            if (text.charAt(i) > ' ') return false;
        }
        return true;
    }

    /** Monotonic windows need only the most recent eligible boundary of each kind. */
    private static final class BoundaryCursor {
        private final String markdown;
        private int start;
        private int heading = -1, paragraph = -1, line = -1;
        private int pending = -1;
        private boolean pendingParagraph;
        private char activeFence;
        private int fenceWidth;

        BoundaryCursor(final String markdown) {
            this.markdown = markdown;
        }

        int choose(final int lower, final int upper) {
            if (pending >= 0 && pending <= upper) {
                line = pending;
                if (pendingParagraph) paragraph = pending;
                pending = -1;
            }
            while (start < markdown.length() && start <= upper) {
                final int newline = markdown.indexOf('\n', start);
                final int end = newline < 0 ? markdown.length() : newline;
                final int next = newline < 0 ? end : end + 1;
                int left = start, right = end;
                while (left < right && markdown.charAt(left) <= ' ') left++;
                while (right > left && markdown.charAt(right - 1) <= ' ') right--;
                final char first = left < right ? markdown.charAt(left) : 0;
                if (first == '`' || first == '~') {
                    int count = 0;
                    while (left + count < right && markdown.charAt(left + count) == first) count++;
                    if (count >= 3) {
                        if (activeFence == 0) {
                            activeFence = first;
                            fenceWidth = count;
                        } else if (activeFence == first && count >= fenceWidth) {
                            activeFence = 0;
                            fenceWidth = 0;
                        }
                    }
                } else if (activeFence == 0) {
                    if (first == '#' && right - left > 1
                            && Character.isWhitespace(markdown.charAt(left + 1)) && start > 0) {
                        heading = start;
                    }
                    if (next < markdown.length()) {
                        if (next <= upper) {
                            line = next;
                            if (left == right) paragraph = next;
                        } else {
                            pending = next;
                            pendingParagraph = left == right;
                        }
                    }
                }
                start = next;
            }
            if (heading >= lower) return heading;
            if (paragraph >= lower) return paragraph;
            return line >= lower ? line : upper;
        }
    }
}
