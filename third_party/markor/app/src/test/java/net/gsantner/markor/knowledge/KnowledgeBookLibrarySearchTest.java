/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookLibrarySearchTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void findsCitedPassagesAcrossBooksInStableOrder() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        final KnowledgeBookStore.Book b = importMd(store, "B.md",
                "# Глава B\nОбщая тема.\nДругой текст.");
        final KnowledgeBookStore.Book a = importMd(store, "A.md",
                "# Глава A\nОбщая тема и идея.");
        final KnowledgeBookLibrarySearch.Summary result = KnowledgeBookLibrarySearch.search(
                store, Arrays.asList(b, a), "ОБЩАЯ");
        assertEquals(2, result.scannedBooks);
        assertEquals(2, result.matchingBooks);
        assertEquals(2, result.totalMatchingPassages);
        assertFalse(result.truncated());
        assertEquals("A.md", result.hits.get(0).book.title);
        assertEquals("B.md", result.hits.get(1).book.title);
        assertEquals("Глава A", result.hits.get(0).passage.section);
        assertEquals(0, result.hits.get(0).passageIndex);
        assertEquals(0, result.hits.get(1).passageIndex);
        assertEquals(2, result.bookCounts.size());
        assertEquals("A.md", result.bookCounts.get(0).book.title);
        assertEquals(1, result.bookCounts.get(0).matches);
        assertEquals("Общая тема и идея.", result.bookCounts.get(0).firstHit.passage.text);
        assertEquals("B.md", result.bookCounts.get(1).book.title);
        assertEquals(64, result.hits.get(0).sha256.length());
        assertTrue(result.hits.get(0).citation().contains("абзац 1 · SHA-256 "));
    }

    @Test public void reportsAllCountsWhenDisplayHitsAreCapped() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        final StringBuilder body = new StringBuilder();
        for (int i = 0; i < 95; i++) body.append("Одно слово.\n");
        final KnowledgeBookStore.Book one = importMd(store, "many.md", body.toString());
        final KnowledgeBookLibrarySearch.Summary result = KnowledgeBookLibrarySearch.search(
                store, Arrays.asList(one), "слово");
        assertEquals(95, result.totalMatchingPassages);
        assertEquals(KnowledgeBookLibrarySearch.MAX_DISPLAY_HITS, result.hits.size());
        assertTrue(result.truncated());
    }

    @Test public void laterPagesRetainGlobalCitationOrderAndCompleteCounts() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("paged"));
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 93; i++) text.append("Результат ").append(i).append('\n');
        final KnowledgeBookStore.Book book = importMd(store, "all.md", text.toString());
        final List<KnowledgeBookStore.Book> input = Arrays.asList(book);
        final KnowledgeBookLibrarySearch.Summary first =
                KnowledgeBookLibrarySearch.searchPage(store, input, "результат", 0, 40);
        final KnowledgeBookLibrarySearch.Summary last =
                KnowledgeBookLibrarySearch.searchPage(store, input, "результат", 2, 40);
        assertEquals(93, first.totalMatchingPassages);
        assertEquals(93, last.totalMatchingPassages);
        assertEquals(40, first.hits.size());
        assertEquals(13, last.hits.size());
        assertEquals("Результат 80", last.hits.get(0).passage.text);
        assertEquals("Результат 92", last.hits.get(12).passage.text);
        assertEquals(80, last.hits.get(0).passageIndex);
        assertEquals(92, last.hits.get(12).passageIndex);
        assertEquals(1, last.bookCounts.size());
        assertEquals(93, last.bookCounts.get(0).matches);
        assertEquals("Результат 0", last.bookCounts.get(0).firstHit.passage.text);
        assertEquals(0, last.bookCounts.get(0).firstHit.passageIndex);
        assertTrue(KnowledgeBookLibrarySearch.searchPage(store, input,
                "результат", 3, 40).hits.isEmpty());
        assertTrue(KnowledgeBookLibrarySearch.searchPage(store, input,
                "результат", Integer.MAX_VALUE, 40).hits.isEmpty());
        for (final int[] invalid : new int[][]{{-1, 40}, {0, 0}, {0, 81}}) {
            try {
                KnowledgeBookLibrarySearch.searchPage(store, input, "результат",
                        invalid[0], invalid[1]);
                fail("Invalid page accepted");
            } catch (IOException expected) { /* Invalid pagination is rejected. */ }
        }
    }

    @Test public void exactIndexesSurviveRepeatedHeadingsAndSearchPagination() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("repeats"));
        final KnowledgeBookStore.Book book = importMd(store, "duplicates.md",
                "# Повтор\nИскомый текст.\n# Повтор\nИскомый текст.\n# Финал\nДругой текст.");
        final KnowledgeBookLibrarySearch.Summary report = KnowledgeBookLibrarySearch.searchPage(
                store, Arrays.asList(book), "искомый", 1, 1);
        assertEquals(2, report.totalMatchingPassages);
        assertEquals(1, report.hits.size());
        final KnowledgeBookLibrarySearch.Hit second = report.hits.get(0);
        assertEquals(1, second.passageIndex);
        assertEquals(0, report.bookCounts.get(0).firstHit.passageIndex);
        final KnowledgeBookText.Result verified = KnowledgeBookReader.extract(
                book.file, book.extension);
        assertEquals(1, KnowledgeBookCitation.verifiedIndex(second.sha256, verified,
                second.passage, second.passageIndex));
        assertEquals(second.passage.text, verified.passages.get(1).text);
        assertTrue(KnowledgeBookCitation.markdown(book.title, second.sha256,
                second.passage, second.passageIndex).contains("&p=1)"));
        try {
            KnowledgeBookCitation.verifiedIndex(second.sha256, verified, second.passage, -1);
            fail("A repeated collection quote was silently assigned to the first occurrence");
        } catch (IOException expected) { /* Index is required for exact repeated text. */ }
    }

    @Test public void bookComparisonIncludesVerifiedZeroMatchSources() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("comparison"));
        final KnowledgeBookStore.Book absent = importMd(store, "A.md", "Нет этой темы.");
        final KnowledgeBookStore.Book found = importMd(store, "B.md", "Искомая тема.\nИскомая мысль.");
        final KnowledgeBookLibrarySearch.Summary report = KnowledgeBookLibrarySearch.searchPage(
                store, Arrays.asList(found, absent), "искомая", 1, 1);
        assertEquals(2, report.scannedBooks);
        assertEquals(1, report.matchingBooks);
        assertEquals(2, report.totalMatchingPassages);
        assertEquals(2, report.bookCounts.size());
        assertEquals(0, report.bookCounts.get(0).matches);
        assertNull(report.bookCounts.get(0).firstHit);
        assertEquals(2, report.bookCounts.get(1).matches);
        assertEquals("Искомая тема.", report.bookCounts.get(1).firstHit.passage.text);
        assertEquals("Искомая мысль.", report.hits.get(0).passage.text);
        try (FileOutputStream output = new FileOutputStream(absent.file, true)) {
            output.write('X');
        }
        reject(store, Arrays.asList(found, absent), "искомая");
    }

    @Test public void invalidInputsAndOversizedCollectionFailWithoutPartialResults()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        final KnowledgeBookStore.Book book = importMd(store, "book.md", "# Глава\nТекст книги");
        reject(store, Arrays.asList(book), "x");
        reject(store, Arrays.asList(book), "\0unsafe");
        final List<KnowledgeBookStore.Book> overflow = new ArrayList<>();
        for (int i = 0; i <= KnowledgeBookLibrarySearch.MAX_BOOKS; i++) overflow.add(book);
        reject(store, overflow, "Текст");
        try (FileOutputStream output = new FileOutputStream(book.file, true)) {
            output.write(" подмена".getBytes(StandardCharsets.UTF_8));
        }
        reject(store, Arrays.asList(book), "Текст");
    }

    @Test public void oversizedMatchingParagraphDoesNotFillResultMemory() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        final StringBuilder body = new StringBuilder("# Раздел\nслово ");
        for (int i = 0; i < 20_100; i++) body.append('x');
        final KnowledgeBookStore.Book book = importMd(store, "long.md", body.toString());
        reject(store, Arrays.asList(book), "слово");
    }

    private static KnowledgeBookStore.Book importMd(final KnowledgeBookStore store,
                                                     final String name, final String body)
            throws IOException {
        return store.importBook(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), name);
    }

    private static void reject(final KnowledgeBookStore store,
                               final List<KnowledgeBookStore.Book> sources,
                               final String query) throws Exception {
        try {
            KnowledgeBookLibrarySearch.search(store, sources, query);
            fail("Invalid corpus search accepted");
        } catch (IOException expected) { /* No partial results. */ }
    }
}
