/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

public class KnowledgeBookSearchSnippetTest {
    @Test public void lateExactMatchIsVisibleAndSourceTextIsNotInvented() {
        final String original = "Вступление ".repeat(30) + "Доказательный фрагмент в конце.";
        final String preview = KnowledgeBookSearchSnippet.preview(original, "ФРАГМЕНТ", 100);
        assertTrue(preview.contains("фрагмент"));
        assertTrue(preview.startsWith("…"));
        assertTrue(preview.length() <= 102); // 100 source chars plus at most two ellipses.
        assertFalse(preview.endsWith("…"));
    }

    @Test public void readingModeAndNewlinesStayBounded() {
        assertEquals("Короткий текст", KnowledgeBookSearchSnippet.preview("Короткий текст", "", 40));
        assertEquals("Первая Вторая", KnowledgeBookSearchSnippet.preview("Первая\nВторая", null, 40));
        assertTrue(KnowledgeBookSearchSnippet.preview("a".repeat(300), "отсутствует", 40)
                .endsWith("…"));
    }

    @Test public void questionPreviewAnchorsLateWholeWordNotEarlierSubstring() {
        final String original = "суперэнергия ".repeat(35)
                + "Настоящая ЭНЕРГИЯ передаётся дальше. " + "Завершение ".repeat(30);
        final String snippet = KnowledgeBookSearchSnippet.previewForWords(original,
                Arrays.asList("энергия", "энтропия"), 100);
        assertTrue(snippet.contains("ЭНЕРГИЯ"));
        assertFalse(snippet.startsWith("суперэнергия"));
        assertTrue(snippet.startsWith("…"));
        assertTrue(snippet.length() <= 102);
    }

    @Test public void questionPreviewAcceptsCyrillicAndSupplementaryBoundaries() {
        final String original = "😀".repeat(80) + " СЛОВО " + "😀".repeat(80);
        final String snippet = KnowledgeBookSearchSnippet.previewForWords(original,
                Arrays.asList("слово", "другое"), 41);
        assertTrue(snippet.contains("СЛОВО"));
        for (int i = 0; i < snippet.length(); i++) {
            if (Character.isHighSurrogate(snippet.charAt(i))) {
                assertTrue(i + 1 < snippet.length()
                        && Character.isLowSurrogate(snippet.charAt(i + 1)));
            }
            if (Character.isLowSurrogate(snippet.charAt(i))) {
                assertTrue(i > 0 && Character.isHighSurrogate(snippet.charAt(i - 1)));
            }
        }
    }

    @Test public void questionPreviewRejectsInvalidBudgetsAndUnboundedTexts() {
        for (final int budget : new int[]{19, 501}) {
            try {
                KnowledgeBookSearchSnippet.previewForWords("Энергия",
                        Collections.singletonList("энергия"), budget);
                fail("Unbounded preview accepted");
            } catch (IllegalArgumentException expected) { /* Bounded. */ }
        }
        try {
            KnowledgeBookSearchSnippet.previewForWords("Энергия".repeat(3_000),
                    Collections.singletonList("энергия"), 100);
            fail("Oversized preview source accepted");
        } catch (IllegalArgumentException expected) { /* Bounded. */ }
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
