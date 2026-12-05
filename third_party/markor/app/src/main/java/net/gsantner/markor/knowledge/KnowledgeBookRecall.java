/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Immutable, in-memory self-assessment; never a mastery model or reading receipt. */
final class KnowledgeBookRecall {
    static final int MAX_CARDS = 8;
    static final class Card {
        final String reference, section, unit;
        final int index, number;

        private Card(final String reference, final KnowledgeBookText.Passage passage, final int index) {
            this.reference = reference;
            this.section = passage.section;
            this.unit = passage.unit;
            this.number = passage.number;
            this.index = index;
        }

        KnowledgeBookText.Passage resolve(final String filename, final KnowledgeBookText.Result fresh)
                throws IOException {
            final KnowledgeBookNoteLink.Reference parsed = KnowledgeBookNoteLink.parse(reference);
            if (parsed == null || parsed.passageIndex != index
                    || !KnowledgeBookReadingPosition.matchesSource(filename, parsed.originalSha256))
                throw new IOException("Recall source changed");
            return KnowledgeBookNoteLink.findVerifiedPassage(fresh, parsed);
        }
    }

    static List<Card> candidates(final String filename, final KnowledgeBookText.Result fresh,
            final KnowledgeBookBookmarks.Checked checked) throws IOException {
        if (KnowledgeBookReadingPosition.key(filename) == null || fresh == null || checked == null
                || checked.passageIndices.size() != checked.passages.size()
                || checked.passageIndices.size() > KnowledgeBookBookmarks.MAX_BOOKMARKS)
            throw new IOException("Invalid recall candidates");
        final List<Card> cards = new ArrayList<>();
        final Set<Integer> seen = new HashSet<>();
        final String sha = filename.substring(0, 64);
        for (int i = 0; i < checked.passageIndices.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Recall cancelled");
            final int index = checked.passageIndices.get(i);
            final KnowledgeBookText.Passage passage = checked.passages.get(i);
            if (index < 0 || index >= fresh.passages.size() || fresh.passages.get(index) != passage
                    || !seen.add(index)) throw new IOException("Invalid bookmark position");
            // Do not truncate a source and present it as a complete recall answer.
            if (passage.text.length() > 20_000) continue;
            cards.add(new Card(KnowledgeBookNoteLink.create(sha, passage, index), passage, index));
        }
        return Collections.unmodifiableList(cards);
    }

    static KnowledgeBookRecall start(final List<Card> available, final List<Integer> positions)
            throws IOException {
        if (available == null || positions == null || positions.isEmpty()
                || positions.size() > MAX_CARDS) throw new IOException("Select 1–8 cards");
        final List<Card> cards = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (final Integer pos : positions) {
            if (pos == null || pos < 0 || pos >= available.size())
                throw new IOException("Invalid selection");
            final Card card = available.get(pos);
            if (card == null || !seen.add(card.reference))
                throw new IOException("Duplicate selection");
            cards.add(card);
        }
        return new KnowledgeBookRecall(Collections.unmodifiableList(cards), 0, 0, 0);
    }

    private final List<Card> cards;
    private final int recalled, reviewAgain, skipped;

    private KnowledgeBookRecall(final List<Card> cards, final int recalled, final int reviewAgain,
            final int skipped) {
        this.cards = cards; this.recalled = recalled; this.reviewAgain = reviewAgain; this.skipped = skipped;
    }

    int total() { return cards.size(); }
    int recalled() { return recalled; }
    int reviewAgain() { return reviewAgain; }
    int skipped() { return skipped; }
    int completed() { return recalled + reviewAgain + skipped; }
    boolean finished() { return completed() == total(); }
    Card current() {
        if (finished()) throw new IllegalStateException("Recall completed");
        return cards.get(completed());
    }
    KnowledgeBookRecall assess(final boolean remembered) {
        current();
        return new KnowledgeBookRecall(cards, recalled + (remembered ? 1 : 0),
                reviewAgain + (remembered ? 0 : 1), skipped);
    }
    KnowledgeBookRecall skip() {
        current();
        return new KnowledgeBookRecall(cards, recalled, reviewAgain, skipped + 1);
    }
}
