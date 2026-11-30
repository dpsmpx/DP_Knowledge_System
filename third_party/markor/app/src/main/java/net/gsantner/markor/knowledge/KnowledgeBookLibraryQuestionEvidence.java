/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One strongest *literal* passage per source book; no AI answers or persistent index.
 * This bounded overview deliberately does not claim to list every matched passage.
 */
public final class KnowledgeBookLibraryQuestionEvidence {
    public static final int MAX_BOOKS = KnowledgeBookLibrarySearch.MAX_BOOKS;
    public static final long MAX_TOTAL_SOURCE_BYTES =
            KnowledgeBookLibrarySearch.MAX_TOTAL_SOURCE_BYTES;

    public static final class Hit {
        public final KnowledgeBookStore.Book book;
        public final KnowledgeBookText.Passage passage;
        public final int passageIndex;
        public final int matchedTerms;
        public final int questionTerms;
        public final int matchingPassagesInBook;
        public final String matchedWords;
        public final String missingWords;
        public final String sha256;

        private Hit(final KnowledgeBookStore.Book source,
                    final KnowledgeBookQuestionEvidence.Hit evidence,
                    final KnowledgeBookQuestionEvidence.Summary summary) {
            book = source;
            passage = evidence.passage;
            passageIndex = evidence.passageIndex;
            matchedTerms = evidence.matchedTerms;
            questionTerms = summary.questionTerms;
            matchingPassagesInBook = summary.hits.size();
            matchedWords = summary.matchedWords(evidence);
            missingWords = summary.missingWords(evidence);
            sha256 = source.file.getName().substring(0, 64);
        }
    }

    public static final class BookCount {
        public final KnowledgeBookStore.Book book;
        public final int matchingPassages;

        private BookCount(final KnowledgeBookStore.Book source, final int matches) {
            book = source;
            matchingPassages = matches;
        }
    }

    public static final class Summary {
        /** At most one best source-cited result from each matching book. */
        public final List<Hit> hits;
        public final List<BookCount> bookCounts;
        public final int scannedBooks;
        public final int matchingBooks;
        public final int totalMatchingPassages;

        private Summary(final List<Hit> top, final List<BookCount> counts, final int scanned,
                        final int matching, final int total) {
            hits = Collections.unmodifiableList(new ArrayList<>(top));
            bookCounts = Collections.unmodifiableList(new ArrayList<>(counts));
            scannedBooks = scanned;
            matchingBooks = matching;
            totalMatchingPassages = total;
        }
    }

    private KnowledgeBookLibraryQuestionEvidence() { }

    public static Summary find(final KnowledgeBookStore store,
                               final List<KnowledgeBookStore.Book> sources,
                               final String question) throws IOException {
        if (store == null || sources == null || sources.isEmpty()
                || sources.size() > MAX_BOOKS) {
            throw new IOException("Expected between one and 40 source books");
        }
        KnowledgeBookQuestionEvidence.validateQuestion(question);
        long bytes = 0;
        final Set<String> unique = new HashSet<>();
        final List<KnowledgeBookStore.Book> sorted = new ArrayList<>(sources);
        for (final KnowledgeBookStore.Book book : sorted) {
            if (book == null || book.title == null || book.file == null
                    || book.file.getName().length() < 64 || book.file.length() < 0
                    || bytes > MAX_TOTAL_SOURCE_BYTES - book.file.length()
                    || !unique.add(book.file.getName())) {
                throw new IOException("Invalid, duplicate or oversized question source");
            }
            bytes += book.file.length();
        }
        sorted.sort(Comparator.comparing((KnowledgeBookStore.Book b) ->
                        b.title.toLowerCase(Locale.ROOT))
                .thenComparing(b -> b.file.getName()));

        final List<Hit> top = new ArrayList<>();
        final List<BookCount> counts = new ArrayList<>();
        int total = 0;
        for (final KnowledgeBookStore.Book book : sorted) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled");
            store.verify(book);
            final KnowledgeBookText.Result extracted = KnowledgeBookReader.extract(
                    book.file, book.extension);
            final KnowledgeBookQuestionEvidence.Summary local =
                    KnowledgeBookQuestionEvidence.find(extracted, question);
            counts.add(new BookCount(book, local.hits.size()));
            total += local.hits.size(); // <= 40 * 10_000: bounded and no overflow.
            if (!local.hits.isEmpty()) top.add(new Hit(book, local.hits.get(0), local));
        }
        // Rank only the per-book representatives, then title/hash for deterministic ties.
        top.sort(Comparator.comparingInt((Hit h) -> h.matchedTerms).reversed()
                .thenComparing(h -> h.book.title.toLowerCase(Locale.ROOT))
                .thenComparing(h -> h.sha256));
        return new Summary(top, counts, sorted.size(), top.size(), total);
    }
}
