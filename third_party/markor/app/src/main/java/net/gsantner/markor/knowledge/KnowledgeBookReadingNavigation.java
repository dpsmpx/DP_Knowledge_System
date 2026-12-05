/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;

/** Sequential navigation in a single, already verified extraction session. */
final class KnowledgeBookReadingNavigation {
    static final class Step {
        final int index;
        final KnowledgeBookText.Passage passage;

        Step(int index, KnowledgeBookText.Passage passage) {
            this.index = index;
            this.passage = passage;
        }
    }

    private KnowledgeBookReadingNavigation() { }

    static Step move(KnowledgeBookStore store, KnowledgeBookStore.Book book,
            KnowledgeBookText.Result text, int index, int delta) throws IOException {
        if (store == null || book == null || text == null
                || (delta != -1 && delta != 1) || index < 0 || index >= text.passages.size())
            throw new IOException("Invalid reading position");
        final int next = index + delta;
        if (next < 0 || next >= text.passages.size())
            throw new IOException("Reading boundary reached");
        // The caller supplies its immutable extraction of this content-addressed book.
        // Validate the source again before displaying any new fragment.
        store.verify(book);
        final KnowledgeBookText.Passage passage = text.passages.get(next);
        if (passage == null || passage.text == null || passage.text.length() > 20_000)
            throw new IOException("Fragment unavailable for safe reading");
        final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(
                KnowledgeBookNoteLink.create(book.file.getName().substring(0, 64), passage, next));
        final KnowledgeBookText.Passage verified = KnowledgeBookNoteLink.findVerifiedPassage(text, reference);
        if (verified != passage) throw new IOException("Reading position changed");
        return new Step(next, verified);
    }
}
