/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Complete, bounded cross-book literal search; no persistent plaintext index or model. */
public final class KnowledgeBookLibrarySearch {
    public static final int MAX_BOOKS = 40;
    public static final long MAX_TOTAL_SOURCE_BYTES = 128L * 1024 * 1024;
    public static final int MAX_DISPLAY_HITS = 80;
    private static final int MAX_MATCHED_PASSAGE_CHARS = 20_000;
    private static final int MAX_QUERY_CHARS = 200;

    public static final class Hit {
        public final KnowledgeBookStore.Book book;
        public final KnowledgeBookText.Passage passage;
        /** Zero-based position in the complete verified extraction, not the search page. */
        public final int passageIndex;
        public final String sha256;

        Hit(final KnowledgeBookStore.Book source, final KnowledgeBookText.Passage part,
            final int index) {
            book = source;
            passage = part;
            passageIndex = index;
            sha256 = source.file.getName().substring(0, 64);
        }

        public String citation() {
            return passage.citation(book.title) + " · SHA-256 " + sha256;
        }
    }

    /** Verified per-book literal count, including books with zero matches. */
    public static final class BookCount {
        public final KnowledgeBookStore.Book book;
        public final int matches;
        public final Hit firstHit;

        BookCount(final KnowledgeBookStore.Book source, final int count,
                  final KnowledgeBookText.Passage first, final int firstIndex) {
            book = source;
            matches = count;
            firstHit = first == null ? null : new Hit(source, first, firstIndex);
        }
    }

    public static final class Summary {
        public final List<Hit> hits;
        public final int scannedBooks;
        public final int matchingBooks;
        public final int totalMatchingPassages;
        public final List<BookCount> bookCounts;

        Summary(final List<Hit> items, final int scanned, final int matching,
                final int total, final List<BookCount> byBook) {
            hits = Collections.unmodifiableList(new ArrayList<>(items));
            bookCounts = Collections.unmodifiableList(new ArrayList<>(byBook));
            scannedBooks = scanned;
            matchingBooks = matching;
            totalMatchingPassages = total;
        }

        public boolean truncated() { return totalMatchingPassages > hits.size(); }
    }

    private KnowledgeBookLibrarySearch() { }

    public static Summary search(final KnowledgeBookStore store,
                                 final List<KnowledgeBookStore.Book> sources,
                                 final String query) throws IOException {
        return searchPage(store, sources, query, 0, MAX_DISPLAY_HITS);
    }

    /** Complete scan for counts; only one bounded ordered page remains in memory. */
    public static Summary searchPage(final KnowledgeBookStore store,
                                     final List<KnowledgeBookStore.Book> sources,
                                     final String query, final int pageIndex,
                                     final int pageSize) throws IOException {
        if (store == null || sources == null || query == null) {
            throw new IOException("Missing book search inputs");
        }
        if (pageIndex < 0 || pageSize <= 0 || pageSize > MAX_DISPLAY_HITS) {
            throw new IOException("Invalid book search result page");
        }
        // Validate the original input: String.trim() silently discards leading NUL/control
        // characters, so checking only the trimmed search string would accept them.
        for (int i = 0; i < query.length(); i++) {
            final char c = query.charAt(i);
            if ((Character.isISOControl(c) && c != '\t' && c != '\n' && c != '\r')
                    || Character.getType(c) == Character.FORMAT) {
                throw new IOException("Search phrase contains unsafe characters");
            }
        }
        final String clean = query.trim();
        final int codepoints = clean.codePointCount(0, clean.length());
        if (codepoints < 2 || clean.length() > MAX_QUERY_CHARS || clean.indexOf('\0') >= 0) {
            throw new IOException("Search phrase must contain 2–200 characters");
        }
        if (sources.size() > MAX_BOOKS) {
            throw new IOException("Too many books for one complete search (maximum "
                    + MAX_BOOKS + ")");
        }
        long bytes = 0;
        final List<KnowledgeBookStore.Book> sorted = new ArrayList<>(sources);
        sorted.sort(Comparator.comparing((KnowledgeBookStore.Book b) ->
                        b.title.toLowerCase(Locale.ROOT))
                .thenComparing(b -> b.file.getName()));
        for (final KnowledgeBookStore.Book book : sorted) {
            if (book == null || book.file.length() < 0
                    || bytes > MAX_TOTAL_SOURCE_BYTES - book.file.length()) {
                throw new IOException("Book collection exceeds 128 MiB search budget");
            }
            bytes += book.file.length();
        }
        final String needle = clean.toLowerCase(Locale.ROOT);
        final long first = (long) pageIndex * pageSize;
        final long end = first + pageSize;
        final List<Hit> displayed = new ArrayList<>();
        final List<BookCount> byBook = new ArrayList<>();
        int matchingBooks = 0;
        int total = 0;
        for (final KnowledgeBookStore.Book book : sorted) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled");
            store.verify(book);
            final KnowledgeBookText.Result extracted = KnowledgeBookReader.extract(
                    book.file, book.extension);
            int local = 0;
            KnowledgeBookText.Passage firstPassage = null;
            int firstPassageIndex = -1;
            for (int passageIndex = 0; passageIndex < extracted.passages.size(); passageIndex++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled");
                final KnowledgeBookText.Passage passage = extracted.passages.get(passageIndex);
                if (!passage.text.toLowerCase(Locale.ROOT).contains(needle)) continue;
                if (passage.text.length() > MAX_MATCHED_PASSAGE_CHARS) {
                    throw new IOException("Matching paragraph too large; search this book separately");
                }
                local++;
                if (firstPassage == null) {
                    firstPassage = passage;
                    firstPassageIndex = passageIndex;
                }
                total++;
                if (total > first && total <= end) {
                    displayed.add(new Hit(book, passage, passageIndex));
                }
            }
            if (local > 0) matchingBooks++;
            byBook.add(new BookCount(book, local, firstPassage, firstPassageIndex));
        }
        return new Summary(displayed, sorted.size(), matchingBooks, total, byBook);
    }
}
