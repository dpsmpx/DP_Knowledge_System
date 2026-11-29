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
