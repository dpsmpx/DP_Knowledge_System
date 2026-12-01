/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookQuestionWorksheetTest {
    private static final String HASH = "a".repeat(64);

    @Test public void manualWorksheetContainsLiteralLinksAndBlankAnswer() throws Exception {
        final KnowledgeBookText.Passage source = passage(1, "Энергия передаётся по цепи.");
        final String result = KnowledgeBookQuestionWorksheet.markdown("Учебник", HASH,
                book(source), "Как передаётся энергия?", 0);
        assertTrue(result.contains("не ответ ИИ"));
        assertTrue(result.contains("## Исходный вопрос\n\nКак передаётся энергия?"));
        assertTrue(result.contains("## Мой предварительный ответ\n\n_Заполнить вручную"));
        assertTrue(result.contains("Совпало значимых слов:** 2 из 2"));
        assertTrue(result.contains("**Буквально найдены:** передаётся, энергия"));
        assertTrue(result.contains("**Не найдены в этом фрагменте:** —"));
        assertTrue(result.contains(KnowledgeBookNoteLink.create(HASH, source, 0) + ")"));
        assertTrue(result.contains("Энергия передаётся по цепи."));
        assertFalse(result.contains("Ответ: Энергия"));
        assertFalse(result.contains("подтверждённый факт"));
    }

    @Test public void incompleteEvidenceNamesMissingLiteralWordsNotAnInventedAnswer()
            throws Exception {
        final String result = KnowledgeBookQuestionWorksheet.markdown("Учебник", HASH,
                book(passage(1, "Энергия солнца.")), "Энергия и энтропия?", 0);
        assertTrue(result.contains("**Совпало значимых слов:** 1 из 2"));
        assertTrue(result.contains("**Буквально найдены:** энергия"));
        assertTrue(result.contains("**Не найдены в этом фрагменте:** энтропия"));
        assertTrue(result.contains("**Что именно он подтверждает или опровергает:** _заполнить вручную_"));
    }

    @Test public void manualWorksheetQuotesPreviewAroundLateEvidenceNotBookOpening()
            throws Exception {
        final String opening = "Введение без ответа. ".repeat(50);
        final String result = KnowledgeBookQuestionWorksheet.markdown("Учебник", HASH,
                book(passage(1, opening + "Дальше НАХОДКА для проверки.")),
                "Что такое находка?", 0);
        assertTrue(result.contains("**Начало фрагмента (не полная цитата):**"));
        assertTrue(result.contains("НАХОДКА"));
        assertFalse(result.contains("**Начало фрагмента (не полная цитата):**\n\n> Введение"));
    }

    @Test public void onlyFirstFiveOfSelectedPageAreIncluded() throws Exception {
        final List<KnowledgeBookText.Passage> parts = new ArrayList<>();
        for (int i = 0; i < 47; i++) parts.add(passage(i + 1, "Энергия " + i));
        final KnowledgeBookText.Result original = new KnowledgeBookText.Result(parts);
        final String first = KnowledgeBookQuestionWorksheet.markdown("Учебник", HASH,
                original, "энергия", 0);
        final String next = KnowledgeBookQuestionWorksheet.markdown("Учебник", HASH,
                original, "энергия", 1);
        assertTrue(first.contains("Совпадающих фрагментов всего:** 47"));
        assertTrue(first.contains("Ссылок в этом листе:** 5"));
        assertTrue(first.contains(KnowledgeBookNoteLink.create(HASH, parts.get(0), 0) + ")"));
        assertTrue(first.contains(KnowledgeBookNoteLink.create(HASH, parts.get(4), 4) + ")"));
        assertFalse(first.contains(KnowledgeBookNoteLink.create(HASH, parts.get(5), 5) + ")"));
        assertTrue(next.contains(KnowledgeBookNoteLink.create(HASH, parts.get(40), 40) + ")"));
        assertTrue(next.contains(KnowledgeBookNoteLink.create(HASH, parts.get(44), 44) + ")"));
        assertFalse(next.contains(KnowledgeBookNoteLink.create(HASH, parts.get(45), 45) + ")"));
    }

    @Test public void manuallyChosenNonconsecutiveSourcesAreTheOnlyLinksInWorksheet()
            throws Exception {
        final List<KnowledgeBookText.Passage> parts = new ArrayList<>();
        for (int i = 0; i < 47; i++) parts.add(passage(i + 1, "Энергия " + i));
        final KnowledgeBookText.Result original = new KnowledgeBookText.Result(parts);
        final String selected = KnowledgeBookQuestionWorksheet.markdown("Учебник", HASH,
                original, "энергия", 0, Arrays.asList(2, 18, 39));
        assertTrue(selected.contains("выбраны вручную на этой странице"));
        assertTrue(selected.contains("Ссылок в этом листе:** 3"));
        assertTrue(selected.contains("**Позиция в исходной выдаче:** 3"));
        assertTrue(selected.contains("**Позиция в исходной выдаче:** 19"));
        assertTrue(selected.contains("**Позиция в исходной выдаче:** 40"));
        for (final int i : new int[]{2, 18, 39}) {
            assertTrue(selected.contains(KnowledgeBookNoteLink.create(HASH, parts.get(i), i) + ")"));
        }
        for (final int i : new int[]{0, 1, 17, 38}) {
            assertFalse(selected.contains(KnowledgeBookNoteLink.create(HASH, parts.get(i), i) + ")"));
        }
        final String lastPage = KnowledgeBookQuestionWorksheet.markdown("Учебник", HASH,
                original, "энергия", 1, Arrays.asList(1, 6));
        assertTrue(lastPage.contains("**Позиция в исходной выдаче:** 42"));
        assertTrue(lastPage.contains("**Позиция в исходной выдаче:** 47"));
        assertFalse(lastPage.contains(KnowledgeBookNoteLink.create(HASH, parts.get(40), 40) + ")"));
    }

    @Test public void invalidManualSelectionFailsClosedWithoutPartialWorksheet()
            throws Exception {
        final KnowledgeBookText.Result original = book(passage(1, "Энергия"),
                passage(2, "Энергия"), passage(3, "Энергия"));
        for (final List<Integer> invalid : Arrays.asList(
                Collections.<Integer>emptyList(), Arrays.asList(0, 0),
                Collections.singletonList(-1), Collections.singletonList(3),
                Arrays.asList(0, null), Arrays.asList(0, 1, 2, 0, 1, 2))) {
            try {
                KnowledgeBookQuestionWorksheet.markdown("Book", HASH, original,
                        "энергия", 0, invalid);
                fail("Invalid selection was accepted: " + invalid);
            } catch (IOException expected) { /* No partial worksheet. */ }
        }
    }

    @Test public void selectedSubsetChangesFilenameButNeverLeaksQuestionOrPositions()
            throws Exception {
        final String base = KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия атома?", 0);
        final String chosen = KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия атома?", 0, Arrays.asList(1, 4));
        assertNotEquals(base, chosen);
        assertTrue(chosen.matches("book-question-a{12}-q[0-9a-f]{12}-part-1-s[0-9a-f]{12}\\.md"));
        assertFalse(chosen.contains("Энергия"));
        assertEquals(chosen, KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия атома?", 0, Arrays.asList(1, 4)));
        assertNotEquals(chosen, KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия атома?", 0, Arrays.asList(1, 5)));
        try {
            KnowledgeBookQuestionWorksheet.suggestedName(HASH, "Энергия атома?", 0,
                    Arrays.asList(1, 1));
            fail("Duplicate filename selection was accepted");
        } catch (IOException expected) { /* Safe. */ }
    }

    @Test public void sourceAndQuestionMarkupAreRenderedAsInertText() throws Exception {
        final String markdown = KnowledgeBookQuestionWorksheet.markdown("<Book> & *Title*", HASH,
                book(passage(1, "Энергия <img src=x> [инъекция](https://x.invalid)")),
                "Где энергия <script>?", 0);
        assertTrue(markdown.contains("&lt;Book&gt; &amp; \\*Title\\*"));
        assertTrue(markdown.contains("энергия &lt;script&gt;?"));
        assertTrue(markdown.contains("&lt;img src=x&gt;"));
        assertTrue(markdown.contains("\\[инъекция\\]"));
        assertFalse(markdown.contains("<img"));
    }

    @Test public void missingEvidenceAndOutOfRangePagesAreRejected() throws Exception {
        final KnowledgeBookText.Result original = book(passage(1, "Набор данных."));
        reject(original, "энтропия", 0);
        reject(original, "данных", -1);
        reject(original, "данных", 1);
        reject(original, "данных", Integer.MAX_VALUE);
        reject(original, "такое и как?", 0);
    }

    @Test public void forgedIdentityAndUnsafeContentAreRejected() throws Exception {
        final KnowledgeBookText.Result original = book(passage(1, "Энергия"));
        try {
            KnowledgeBookQuestionWorksheet.markdown("Book", "b", original, "энергия", 0);
            fail("Invalid SHA-256 was accepted");
        } catch (IOException expected) { /* Safe. */ }
        try {
            KnowledgeBookQuestionWorksheet.markdown("", HASH, original, "энергия", 0);
            fail("Missing book title was accepted");
        } catch (IOException expected) { /* Safe. */ }
        reject(original, "энергия\u202E", 0);
        reject(book(passage(1, "Энергия" + " ".repeat(20_001))), "энергия", 0);
    }

    @Test public void filenameDependsOnQuestionAndPageWithoutExposingQuestion()
            throws Exception {
        final String first = KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия атома?", 0);
        assertEquals(first, KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия атома?", 0));
        assertTrue(first.matches("book-question-a{12}-q[0-9a-f]{12}-part-1\\.md"));
        assertFalse(first.contains("Энергия"));
        assertFalse(first.equals(KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия молекул?", 0)));
        assertFalse(first.equals(KnowledgeBookQuestionWorksheet.suggestedName(HASH,
                "Энергия атома?", 1)));
        try {
            KnowledgeBookQuestionWorksheet.suggestedName(HASH, "энергия\nатом", 0);
            fail("Unsafe filename input was accepted");
        } catch (IOException expected) { /* Safe. */ }
    }

    private static KnowledgeBookText.Passage passage(final int number, final String text) {
        return new KnowledgeBookText.Passage("Раздел", number, text);
    }

    private static KnowledgeBookText.Result book(final KnowledgeBookText.Passage... items) {
        return new KnowledgeBookText.Result(Arrays.asList(items));
    }

    private static void reject(final KnowledgeBookText.Result source, final String question,
                               final int page) throws Exception {
        try {
            KnowledgeBookQuestionWorksheet.markdown("Book", HASH, source, question, page);
            fail("Invalid worksheet evidence was accepted");
        } catch (IOException expected) { /* No partial worksheet. */ }
    }
}
