/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Bounded lexical evidence finder, not question answering or a semantic/AI ranking. */
public final class KnowledgeBookQuestionEvidence {
    public static final int MAX_QUESTION_CHARS = 240;
    public static final int MAX_TERMS = 16;
    public static final int PAGE_SIZE = 40;
    private static final int MAX_PASSAGES = 10_000;
    private static final int MAX_PASSAGE_CHARS = 20_000;
    private static final int MAX_TOKEN_CHARS = 48;
    private static final Set<String> STOP_WORDS = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList("что", "как", "где", "когда", "почему", "зачем", "какой",
                    "какая", "какие", "какое", "кто", "это", "такое", "для", "при",
                    "на", "по", "из", "от", "до", "мы", "вы", "он", "не",
                    "или", "его", "ее", "её", "они", "она", "оно", "чем", "если",
                    "есть", "быть", "про", "так", "уже", "еще", "ещё", "все",
                    "всё", "the", "and", "what", "why", "how", "where", "when",
                    "which", "that", "this", "with", "from", "for", "are", "was",
                    "were", "does", "did", "into", "about", "can", "could", "would",
                    "should", "have", "has", "had", "not", "you", "your",
                    "is", "of", "to", "in", "on", "by", "as", "it", "do", "we")));

    public static final class Hit {
        public final KnowledgeBookText.Passage passage;
        public final int passageIndex;
        /** Count of distinct query terms literally found in this passage's text. */
        public final int matchedTerms;
        // A compact bitmask indexed by Summary.terms. Avoid per-hit copies of question text.
        private final int termMask;

        private Hit(final KnowledgeBookText.Passage passage, final int index,
                    final int mask) {
            this.passage = passage;
            passageIndex = index;
            termMask = mask;
            matchedTerms = Integer.bitCount(mask);
        }
    }

    public static final class Summary {
        public final List<Hit> hits;
        public final int questionTerms;
        public final int scannedPassages;
        /** Significant words in the original query order, normalized only for literal matching. */
        public final List<String> terms;

        private Summary(final List<Hit> found, final List<String> queryTerms, final int scanned) {
            hits = Collections.unmodifiableList(new ArrayList<>(found));
            terms = Collections.unmodifiableList(new ArrayList<>(queryTerms));
            questionTerms = terms.size();
            scannedPassages = scanned;
        }

        /** Exact matching words; an absent word is not evidence that its idea is absent. */
        public String matchedWords(final Hit hit) { return describeWords(hit, true); }

        /** Exact query words not present in this single fragment, not in the entire book. */
        public String missingWords(final Hit hit) { return describeWords(hit, false); }

        private String describeWords(final Hit hit, final boolean present) {
            if (hit == null) return "";
            final StringBuilder words = new StringBuilder();
            for (int i = 0; i < terms.size(); i++) {
                if (((hit.termMask & (1 << i)) != 0) != present) continue;
                if (words.length() > 0) words.append(", ");
                words.append(terms.get(i));
            }
            return words.toString();
        }

        public List<Hit> page(final int index) {
            if (index < 0) return Collections.emptyList();
            final long start = (long) index * PAGE_SIZE;
            if (start >= hits.size()) return Collections.emptyList();
            return hits.subList((int) start,
                    Math.min((int) start + PAGE_SIZE, hits.size()));
        }
    }

    private KnowledgeBookQuestionEvidence() { }

    public static Summary find(final KnowledgeBookText.Result source, final String question)
            throws IOException {
        if (source == null || source.passages.size() > MAX_PASSAGES) {
            throw new IOException("Book evidence source is unavailable or too large");
        }
        final List<String> terms = questionTerms(question);
        final Set<String> querySet = new HashSet<>(terms);
        final List<Hit> found = new ArrayList<>();
        for (int i = 0; i < source.passages.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled");
            final KnowledgeBookText.Passage part = source.passages.get(i);
            if (part == null || part.text == null || part.section == null) {
                throw new IOException("Book passage is unavailable");
            }
            final Set<String> words = words(part.text, false, querySet);
            int mask = 0;
            for (int j = 0; j < terms.size(); j++) {
                if (words.contains(terms.get(j))) mask |= 1 << j;
            }
            if (mask == 0) continue;
            // Never offer an excerpt that the citation dialog and note writer cannot verify.
            if (part.text.length() > MAX_PASSAGE_CHARS) {
                throw new IOException("Matching passage exceeds safe citation limit");
            }
            found.add(new Hit(part, i, mask));
        }
        // Ranking is fully explainable: number of matching distinct words, then book order.
        found.sort(Comparator.comparingInt((Hit hit) -> hit.matchedTerms).reversed()
                .thenComparingInt(hit -> hit.passageIndex));
        return new Summary(found, terms, source.passages.size());
    }

    // Shared with the source-grounded cross-book coverage table. Keep one tokenizer
    // for question ranking and reporting; do not infer stems or synonyms.
    static List<String> questionTerms(final String question) throws IOException {
        if (question == null || question.isEmpty() || question.length() > MAX_QUESTION_CHARS) {
            throw new IOException("Question must contain at most 240 characters");
        }
        for (int i = 0; i < question.length(); i++) {
            final char c = question.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) {
                throw new IOException("Question contains unsafe characters");
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= question.length()
                        || !Character.isLowSurrogate(question.charAt(i + 1))) {
                    throw new IOException("Question contains invalid Unicode");
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                throw new IOException("Question contains invalid Unicode");
            }
        }
        final Set<String> all = words(question, true, null);
        if (all.isEmpty()) {
            throw new IOException("Question needs a meaningful word of at least 2 characters");
        }
        if (all.size() > MAX_TERMS) {
            throw new IOException("Question has more than 16 significant words");
        }
        return new ArrayList<>(all);
    }

    /** Shared validation for filenames and worksheets; never requires a source or index. */
    static void validateQuestion(final String question) throws IOException {
        questionTerms(question);
    }

    /** Exact, case-insensitive Unicode word matching, no stemming or inferred synonyms. */
    private static Set<String> words(final String text, final boolean query,
                                     final Set<String> onlyThese)
            throws IOException {
        final Set<String> unique = new LinkedHashSet<>();
        final String lower = text.toLowerCase(Locale.ROOT);
        final StringBuilder word = new StringBuilder();
        boolean tooLong = false;
        for (int offset = 0; offset <= lower.length();) {
            final int cp = offset == lower.length() ? -1 : lower.codePointAt(offset);
            if (cp >= 0 && Character.isLetterOrDigit(cp)) {
                if (word.length() <= MAX_TOKEN_CHARS) word.appendCodePoint(cp);
                if (word.length() > MAX_TOKEN_CHARS) tooLong = true;
            } else if (word.length() > 0) {
                if (tooLong && query) throw new IOException("Question word is too long");
                if (!tooLong && word.codePointCount(0, word.length()) >= 2) {
                    final String token = word.toString();
                    if ((query && !STOP_WORDS.contains(token))
                            || (!query && onlyThese.contains(token))) unique.add(token);
                }
                word.setLength(0);
                tooLong = false;
            }
            if (cp < 0) break;
            offset += Character.charCount(cp);
        }
        return unique;
    }
}
