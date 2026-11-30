/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public class KnowledgeBookCitationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void quotesRemainGroundedAndCannotInjectHtmlOrMarkdown() throws Exception {
        final String sha = "a".repeat(64);
        final KnowledgeBookText.Passage passage = new KnowledgeBookText.Passage(
                "Глава *1*", 7, "<script>alert(1)</script> & **важное**\n[не ссылка](https://x)\u202e");
        final String markdown = KnowledgeBookCitation.markdown("Книга #1", sha, passage);
        assertTrue(markdown.contains("**Книга:** Книга \\#1"));
        assertTrue(markdown.contains("**Раздел:** Глава \\*1\\*"));
        assertTrue(markdown.contains("**Абзац:** 7"));
        assertTrue(markdown.contains("SHA-256 оригинала:** `" + sha + "`"));
        assertTrue(markdown.contains("&lt;script&gt;"));
        assertTrue(markdown.contains("&amp; \\*\\*важное\\*\\*"));
        assertFalse(markdown.contains("<script>"));
        assertFalse(markdown.contains("\u202e"));
        assertFalse(markdown.contains("[не ссылка](https://x)"));
        assertEquals("book-quote-aaaaaaaaaaaa-p7.md",
                KnowledgeBookCitation.suggestedName(sha, passage));
    }

    @Test public void invalidHashOrOversizeQuoteDoesNotProduceNote() throws Exception {
        final KnowledgeBookText.Passage passage = new KnowledgeBookText.Passage("Раздел", 1, "Текст");
        reject("ABC", passage);
        reject("Z".repeat(64), passage);
        final StringBuilder longQuote = new StringBuilder();
        for (int i = 0; i < 20_001; i++) longQuote.append('x');
        reject("b".repeat(64), new KnowledgeBookText.Passage("Раздел", 1,
                longQuote.toString()));
    }

    @Test public void pdfQuoteExportsExplicitPageAndFragment() throws Exception {
        final KnowledgeBookText.Passage passage = new KnowledgeBookText.Passage(
                "Страница 14", 3, "Фрагмент первоисточника", "фрагмент");
        final String sha = "b".repeat(64);
        final String markdown = KnowledgeBookCitation.markdown("Иллюстрации.pdf", sha, passage);
        assertTrue(markdown.contains("**Страница:** 14"));
        assertTrue(markdown.contains("**Фрагмент:** 3"));
        assertEquals("book-quote-bbbbbbbbbbbb-page14-f3.md",
                KnowledgeBookCitation.suggestedName(sha, passage));
    }

    @Test public void tableCellsAndCaptionsAreLabeledAsExtractedUnits() throws Exception {
        final String sha = "c".repeat(64);
        final KnowledgeBookText.Passage cell = new KnowledgeBookText.Passage(
                "Измерения", 4, "Значение | 42", "ячейка");
        final String cellNote = KnowledgeBookCitation.markdown("Данные.xhtml", sha, cell);
        assertTrue(cellNote.contains("**Раздел:** Измерения"));
        assertTrue(cellNote.contains("**Ячейка:** 4"));
        assertTrue(cellNote.contains("Значение \\| 42"));
        assertEquals("book-quote-cccccccccccc-cell4.md",
                KnowledgeBookCitation.suggestedName(sha, cell));
        final KnowledgeBookText.Passage caption = new KnowledgeBookText.Passage(
                "Измерения", 1, "Таблица 1", "подпись таблицы");
        final String captionNote = KnowledgeBookCitation.markdown("Данные.xhtml", sha, caption);
        assertTrue(captionNote.contains("**Подпись таблицы:** 1"));
        assertEquals("book-quote-cccccccccccc-caption1.md",
                KnowledgeBookCitation.suggestedName(sha, caption));
    }

    @Test public void figureCaptionTermAndDefinitionHaveHonestCitationLabels() throws Exception {
        final String sha = "d".repeat(64);
        final KnowledgeBookText.Passage figure = new KnowledgeBookText.Passage(
                "Глава", 1, "Схема <входа>", "подпись иллюстрации");
        final KnowledgeBookText.Passage term = new KnowledgeBookText.Passage(
                "Глава", 2, "Энтропия", "термин");
        final KnowledgeBookText.Passage definition = new KnowledgeBookText.Passage(
                "Глава", 3, "Мера | неопределённости", "определение");
        assertTrue(KnowledgeBookCitation.markdown("Книга", sha, figure)
                .contains("**Подпись иллюстрации:** 1"));
        assertTrue(KnowledgeBookCitation.markdown("Книга", sha, figure)
                .contains("&lt;входа&gt;"));
        assertTrue(KnowledgeBookCitation.markdown("Книга", sha, term)
                .contains("**Термин:** 2"));
        assertTrue(KnowledgeBookCitation.markdown("Книга", sha, definition)
                .contains("**Определение:** 3"));
        assertTrue(KnowledgeBookCitation.markdown("Книга", sha, definition)
                .contains("Мера \\| неопределённости"));
        assertEquals("book-quote-dddddddddddd-figcaption1.md",
                KnowledgeBookCitation.suggestedName(sha, figure));
        assertEquals("book-quote-dddddddddddd-term2.md",
                KnowledgeBookCitation.suggestedName(sha, term));
        assertEquals("book-quote-dddddddddddd-definition3.md",
                KnowledgeBookCitation.suggestedName(sha, definition));
    }

    @Test public void preformattedCodeCitationPreservesLineOrderAndEscapesMarkup()
            throws Exception {
        final String sha = "e".repeat(64);
        final KnowledgeBookText.Passage source = new KnowledgeBookText.Passage(
                "Примеры", 2, "  if (x < 2) {\n    print(\"a|b\");\n  }", "код");
        final String markdown = KnowledgeBookCitation.markdown("Техническая.xhtml", sha, source);
        assertTrue(markdown.contains("**Код:** 2"));
        assertTrue(markdown.contains(">   if (x &lt; 2) {\n"
                + ">     print(\"a\\|b\");\n>   }"));
        assertFalse(markdown.contains("< 2"));
        assertEquals("book-quote-eeeeeeeeeeee-code2.md",
                KnowledgeBookCitation.suggestedName(sha, source));
        assertNotNull(KnowledgeBookNoteLink.findGeneratedCitation(markdown));
    }

    @Test public void sourceHashDetectsTamperingBeforeCitationExport() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("books"));
        final KnowledgeBookStore.Book book = store.importBook(new ByteArrayInputStream(
                "# Тема\nДостоверная цитата".getBytes(StandardCharsets.UTF_8)), "book.md");
        store.verify(book);
        try (FileOutputStream output = new FileOutputStream(book.file, true)) {
            output.write(" чужой текст".getBytes(StandardCharsets.UTF_8));
        }
        try {
            store.verify(book);
            fail("Tampered original was trusted");
        } catch (IOException expected) { /* Reject stale, corrupted evidence. */ }
    }

    private static void reject(final String hash, final KnowledgeBookText.Passage passage)
            throws Exception {
        try {
            KnowledgeBookCitation.markdown("Книга", hash, passage);
            fail("Unsafe citation accepted");
        } catch (IOException expected) { /* No output. */ }
    }
}
