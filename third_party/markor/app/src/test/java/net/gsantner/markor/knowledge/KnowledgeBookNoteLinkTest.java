/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;

import static org.junit.Assert.*;

public class KnowledgeBookNoteLinkTest {
    private static final String ORIGINAL_SHA = "a".repeat(64);

    @Test public void linkContainsNoPlaintextAndTargetsExactPageAndFragment() throws Exception {
        final KnowledgeBookText.Passage page = new KnowledgeBookText.Passage(
                "Страница 12", 3, "Конфиденциальная цитата", "фрагмент");
        final String uri = KnowledgeBookNoteLink.create(ORIGINAL_SHA, page);
        assertFalse(uri.contains("Конфиденциальная"));
        assertEquals(ORIGINAL_SHA, KnowledgeBookNoteLink.parse(uri).originalSha256);
        assertNotNull(KnowledgeBookNoteLink.findFirst("[Источник](" + uri + ")"));

        final KnowledgeBookText.Result book = new KnowledgeBookText.Result(Arrays.asList(
                new KnowledgeBookText.Passage("Страница 12", 2, "Перед цитатой", "фрагмент"),
                page,
                new KnowledgeBookText.Passage("Страница 13", 3,
                        "Конфиденциальная цитата", "фрагмент")));
        assertSame(page, KnowledgeBookNoteLink.findVerifiedPassage(
                book, KnowledgeBookNoteLink.parse(uri)));
    }

    @Test public void tableCellLinkCannotBeReusedForAParagraphOrChangedCell() throws Exception {
        final KnowledgeBookText.Passage cell = new KnowledgeBookText.Passage(
                "Таблица", 2, "42", "ячейка");
        final KnowledgeBookNoteLink.Reference ref = KnowledgeBookNoteLink.parse(
                KnowledgeBookNoteLink.create(ORIGINAL_SHA, cell));
        assertNotNull(ref);
        final KnowledgeBookText.Result current = new KnowledgeBookText.Result(Arrays.asList(
                new KnowledgeBookText.Passage("Таблица", 2, "42"),
                cell,
                new KnowledgeBookText.Passage("Таблица", 2, "43", "ячейка")));
        assertSame(cell, KnowledgeBookNoteLink.findVerifiedPassage(current, ref));
        try {
            KnowledgeBookNoteLink.findVerifiedPassage(new KnowledgeBookText.Result(Arrays.asList(
                    new KnowledgeBookText.Passage("Таблица", 2, "42"))), ref);
            fail("A paragraph must not masquerade as a verified table cell");
        } catch (IOException expected) { /* Unit is part of the fingerprint. */ }
    }

    @Test public void figureAndDefinitionLinksRequireTheOriginalUnit() throws Exception {
        final KnowledgeBookText.Passage caption = new KnowledgeBookText.Passage(
                "Иллюстрации", 1, "Рис. 1", "подпись иллюстрации");
        final KnowledgeBookText.Passage definition = new KnowledgeBookText.Passage(
                "Иллюстрации", 2, "Объяснение", "определение");
        final KnowledgeBookNoteLink.Reference captionRef = KnowledgeBookNoteLink.parse(
                KnowledgeBookNoteLink.create(ORIGINAL_SHA, caption));
        final KnowledgeBookNoteLink.Reference definitionRef = KnowledgeBookNoteLink.parse(
                KnowledgeBookNoteLink.create(ORIGINAL_SHA, definition));
        final KnowledgeBookText.Result book = new KnowledgeBookText.Result(Arrays.asList(
                new KnowledgeBookText.Passage("Иллюстрации", 1, "Рис. 1"),
                caption, definition));
        assertSame(caption, KnowledgeBookNoteLink.findVerifiedPassage(book, captionRef));
        assertSame(definition, KnowledgeBookNoteLink.findVerifiedPassage(book, definitionRef));
        try {
            KnowledgeBookNoteLink.findVerifiedPassage(new KnowledgeBookText.Result(Arrays.asList(
                    new KnowledgeBookText.Passage("Иллюстрации", 2,
                            "Объяснение", "абзац"))), definitionRef);
            fail("A paragraph must not impersonate a definition");
        } catch (IOException expected) { /* Exact type is part of the fingerprint. */ }
    }

    @Test public void preformattedCodeLinkRejectsWhitespaceChangesOrParagraphImpersonation()
            throws Exception {
        final KnowledgeBookText.Passage code = new KnowledgeBookText.Passage(
                "Примеры", 3, "  x\n    y", "код");
        final KnowledgeBookNoteLink.Reference ref = KnowledgeBookNoteLink.parse(
                KnowledgeBookNoteLink.create(ORIGINAL_SHA, code));
        assertNotNull(ref);
        assertSame(code, KnowledgeBookNoteLink.findVerifiedPassage(
                new KnowledgeBookText.Result(Arrays.asList(code)), ref));
        for (final KnowledgeBookText.Passage other : Arrays.asList(
                new KnowledgeBookText.Passage("Примеры", 3, "  x\n   y", "код"),
                new KnowledgeBookText.Passage("Примеры", 3, "x y", "код"),
                new KnowledgeBookText.Passage("Примеры", 3, "  x\n    y"))) {
            try {
                KnowledgeBookNoteLink.findVerifiedPassage(
                        new KnowledgeBookText.Result(Arrays.asList(other)), ref);
                fail("Changed code source or unit was trusted");
            } catch (IOException expected) { /* Source whitespace is part of the fingerprint. */ }
        }
    }

    @Test public void changedSourceDoesNotMasqueradeAsVerifiedCitation() throws Exception {
        final KnowledgeBookText.Passage original = new KnowledgeBookText.Passage(
                "Глава", 1, "Важный текст");
        final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(
                KnowledgeBookNoteLink.create(ORIGINAL_SHA, original));
        final KnowledgeBookText.Result changed = new KnowledgeBookText.Result(Arrays.asList(
                new KnowledgeBookText.Passage("Глава", 1, "Изменённый текст")));
        try {
            KnowledgeBookNoteLink.findVerifiedPassage(changed, reference);
            fail("Tampered quote was accepted");
        } catch (IOException expected) { /* Fail closed. */ }
    }

    @Test public void identicalPassagesWithRestartedSectionNumbersAreAmbiguous()
            throws Exception {
        final KnowledgeBookText.Passage first = new KnowledgeBookText.Passage(
                "Повторный раздел", 1, "Одинаковый тезис");
        final KnowledgeBookText.Passage second = new KnowledgeBookText.Passage(
                "Повторный раздел", 1, "Одинаковый тезис");
        final KnowledgeBookText.Passage neighbor = new KnowledgeBookText.Passage(
                "Повторный раздел", 2, "Одинаковый тезис");
        final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(
                KnowledgeBookNoteLink.create(ORIGINAL_SHA, first));
        assertNotNull(reference);
        // Same literal text with a different paragraph number is still distinct.
        assertSame(first, KnowledgeBookNoteLink.findVerifiedPassage(
                new KnowledgeBookText.Result(Arrays.asList(first, neighbor)), reference));
        try {
            KnowledgeBookNoteLink.findVerifiedPassage(
                    new KnowledgeBookText.Result(Arrays.asList(first, neighbor, second)),
                    reference);
            fail("A collision in exact source locations silently opened the first passage");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Ambiguous citation"));
        }
    }

    @Test public void malformedUriNeverTriggersBookLookup() throws Exception {
        final String valid = KnowledgeBookNoteLink.create(ORIGINAL_SHA,
                new KnowledgeBookText.Passage("Раздел", 1, "Текст"));
        assertNull(KnowledgeBookNoteLink.parse(valid.replace("source/", "../")));
        assertNull(KnowledgeBookNoteLink.parse(valid + "&outside=true"));
        assertNull(KnowledgeBookNoteLink.parse(valid.replace("dpksbook:", "https:")));
        assertNull(KnowledgeBookNoteLink.parse(valid.toUpperCase()));
        assertNull(KnowledgeBookNoteLink.findFirst("Незавершённая [ссылка](dpksbook://source/bad)"));
    }

    @Test public void citationMarkdownIncludesAnObsidianClickableSourceLink() throws Exception {
        final KnowledgeBookText.Passage passage = new KnowledgeBookText.Passage(
                "Раздел", 1, "Цитата & <скрипт>");
        final String markdown = KnowledgeBookCitation.markdown("Книга", ORIGINAL_SHA, passage);
        assertTrue(markdown.contains("[Открыть источник и проверить цитату в DPKS](dpksbook://source/"));
        assertNotNull(KnowledgeBookNoteLink.findFirst(markdown));
        assertTrue(markdown.contains("&lt;скрипт&gt;"));
    }
}
