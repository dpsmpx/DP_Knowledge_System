/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;

/** Explicit human reading checkpoint, never inferred from opening or searching a passage. */
public final class KnowledgeBookReadThrough {
    public static final class Checked {
        public final KnowledgeBookText.Passage passage;
        public final int ordinal;
        public final int total;

        private Checked(final KnowledgeBookText.Passage passage, final int ordinal,
                        final int total) {
            this.passage = passage;
            this.ordinal = ordinal;
            this.total = total;
        }
    }

    private KnowledgeBookReadThrough() { }

    /** Only a content-addressed book identity goes into private preferences. */
    public static String key(final String bookFileName) {
        return KnowledgeBookReadingPosition.key(bookFileName) == null
                ? null : "read_through_" + bookFileName;
    }

    private static String reference(final String bookFileName,
                                    final KnowledgeBookText.Passage passage) throws IOException {
        if (key(bookFileName) == null) throw new IOException("Invalid book identity");
        return KnowledgeBookNoteLink.create(bookFileName.substring(0, 64), passage);
    }

    /** Save a versioned position and total as well as the opaque source/citation hashes. */
    public static String checkpoint(final String bookFileName,
                                    final KnowledgeBookText.Result text,
                                    final KnowledgeBookText.Passage passage) throws IOException {
        if (text == null || passage == null) throw new IOException("Invalid reading position");
        final int index = text.passages.indexOf(passage);
        if (index < 0 || text.passages.isEmpty()) throw new IOException("Passage not in book");
        final String saved = "v1:" + (index + 1) + ":" + text.passages.size()
                + ":" + reference(bookFileName, passage);
        final Checked checked = resolve(bookFileName, text, saved);
        if (checked == null || checked.passage != passage) {
            throw new IOException("Ambiguous or outdated reading position");
        }
        return saved;
    }

    /** Reject a changed parser order/count, stale originals and ambiguous passages. */
    public static Checked resolve(final String bookFileName,
                                  final KnowledgeBookText.Result text,
                                  final String savedCheckpoint) throws IOException {
        if (key(bookFileName) == null || text == null) throw new IOException("Invalid book");
        if (savedCheckpoint == null || savedCheckpoint.length() > 180) return null;
        final String[] fields = savedCheckpoint.split(":", 4);
        if (fields.length != 4 || !"v1".equals(fields[0])) return null;
        final int ordinal;
        final int total;
        try {
            ordinal = Integer.parseInt(fields[1]);
            total = Integer.parseInt(fields[2]);
        } catch (NumberFormatException invalid) { return null; }
        if (ordinal < 1 || total < 1 || ordinal > total
                || total != text.passages.size()
                || !Integer.toString(ordinal).equals(fields[1])
                || !Integer.toString(total).equals(fields[2])) return null;
        final KnowledgeBookNoteLink.Reference parsed =
                KnowledgeBookNoteLink.parse(fields[3]);
        if (parsed == null || !KnowledgeBookReadingPosition.matchesSource(
                bookFileName, parsed.originalSha256)) return null;
        final KnowledgeBookText.Passage passage = text.passages.get(ordinal - 1);
        if (!fields[3].equals(reference(bookFileName, passage))) return null;
        // Repeated identical citations cannot justify choosing one index as "read through".
        for (int i = 0; i < text.passages.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Scan cancelled");
            if (i == ordinal - 1) continue;
            final KnowledgeBookText.Passage other = text.passages.get(i);
            if (passage.number == other.number && passage.unit.equals(other.unit)
                    && passage.section.equals(other.section)
                    && passage.text.equals(other.text)) return null;
        }
        return new Checked(passage, ordinal, total);
    }
}
