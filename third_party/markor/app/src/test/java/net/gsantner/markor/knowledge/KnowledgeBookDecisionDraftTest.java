/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.*;

public class KnowledgeBookDecisionDraftTest {
    private static final String SHA = "d".repeat(64);
    private static final KnowledgeBookText.Passage SOURCE =
            new KnowledgeBookText.Passage("Глава", 4, "Исходная строка книги");

    @Test public void userClaimIsUnverifiedEscapedAndSourceLinked() throws Exception {
        final String draft = KnowledgeBookDecisionDraft.markdown("Книга", SHA, SOURCE,
                "<b>Мой тезис</b> [ссылка](http://x)\n# второй тезис\u202e",
                "Проверить другое издание & контраргументы");
        assertTrue(draft.contains("> Исходная строка книги"));
        assertTrue(draft.contains(KnowledgeBookNoteLink.create(SHA, SOURCE)));
        assertTrue(draft.contains("Утверждение пользователя для проверки"));
        assertTrue(draft.contains("черновик; не принято и не доказано"));
        assertTrue(draft.contains("&lt;b&gt;Мой тезис&lt;/b&gt;"));
        assertTrue(draft.contains("\\[ссылка\\]"));
        assertTrue(draft.contains("\\# второй тезис"));
        assertTrue(draft.contains("другое издание &amp; контраргументы"));
        assertFalse(draft.contains("<b>"));
        assertFalse(draft.contains("\u202e"));
        assertTrue(draft.contains("вне журнала решений"));
        assertEquals("book-review-dddddddddddd-p4.md",
                KnowledgeBookDecisionDraft.suggestedName(SHA, SOURCE));
    }

    @Test public void missingChecksStayExplicitlyUnresolved() throws Exception {
        final String draft = KnowledgeBookDecisionDraft.markdown("Книга", SHA, SOURCE,
                "Моя гипотеза", " \n ");
        assertTrue(draft.contains("Не заполнено. Требуется отдельная оценка источника"));
        assertTrue(draft.contains("не становится фактом или решением DPKS автоматически"));
    }

    @Test public void pdfCandidateRetainsExactPageAndFragment() throws Exception {
        final KnowledgeBookText.Passage page = new KnowledgeBookText.Passage(
                "Страница 14", 3, "Строка PDF", "фрагмент");
        final String markdown = KnowledgeBookDecisionDraft.markdown("Книга.pdf", SHA, page,
                "Проверить цитату", "Сравнить издания");
        assertTrue(markdown.contains("**Страница:** 14"));
        assertTrue(markdown.contains("**Фрагмент:** 3"));
        assertTrue(markdown.contains(KnowledgeBookNoteLink.create(SHA, page)));
        assertEquals("book-review-dddddddddddd-page14-f3.md",
                KnowledgeBookDecisionDraft.suggestedName(SHA, page));
    }

    @Test public void oversizedOrMissingUserInputsFailClosed() throws Exception {
        for (final String invalid : new String[]{null, "", " \n ", "A".repeat(1_501)}) {
            try {
                KnowledgeBookDecisionDraft.markdown("Книга", SHA, SOURCE, invalid, "Проверка");
                fail("Invalid claim accepted");
            } catch (IOException expected) { /* Explicit user claim required. */ }
        }
        try {
            KnowledgeBookDecisionDraft.markdown("Книга", SHA, SOURCE,
                    "Тезис", "C".repeat(2_001));
            fail("Oversized review plan accepted");
        } catch (IOException expected) { /* Bounded review. */ }
        try {
            KnowledgeBookDecisionDraft.markdown("Книга", "BAD", SOURCE, "Тезис", "Проверка");
            fail("Unbound source accepted");
        } catch (IOException expected) { /* Book SHA must be valid. */ }
        try {
            KnowledgeBookDecisionDraft.markdown("Книга", SHA,
                    new KnowledgeBookText.Passage("Глава", 2, "&".repeat(18_500)),
                    "&".repeat(1_500), "&".repeat(2_000));
            fail("Combined escaped Markdown budget exceeded");
        } catch (IOException expected) { /* Quote + claim + checks have one 96 KiB cap. */ }
    }
}
