/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookStudyOutlineTest {
    private static final String SHA =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test public void templateKeepsRepeatedSectionsSeparateAndLinksToActualPassages()
            throws Exception {
        final KnowledgeBookText.Passage first = new KnowledgeBookText.Passage(
                "Глава <один>", 1, "Первая проверяемая фраза");
        final KnowledgeBookText.Passage second = new KnowledgeBookText.Passage(
                "Глава <один>", 2, "Вторая проверяемая фраза");
        final KnowledgeBookText.Passage third = new KnowledgeBookText.Passage(
                "Глава *два*", 1, "Третья проверяемая фраза");
        final KnowledgeBookText.Passage fourth = new KnowledgeBookText.Passage(
                "Глава <один>", 1, "Четвёртая проверяемая фраза");
        final KnowledgeBookText.Result text = book(first, second, third, fourth);
        final String markdown = KnowledgeBookStudyOutline.markdown("Книга [X]", SHA, text, 0);

        assertTrue(markdown.startsWith("# Черновик структурного конспекта книги\n"));
        assertTrue(markdown.contains("Книга \\[X\\]"));
        assertTrue(markdown.contains("1. Глава &lt;один&gt;"));
        assertTrue(markdown.contains("2. Глава \\*два\\*"));
        assertTrue(markdown.contains("3. Глава &lt;один&gt;"));
        assertTrue(markdown.contains("**Фрагментов в разделе:** 2"));
        assertEquals(3, count(markdown, "[Открыть первый фрагмент раздела в DPKS]"));
        assertEquals(1, count(markdown, KnowledgeBookNoteLink.create(SHA, first, 0) + ")"));
        assertEquals(1, count(markdown, KnowledgeBookNoteLink.create(SHA, third, 2) + ")"));
        assertEquals(1, count(markdown, KnowledgeBookNoteLink.create(SHA, fourth, 3) + ")"));
        assertEquals(0, count(markdown, KnowledgeBookNoteLink.create(SHA, second, 1) + ")"));
        assertTrue(markdown.contains("_заполнить вручную_"));
        assertFalse(markdown.contains("Первая проверяемая фраза"));
        assertFalse(markdown.contains("# Цитата из книги"));
        assertEquals("book-outline-0123456789ab-part-1.md",
                KnowledgeBookStudyOutline.suggestedName(SHA, 0));
    }

    @Test public void eachPartContainsOnlyItsFortySectionsAndHasUniqueName()
            throws Exception {
        final List<KnowledgeBookText.Passage> passages = new ArrayList<>();
        for (int i = 0; i < 91; i++) {
            passages.add(new KnowledgeBookText.Passage("Раздел " + i, 1, "Источник " + i));
        }
        final KnowledgeBookText.Result extracted = new KnowledgeBookText.Result(passages);
        final String first = KnowledgeBookStudyOutline.markdown("Сборник", SHA, extracted, 0);
        final String middle = KnowledgeBookStudyOutline.markdown("Сборник", SHA, extracted, 1);
        final String last = KnowledgeBookStudyOutline.markdown("Сборник", SHA, extracted, 2);
        assertEquals(40, count(first, "[Открыть первый фрагмент раздела в DPKS]"));
        assertEquals(40, count(middle, "[Открыть первый фрагмент раздела в DPKS]"));
        assertEquals(11, count(last, "[Открыть первый фрагмент раздела в DPKS]"));
        assertTrue(middle.contains("**Часть конспекта:** 2 из 3"));
        assertTrue(middle.contains("41. Раздел 40"));
        assertFalse(middle.contains("Раздел 0\n"));
        assertEquals("book-outline-0123456789ab-part-3.md",
                KnowledgeBookStudyOutline.suggestedName(SHA, 2));
        assertTrue(last.getBytes(StandardCharsets.UTF_8).length <= 96_000);
    }

    @Test public void rejectsInvalidIdentityMissingPagesAndUnverifiableSources() throws Exception {
        final KnowledgeBookText.Result one = book(
                new KnowledgeBookText.Passage("Раздел", 1, "Текст"));
        assertInvalid(() -> KnowledgeBookStudyOutline.markdown("", SHA, one, 0));
        assertInvalid(() -> KnowledgeBookStudyOutline.markdown("Книга", "wrong", one, 0));
        assertInvalid(() -> KnowledgeBookStudyOutline.markdown("Книга", SHA, null, 0));
        assertInvalid(() -> KnowledgeBookStudyOutline.markdown("Книга", SHA, one, -1));
        assertInvalid(() -> KnowledgeBookStudyOutline.markdown("Книга", SHA, one, 1));
        assertInvalid(() -> KnowledgeBookStudyOutline.markdown("Книга", SHA,
                new KnowledgeBookText.Result(new ArrayList<>()), 0));
        assertInvalid(() -> KnowledgeBookStudyOutline.markdown("Книга", SHA,
                book(new KnowledgeBookText.Passage("Раздел", 1, "Текст", "unknown")), 0));
        assertInvalid(() -> KnowledgeBookStudyOutline.suggestedName("invalid", 0));
        assertInvalid(() -> KnowledgeBookStudyOutline.suggestedName(SHA, -1));
    }

    private static KnowledgeBookText.Result book(final KnowledgeBookText.Passage... passages) {
        final List<KnowledgeBookText.Passage> items = new ArrayList<>();
        for (final KnowledgeBookText.Passage passage : passages) items.add(passage);
        return new KnowledgeBookText.Result(items);
    }

    private static int count(final String haystack, final String needle) {
        int total = 0;
        int offset = 0;
        while ((offset = haystack.indexOf(needle, offset)) >= 0) {
            total++;
            offset += needle.length();
        }
        return total;
    }

    private interface Checked { void run() throws IOException; }

    private static void assertInvalid(final Checked action) {
        try {
            action.run();
            fail("Expected IOException");
        } catch (IOException expected) {
            // Invalid or missing book provenance cannot produce a study outline.
        }
    }
}
