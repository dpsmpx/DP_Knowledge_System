/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;

/** Read-only, bounded overview of explicit reading checkpoints, not mastery. */
final class KnowledgeBookProgressOverview {
    static final int PAGE_SIZE = 8;
    enum State { UNMARKED, IN_PROGRESS, COMPLETE, STALE, UNAVAILABLE }

    static final class Row {
        final KnowledgeBookStore.Book book;
        final State state;
        final int ordinal, total;
        final String checkpoint;
        Row(final KnowledgeBookStore.Book book, final State state, final int ordinal,
                final int total, final String checkpoint) {
            this.book = book; this.state = state; this.ordinal = ordinal;
            this.total = total; this.checkpoint = checkpoint;
        }
    }

    private KnowledgeBookProgressOverview() { }

    static int offset(final int page, final int total) throws IOException {
        final long first = (long) page * PAGE_SIZE;
        if (page < 0 || total < 0 || (first >= total && page != 0))
            throw new IOException("Reading overview page unavailable");
        return (int) first;
    }

    static Row inspect(final KnowledgeBookStore store, final KnowledgeBookStore.Book book,
            final String checkpoint) throws IOException {
        if (checkpoint == null) return new Row(book, State.UNMARKED, 0, 0, null);
        try {
            store.verify(book);
            final KnowledgeBookText.Result text = KnowledgeBookReader.extract(book.file, book.extension);
            final KnowledgeBookReadThrough.Checked checked =
                    KnowledgeBookReadThrough.resolve(book.file.getName(), text, checkpoint);
            store.verify(book);
            return checked == null ? new Row(book, State.STALE, 0, 0, checkpoint)
                    : new Row(book, checked.ordinal == checked.total ? State.COMPLETE : State.IN_PROGRESS,
                              checked.ordinal, checked.total, checkpoint);
        } catch (IOException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw unavailable;
            return new Row(book, State.UNAVAILABLE, 0, 0, checkpoint);
        }
    }

    /** ordinal is one-based; the next zero-based index equals ordinal. */
    static int nextIndex(final String fileName, final KnowledgeBookText.Result text,
            final String checkpoint) throws IOException {
        final KnowledgeBookReadThrough.Checked checked =
                KnowledgeBookReadThrough.resolve(fileName, text, checkpoint);
        if (checked == null || checked.ordinal >= checked.total)
            throw new IOException("No verified next fragment after checkpoint");
        return checked.ordinal;
    }
}
