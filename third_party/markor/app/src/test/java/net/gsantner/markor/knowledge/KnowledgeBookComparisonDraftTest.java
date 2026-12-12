/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookComparisonDraftTest {
    private static final String SHA_A =
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String SHA_B =
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    @Test public void exactSourceCountsAreSeparateFromBlankHumanConclusions()
            throws Exception {
        final KnowledgeBookLibrarySearch.BookCount a = source(SHA_A, "Книга [A]",
                "Раздел *A*", "Первое совпадение", 3);
        final KnowledgeBookLibrarySearch.BookCount b = source(SHA_B, "Книга <B>",
                "Раздел B", "Второе совпадение", 5);
        final List<KnowledgeBookLibrarySearch.BookCount> sources = Arrays.asList(a, b);
        final String note = KnowledgeBookComparisonDraft.markdown(" важная фраза ", sources);

        assertTrue(note.startsWith("# Черновик сравнения книг\n"));
        assertTrue(note.contains("**Буквальная поисковая фраза:** важная фраза"));
        assertTrue(note.contains("Книга \\[A\\]"));
        assertTrue(note.contains("Книга &lt;B&gt;"));
        assertTrue(note.contains("Раздел \\*A\\*"));
        assertTrue(note.contains("**Совпавших фрагментов:** 3"));
        assertTrue(note.contains("**Совпавших фрагментов:** 5"));
        assertTrue(note.contains(KnowledgeBookNoteLink.create(SHA_A, a.firstHit.passage,
                a.firstHit.passageIndex)));
        assertTrue(note.contains(KnowledgeBookNoteLink.create(SHA_B, b.firstHit.passage,
                b.firstHit.passageIndex)));
        assertTrue(note.contains("&p=0)"));
        assertFalse(note.contains("Первое совпадение\n"));
        assertFalse(note.contains("Второе совпадение\n"));
        assertTrue(note.contains("**Различия и противоречия:** _заполнить вручную"));
        assertFalse(note.contains("# Цитата из книги"));
        assertTrue(KnowledgeBookComparisonDraft.suggestedName("важная фраза", sources)
                .matches("book-compare-[0-9a-f]{16}\\.md"));
        assertEquals(KnowledgeBookComparisonDraft.suggestedName("важная фраза", sources),
                KnowledgeBookComparisonDraft.suggestedName(" важная фраза ", sources));
    }

    @Test public void rejectTooFewDuplicatesUnsafeQueryAndUnlinkablePassages() {
        final KnowledgeBookLibrarySearch.BookCount a = source(SHA_A, "A", "Раздел", "A", 1);
        final KnowledgeBookLibrarySearch.BookCount b = source(SHA_B, "B", "Раздел", "B", 1);
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("слово", Arrays.asList(a)));
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("слово", Arrays.asList(a, a)));
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("\0слово", Arrays.asList(a, b)));
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown(" ", Arrays.asList(a, b)));
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("слово", null));
        assertInvalid(() -> KnowledgeBookComparisonDraft.suggestedName("слово", Arrays.asList(a)));
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("слово", Arrays.asList(
                a, source(SHA_B, "B", "Раздел", "B", 0))));
        final KnowledgeBookStore.Book other = new KnowledgeBookStore.Book("Other",
                new File(SHA_B + ".txt"), "txt");
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("слово", Arrays.asList(
                a, new KnowledgeBookLibrarySearch.BookCount(other, 3,
                        new KnowledgeBookText.Passage("Раздел", 1, "Текст"), -1))));
        final KnowledgeBookLibrarySearch.BookCount inconsistent =
                new KnowledgeBookLibrarySearch.BookCount(other, 3, null, -1);
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("слово", Arrays.asList(
                a, inconsistent)));
    }

    @Test public void comparisonPreservesIndexedFirstMatchForRepeatedText() throws Exception {
        final KnowledgeBookLibrarySearch.BookCount a = source(SHA_A, "A", "Раздел", "Повтор", 2);
        final KnowledgeBookStore.Book other = new KnowledgeBookStore.Book("B",
                new File(SHA_B + ".md"), "md");
        final KnowledgeBookText.Passage repeated =
                new KnowledgeBookText.Passage("Раздел", 1, "Повтор");
        final KnowledgeBookLibrarySearch.BookCount b = new KnowledgeBookLibrarySearch.BookCount(
                other, 2, repeated, 1);
        final String note = KnowledgeBookComparisonDraft.markdown("повтор", Arrays.asList(a, b));
        assertTrue(note.contains(KnowledgeBookNoteLink.create(SHA_B, repeated, 1)));
        assertTrue(note.contains("&p=1)"));
    }

    @Test public void allowsSixMatchingBooksButNotSeven() throws Exception {
        final List<KnowledgeBookLibrarySearch.BookCount> items = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            final char letter = (char) ('1' + i);
            final String sha = new String(new char[64]).replace('\0', letter);
            items.add(source(sha, "Книга " + i, "Раздел", "Слова " + i, 1));
        }
        assertEquals(6, count(KnowledgeBookComparisonDraft.markdown("слова",
                items.subList(0, 6)), "[Проверить первое совпадение в DPKS]"));
        assertInvalid(() -> KnowledgeBookComparisonDraft.markdown("слова", items));
    }

    private static KnowledgeBookLibrarySearch.BookCount source(
            final String sha, final String title, final String section,
            final String passageText, final int matched) {
        final KnowledgeBookStore.Book book = new KnowledgeBookStore.Book(
                title, new File(sha + ".txt"), "txt");
        return new KnowledgeBookLibrarySearch.BookCount(book, matched,
                new KnowledgeBookText.Passage(section, 1, passageText), 0);
    }

    private static int count(final String text, final String needle) {
        int total = 0;
        for (int from = 0; (from = text.indexOf(needle, from)) >= 0; from += needle.length()) {
            total++;
        }
        return total;
    }

    private interface Checked { void run() throws IOException; }

    private static void assertInvalid(final Checked work) {
        try {
            work.run();
            fail("Expected IOException");
        } catch (IOException expected) {
            // No unsupported or ungrounded comparison note is written.
        }
    }
}
