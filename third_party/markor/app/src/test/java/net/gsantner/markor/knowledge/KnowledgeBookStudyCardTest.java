/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.*;

public class KnowledgeBookStudyCardTest {
    private static final String SHA =
            "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd";
    private static final KnowledgeBookText.Passage PASSAGE =
            new KnowledgeBookText.Passage("Глава 2", 3, "Дословный текст источника");

    @Test public void separatesUserAuthoredAnswerFromVerifiableOriginal() throws Exception {
        final String note = KnowledgeBookStudyCard.markdown("Учебник", SHA, PASSAGE,
                "Почему <так>?", "Мой *вариант* ответа.\nНужно проверить [пример].");
        assertTrue(note.startsWith("# Учебная карточка по книге\n\n"));
        assertTrue(note.contains("## Мой вопрос\n\nПочему &lt;так&gt;?\n"));
        assertTrue(note.contains("## Мой ответ\n\nМой \\*вариант\\* ответа.\n"
                + "Нужно проверить \\[пример\\].\n"));
        assertTrue(note.contains("# Цитата из книги\n\n> Дословный текст источника"));
        assertTrue(note.contains(KnowledgeBookNoteLink.create(SHA, PASSAGE)));
        assertTrue(note.contains("не созданы ИИ"));
        assertEquals("book-card-abcdefabcdef-p3.md",
                KnowledgeBookStudyCard.suggestedName(SHA, PASSAGE));
        assertFalse(note.startsWith("# Цитата из книги"));
    }

    @Test public void requiresBothHumanFieldsAndOriginalProvenance() throws Exception {
        assertInvalid(() -> KnowledgeBookStudyCard.markdown("Книга", SHA, PASSAGE,
                " ", "Мой ответ"));
        assertInvalid(() -> KnowledgeBookStudyCard.markdown("Книга", SHA, PASSAGE,
                "Вопрос", null));
        assertInvalid(() -> KnowledgeBookStudyCard.markdown("Книга", "invalid", PASSAGE,
                "Вопрос", "Ответ"));
        assertInvalid(() -> KnowledgeBookStudyCard.markdown("Книга", SHA, null,
                "Вопрос", "Ответ"));
        assertInvalid(() -> KnowledgeBookStudyCard.validatedQuestion("x".repeat(1001)));
        assertInvalid(() -> KnowledgeBookStudyCard.validatedAnswer("y".repeat(3001)));
        assertEquals("Текст", KnowledgeBookStudyCard.validatedAnswer("  Текст  "));
        assertInvalid(() -> KnowledgeBookStudyCard.suggestedName("invalid", PASSAGE));
    }

    @Test public void rejectsOversizedLiteralQuoteInsteadOfTruncating() throws Exception {
        final KnowledgeBookText.Passage longPassage = new KnowledgeBookText.Passage(
                "Глава 2", 1, "t".repeat(20_001));
        assertInvalid(() -> KnowledgeBookStudyCard.markdown("Книга", SHA, longPassage,
                "Вопрос", "Ответ"));
    }

    private interface Checked { void run() throws IOException; }

    private static void assertInvalid(final Checked action) {
        try {
            action.run();
            fail("Expected IOException");
        } catch (IOException expected) {
            // Incomplete study cards are never exported.
        }
    }
}
