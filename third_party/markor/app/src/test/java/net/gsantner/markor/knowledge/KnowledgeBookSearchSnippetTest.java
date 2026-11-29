/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import static org.junit.Assert.*;

public class KnowledgeBookSearchSnippetTest {
    @Test public void lateExactMatchIsVisibleAndSourceTextIsNotInvented() {
        final String original = "Вступление ".repeat(30) + "Доказательный фрагмент в конце.";
        final String preview = KnowledgeBookSearchSnippet.preview(original, "ФРАГМЕНТ", 100);
        assertTrue(preview.contains("фрагмент"));
        assertTrue(preview.startsWith("…"));
        assertFalse(preview.contains("Вступление Вступление Вступление Вступление Вступление"));
        assertFalse(preview.endsWith("…"));
    }

    @Test public void readingModeAndNewlinesStayBounded() {
        assertEquals("Короткий текст", KnowledgeBookSearchSnippet.preview("Короткий текст", "", 40));
        assertEquals("Первая Вторая", KnowledgeBookSearchSnippet.preview("Первая\nВторая", null, 40));
        assertTrue(KnowledgeBookSearchSnippet.preview("a".repeat(300), "отсутствует", 40)
                .endsWith("…"));
    }

    @Test public void supplementaryCharactersAreNotSplitAtPageEdges() {
        final String original = "😀".repeat(50) + " Слово " + "😀".repeat(50);
        final String preview = KnowledgeBookSearchSnippet.preview(original, "СЛОВО", 41);
        assertTrue(preview.contains("Слово"));
        for (int i = 0; i < preview.length(); i++) {
            if (Character.isHighSurrogate(preview.charAt(i))) {
                assertTrue(i + 1 < preview.length() && Character.isLowSurrogate(preview.charAt(i + 1)));
            }
            if (Character.isLowSurrogate(preview.charAt(i))) {
                assertTrue(i > 0 && Character.isHighSurrogate(preview.charAt(i - 1)));
            }
        }
    }

    @Test public void rejectsUnboundedPreviewRequests() {
        for (final int budget : new int[]{0, 19, 501, Integer.MAX_VALUE}) {
            try {
                KnowledgeBookSearchSnippet.preview("Текст", "Текст", budget);
                fail("Invalid preview budget accepted");
            } catch (IllegalArgumentException expected) { /* Strict bounded UI previews. */ }
        }
    }
}
