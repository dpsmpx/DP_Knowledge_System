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
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookLibraryQuestionWorksheetTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void exportsOnlyTwoChosenBooksAndLeavesAnalysisForUser() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("worksheet"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия и свет.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия передаётся.");
        final KnowledgeBookStore.Book c = imported(store, "C.md", "# C\nЭнергия хранится.");
        final List<KnowledgeBookStore.Book> all = Arrays.asList(c, a, b);
        final List<String> chosen = Arrays.asList(b.file.getName(), c.file.getName());
        final String markdown = KnowledgeBookLibraryQuestionWorksheet.markdown(store, all,
                "Как энергия передаётся?", chosen);
        assertTrue(markdown.contains("**Выбрано книг:** 2"));
        assertTrue(markdown.contains("## Источник 1: B.md"));
        assertTrue(markdown.contains("## Источник 2: C.md"));
        assertFalse(markdown.contains("## Источник 3:"));
        assertFalse(markdown.contains("## Источник 1: A.md"));
        assertTrue(markdown.contains("Энергия передаётся"));
        assertTrue(markdown.contains("**Расхождения и противоречия:** _заполнить вручную_"));
        assertFalse(markdown.contains("**Ответ ИИ:**"));
        final KnowledgeBookLibraryQuestionEvidence.Summary summary =
                KnowledgeBookLibraryQuestionEvidence.find(store, all,
                        "Как энергия передаётся?");
        for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : summary.hits) {
            if (chosen.contains(hit.book.file.getName())) {
                assertTrue(markdown.contains(KnowledgeBookNoteLink.create(
                        hit.sha256, hit.passage)));
            } else {
                assertFalse(markdown.contains(KnowledgeBookNoteLink.create(
                        hit.sha256, hit.passage)));
            }
        }
    }

    @Test public void duplicateMissingAndStaleSelectionsFailClosed() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("invalid"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия передаётся.");
        final List<KnowledgeBookStore.Book> all = Arrays.asList(a, b);
        reject(store, all, "энергия", Collections.singletonList(a.file.getName()));
        reject(store, all, "энергия", Arrays.asList(a.file.getName(), a.file.getName()));
        reject(store, all, "энергия", Arrays.asList(a.file.getName(), "bad.md"));
        reject(store, all, "что это такое?", Arrays.asList(a.file.getName(), b.file.getName()));
        try (FileOutputStream output = new FileOutputStream(a.file, true)) {
            output.write("tampered".getBytes(StandardCharsets.UTF_8));
        }
        // Even though two selected names are valid, a changed original aborts the whole sheet.
        reject(store, all, "энергия", Arrays.asList(a.file.getName(), b.file.getName()));
    }

    @Test public void filenameIsDeterministicOrderIndependentAndDoesNotLeakQuestion()
            throws Exception {
        final String a = "a".repeat(64) + ".md";
        final String b = "b".repeat(64) + ".epub";
        final String c = "c".repeat(64) + ".pdf";
        final String one = KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия атома?", Arrays.asList(a, b));
        assertTrue(one.matches("book-question-library-[0-9a-f]{16}\\.md"));
        assertEquals(one, KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия атома?", Arrays.asList(b, a)));
        assertNotEquals(one, KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия атома?", Arrays.asList(a, c)));
        assertNotEquals(one, KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия молекул?", Arrays.asList(a, b)));
        assertFalse(one.contains("Энергия"));
        assertFalse(one.contains("aaaaaaaa"));
        try {
            KnowledgeBookLibraryQuestionWorksheet.suggestedName("Энергия?",
                    Arrays.asList(a, a));
            fail("Duplicate book name accepted");
        } catch (IOException expected) { /* No collision from repeated selection. */ }
    }

    @Test public void damagedUnselectedBookAlsoBlocksCompleteResearchSheet() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("all-verified"));
        final KnowledgeBookStore.Book notChosen = imported(store, "A.md", "# A\nЭнергия.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия и свет.");
        final KnowledgeBookStore.Book c = imported(store, "C.md", "# C\nЭнергия и тепло.");
        try (FileOutputStream output = new FileOutputStream(notChosen.file, true)) {
            output.write("tampered".getBytes(StandardCharsets.UTF_8));
        }
        reject(store, Arrays.asList(notChosen, b, c), "энергия",
                Arrays.asList(b.file.getName(), c.file.getName()));
    }

    private static KnowledgeBookStore.Book imported(final KnowledgeBookStore store,
                                                    final String title, final String body)
            throws IOException {
        return store.importBook(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                title);
    }

    private static void reject(final KnowledgeBookStore store,
                               final List<KnowledgeBookStore.Book> sources,
                               final String question, final List<String> names) throws Exception {
        try {
            KnowledgeBookLibraryQuestionWorksheet.markdown(store, sources, question, names);
            fail("Unsafe cross-book worksheet was accepted");
        } catch (IOException expected) { /* No partial sheet. */ }
    }
}
