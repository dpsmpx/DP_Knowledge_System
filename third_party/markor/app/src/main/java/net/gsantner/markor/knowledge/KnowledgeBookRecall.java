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
        final boolean requiresBookmark;

        private Card(final String reference, final KnowledgeBookText.Passage passage, final int index,
                final boolean requiresBookmark) {
            this.reference = reference;
            this.section = passage.section;
            this.unit = passage.unit;
            this.number = passage.number;
            this.index = index;
            this.requiresBookmark = requiresBookmark;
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
            cards.add(new Card(KnowledgeBookNoteLink.create(sha, passage, index), passage, index, true));
        }
        return Collections.unmodifiableList(cards);
    }

    /** Exact sequential reader window; no bookmark or progress mutation. */
    static List<Card> pageCandidates(final String filename, final KnowledgeBookText.Result shown,
            final KnowledgeBookText.Result fresh, final int start, final int size) throws IOException {
        if (KnowledgeBookReadingPosition.key(filename) == null || shown == null || fresh == null
                || start < 0 || start >= shown.passages.size() || size < 1 || size > 40
                || shown.passages.size() != fresh.passages.size())
            throw new IOException("Invalid recall page");
        final List<Card> cards = new ArrayList<>();
        final String sha = filename.substring(0, 64);
        final int end = (int) Math.min((long) start + size, shown.passages.size());
        for (int i = start; i < end; i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Recall cancelled");
            final KnowledgeBookText.Passage passage = shown.passages.get(i);
            // Citation fingerprints reject oversized text; do not generate a truncated card.
            if (passage.text.length() > 20_000) continue;
            final Card card = new Card(KnowledgeBookNoteLink.create(sha, passage, i), passage, i, false);
            final KnowledgeBookText.Passage verified = card.resolve(filename, fresh);
            if (verified.text.length() <= 20_000) cards.add(card);
        }
        return Collections.unmodifiableList(cards);
    }

    /** Re-run the exact lexical selection against the freshly verified extraction.
     *  Never treat a ranked hit as a sequential reading position.
     */
    static List<Card> searchCandidates(final String filename, final KnowledgeBookText.Result shown,
            final KnowledgeBookText.Result fresh, final List<KnowledgeBookText.Passage> visible,
            final String query, final int page, final boolean question) throws IOException {
        if (KnowledgeBookReadingPosition.key(filename) == null || shown == null || fresh == null
                || visible == null || visible.size() > 40 || page < 0 || query == null
                || query.trim().isEmpty() || shown.passages.size() != fresh.passages.size())
            throw new IOException("Invalid recall search");
        final List<KnowledgeBookText.Passage> reranked = new ArrayList<>();
        if (question) {
            for (final KnowledgeBookQuestionEvidence.Hit hit :
                    KnowledgeBookQuestionEvidence.find(fresh, query).page(page))
                reranked.add(hit.passage);
        } else {
            reranked.addAll(fresh.searchPage(query, page, 40).hits);
        }
        if (visible.size() != reranked.size()) throw new IOException("Recall search changed");
        final List<Card> cards = new ArrayList<>();
        final Set<Integer> seen = new HashSet<>();
        final String sha = filename.substring(0, 64);
        for (int i = 0; i < visible.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Recall cancelled");
            final KnowledgeBookText.Passage passage = visible.get(i);
            final int index = shown.passages.indexOf(passage);
            if (index < 0 || !seen.add(index) || fresh.passages.get(index) != reranked.get(i))
                throw new IOException("Recall search position changed");
            if (passage.text.length() > 20_000) continue;
            final Card card = new Card(KnowledgeBookNoteLink.create(sha, passage, index), passage, index, false);
            card.resolve(filename, fresh);
            cards.add(card);
        }
        return Collections.unmodifiableList(cards);
    }

    static KnowledgeBookRecall start(final List<Card> available, final List<Integer> positions)
            throws IOException {
        return start(available, positions, "");
    }

    static KnowledgeBookRecall start(final List<Card> available, final List<Integer> positions,
            final String question) throws IOException {
        if (question == null) throw new IOException("Invalid study question");
        if (!question.isEmpty()) KnowledgeBookQuestionEvidence.validateQuestion(question);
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
        return new KnowledgeBookRecall(Collections.unmodifiableList(cards), Collections.emptyList(), question, 0, 0, 0);
    }

    private final List<Card> cards, pending;
    private final String question;
    private final int recalled, reviewAgain, skipped;

    private KnowledgeBookRecall(final List<Card> cards, final List<Card> pending,
            final String question, final int recalled, final int reviewAgain, final int skipped) {
        this.cards = cards; this.pending = pending; this.question = question;
        this.recalled = recalled; this.reviewAgain = reviewAgain; this.skipped = skipped;
    }

    private List<Card> withPending(final Card card) {
        final List<Card> next = new ArrayList<>(pending);
        next.add(card);
        return Collections.unmodifiableList(next);
    }

    boolean canRetry() { return finished() && !pending.isEmpty(); }
    KnowledgeBookRecall retry() {
        if (!canRetry()) throw new IllegalStateException("No completed retry set");
        return new KnowledgeBookRecall(pending, Collections.emptyList(), question, 0, 0, 0);
    }

    String question() { return question; }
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
        final Card card = current();
        return new KnowledgeBookRecall(cards, remembered ? pending : withPending(card), question,
                recalled + (remembered ? 1 : 0), reviewAgain + (remembered ? 0 : 1), skipped);
    }
    KnowledgeBookRecall skip() {
        final Card card = current();
        return new KnowledgeBookRecall(cards, withPending(card), question, recalled, reviewAgain, skipped + 1);
    }
}
