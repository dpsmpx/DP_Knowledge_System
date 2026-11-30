/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookQuestionEvidenceTest {
    @Test public void lexicallyRankedExcerptsAreNotGeneratedAnswers() throws Exception {
        final KnowledgeBookText.Passage a = passage(1, "Нейросети могут распознавать образы.");
        final KnowledgeBookText.Passage b = passage(2, "Образы распознаются через примеры.");
        final KnowledgeBookText.Passage c = passage(3,
                "Нейросети распознают образы на основе данных.");
        final KnowledgeBookQuestionEvidence.Summary summary = KnowledgeBookQuestionEvidence.find(
                result(a, b, c), "Как нейросети распознают образы?");
        assertEquals(3, summary.questionTerms);
        assertEquals(Arrays.asList("нейросети", "распознают", "образы"), summary.terms);
        assertEquals(3, summary.scannedPassages);
        assertEquals(3, summary.hits.size());
        assertSame(c, summary.hits.get(0).passage);
        assertEquals(3, summary.hits.get(0).matchedTerms);
        assertEquals("нейросети, распознают, образы", summary.matchedWords(summary.hits.get(0)));
        assertEquals("", summary.missingWords(summary.hits.get(0)));
        assertEquals(2, summary.hits.get(0).passageIndex);
        assertSame(a, summary.hits.get(1).passage);
        assertEquals(2, summary.hits.get(1).matchedTerms);
        assertEquals("нейросети, образы", summary.matchedWords(summary.hits.get(1)));
        assertEquals("распознают", summary.missingWords(summary.hits.get(1)));
        assertSame(b, summary.hits.get(2).passage);
        assertEquals(1, summary.hits.get(2).matchedTerms);
        assertEquals("образы", summary.matchedWords(summary.hits.get(2)));
        assertEquals("нейросети, распознают", summary.missingWords(summary.hits.get(2)));
        assertEquals("Нейросети распознают образы на основе данных.",
                summary.hits.get(0).passage.text);
    }

    @Test public void tiesKeepOriginalBookOrderAndRepeatsDoNotInflateCoverage()
            throws Exception {
        final KnowledgeBookText.Result book = result(
                passage(1, "Данные, данные и ещё данные."),
                passage(2, "Данные отличаются от информации."),
                passage(3, "Данные есть данные."));
        final KnowledgeBookQuestionEvidence.Summary summary = KnowledgeBookQuestionEvidence.find(
                book, "Что такое ДАННЫЕ, данные?");
        assertEquals(1, summary.questionTerms);
        assertEquals(3, summary.hits.size());
        for (int i = 0; i < summary.hits.size(); i++) {
            assertEquals(i, summary.hits.get(i).passageIndex);
            assertEquals(1, summary.hits.get(i).matchedTerms);
        }
    }

    @Test public void coverageWordsAreImmutableOrderedAndNeverAddedFromSectionTitle()
            throws Exception {
        final KnowledgeBookQuestionEvidence.Summary summary = KnowledgeBookQuestionEvidence.find(
                result(passage(1, "ЭНЕРГИЯ, энергия и тепло!"),
                        passage(2, "Только энтропия.")), "Что такое ТЕПЛО энергия энтропия?");
        assertEquals(Arrays.asList("тепло", "энергия", "энтропия"), summary.terms);
        assertEquals("тепло, энергия", summary.matchedWords(summary.hits.get(0)));
        assertEquals("энтропия", summary.missingWords(summary.hits.get(0)));
        assertEquals("энтропия", summary.matchedWords(summary.hits.get(1)));
        assertEquals("тепло, энергия", summary.missingWords(summary.hits.get(1)));
        try {
            summary.terms.add("ложный источник");
            fail("Query terms were mutable");
        } catch (UnsupportedOperationException expected) { /* Immutable prompt terms. */ }
    }

    @Test public void emptyOrUnmatchedQuestionNeverInventsASource() throws Exception {
        final KnowledgeBookQuestionEvidence.Summary noMatch = KnowledgeBookQuestionEvidence.find(
                result(passage(1, "Содержание книги.")), "Откуда взялась энтропия?");
        assertTrue(noMatch.hits.isEmpty());
        assertEquals(1, noMatch.scannedPassages);
        final KnowledgeBookText.Result onlySection = new KnowledgeBookText.Result(Arrays.asList(
                new KnowledgeBookText.Passage("Нейросети", 1, "Объяснение без термина.")));
        assertTrue(KnowledgeBookQuestionEvidence.find(
                onlySection, "нейросети").hits.isEmpty());
        reject(onlySection, "Что такое и где это?");
    }

    @Test public void paginationCoversAllRankedMatchesWithoutLosingLatePassages()
            throws Exception {
        final List<KnowledgeBookText.Passage> items = new ArrayList<>();
        for (int i = 0; i < 95; i++) items.add(passage(i + 1, "Результат " + i));
        final KnowledgeBookQuestionEvidence.Summary summary = KnowledgeBookQuestionEvidence.find(
                new KnowledgeBookText.Result(items), "результат");
        assertEquals(95, summary.hits.size());
        assertEquals(40, summary.page(0).size());
        assertEquals(40, summary.page(1).size());
        assertEquals(15, summary.page(2).size());
        assertTrue(summary.page(3).isEmpty());
        assertTrue(summary.page(-1).isEmpty());
        assertTrue(summary.page(Integer.MAX_VALUE).isEmpty());
        assertEquals(94, summary.page(2).get(14).passageIndex);
        try {
            summary.hits.clear();
            fail("Search result was mutable");
        } catch (UnsupportedOperationException expected) { /* Immutable snapshot. */ }
    }

    @Test public void unsafeOrExcessiveQuestionInputIsRejectedWithoutPartialRanking()
            throws Exception {
        final KnowledgeBookText.Result book = result(passage(1, "Содержание"));
        reject(book, null);
        reject(book, "");
        reject(book, "только?\u202E");
        reject(book, "слово\u0000");
        reject(book, "слово\nследующее");
        reject(book, "слово\uD800");
        reject(book, "слово\uDC00");
        reject(book, "X".repeat(241));
        reject(book, "Оченьдлинныйтермин".repeat(4));
        reject(book, "слово00 слово01 слово02 слово03 слово04 слово05 слово06 слово07 "
                + "слово08 слово09 слово10 слово11 слово12 слово13 слово14 слово15 слово16");
    }

    @Test public void matchingUncitablePassageRejectsEntireResult() throws Exception {
        final KnowledgeBookText.Result book = result(passage(1, "Термин"),
                passage(2, "Термин " + "x".repeat(20_001)));
        reject(book, "термин");
        final KnowledgeBookQuestionEvidence.Summary safe = KnowledgeBookQuestionEvidence.find(
                result(passage(1, "Термин"), passage(2, "x".repeat(20_001))), "термин");
        assertEquals(1, safe.hits.size());
    }

    @Test public void utf8AndEnglishMatchingUseExactWordsNotInferredSynonyms()
            throws Exception {
        final KnowledgeBookText.Result book = result(passage(1, "Энтропия и порядок."),
                passage(2, "The CACHE is invalidated."));
        assertEquals(1, KnowledgeBookQuestionEvidence.find(book, "Почему ЭНТРОПИЯ?")
                .hits.size());
        assertEquals(1, KnowledgeBookQuestionEvidence.find(book, "What is cache?")
                .hits.size());
        assertTrue(KnowledgeBookQuestionEvidence.find(book, "порядочный")
                .hits.isEmpty());
    }

    @Test public void interruptedSearchStopsBeforeProducingPartialEvidence()
            throws Exception {
        Thread.currentThread().interrupt();
        try {
            reject(result(passage(1, "Тест")), "тест");
        } finally {
            Thread.interrupted();
        }
    }

    private static KnowledgeBookText.Passage passage(final int number, final String text) {
        return new KnowledgeBookText.Passage("Раздел", number, text);
    }

    private static KnowledgeBookText.Result result(final KnowledgeBookText.Passage... items) {
        return new KnowledgeBookText.Result(Arrays.asList(items));
    }

    private static void reject(final KnowledgeBookText.Result source, final String question)
            throws Exception {
        try {
            KnowledgeBookQuestionEvidence.find(source, question);
            fail("Unsafe or invalid question evidence was accepted");
        } catch (IOException expected) { /* No partial evidence. */ }
    }
}
