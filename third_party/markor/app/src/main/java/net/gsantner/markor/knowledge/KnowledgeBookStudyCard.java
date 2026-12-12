/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A user-written question/answer linked to a literal book passage, not a model answer. */
public final class KnowledgeBookStudyCard {
    public static final int MAX_QUESTION_CHARS = 1_000;
    public static final int MAX_ANSWER_CHARS = 3_000;
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookStudyCard() { }

    public static String validatedQuestion(final String text) throws IOException {
        return validate(text, MAX_QUESTION_CHARS, "question");
    }

    public static String validatedAnswer(final String text) throws IOException {
        return validate(text, MAX_ANSWER_CHARS, "answer");
    }

    private static String validate(final String text, final int limit, final String kind)
            throws IOException {
        if (text == null || text.length() > limit || text.trim().isEmpty()) {
            throw new IOException("Study card " + kind + " is missing or oversized");
        }
        return text.trim();
    }

    public static String markdown(final String bookTitle, final String sha256,
                                  final KnowledgeBookText.Passage passage,
                                  final String question, final String answer) throws IOException {
        return markdown(bookTitle, sha256, passage, -1, question, answer);
    }

    public static String markdown(final String bookTitle, final String sha256,
                                  final KnowledgeBookText.Passage passage, final int passageIndex,
                                  final String question, final String answer) throws IOException {
        final String cleanQuestion = validatedQuestion(question);
        final String cleanAnswer = validatedAnswer(answer);
        // Canonical, immutable quotation is kept separate from the user's unverified answer.
        final String citation = KnowledgeBookCitation.markdown(
                bookTitle, sha256, passage, passageIndex);
        final StringBuilder note = new StringBuilder();
        note.append("# Учебная карточка по книге\n\n")
                .append("> Вопрос и ответ написаны пользователем, не созданы ИИ ")
                .append("и не подтверждены как вывод автора книги. Для самопроверки ")
                .append("откройте ссылку на исходный фрагмент ниже. ")
                .append("Карточка не является доказательством для журнала решений DPKS.\n\n")
                .append("## Мой вопрос\n\n");
        appendEscapedLines(note, cleanQuestion);
        note.append("\n## Мой ответ\n\n");
        appendEscapedLines(note, cleanAnswer);
        note.append("\n## Первоисточник для самопроверки\n\n").append(citation);
        final String result = note.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Study card exceeds safe Markdown size");
        }
        return result;
    }

    private static void appendEscapedLines(final StringBuilder note, final String content) {
        for (final String line : content.replace("\r\n", "\n").replace('\r', '\n')
                .split("\n", -1)) {
            note.append(KnowledgeBookCitation.escape(line)).append('\n');
        }
    }

    public static String suggestedName(final String sha256,
                                       final KnowledgeBookText.Passage passage) throws IOException {
        return KnowledgeBookCitation.suggestedName(sha256, passage)
                .replaceFirst("^book-quote-", "book-card-");
    }

    public static String suggestedName(final String sha256,
                                       final KnowledgeBookText.Passage passage,
                                       final int passageIndex) throws IOException {
        return KnowledgeBookCitation.suggestedName(sha256, passage, passageIndex)
                .replaceFirst("^book-quote-", "book-card-");
    }
}
