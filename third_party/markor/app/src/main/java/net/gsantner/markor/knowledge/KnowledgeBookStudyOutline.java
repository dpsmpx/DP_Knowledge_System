/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * An offline, blank study worksheet backed by exact source locators, never an AI summary.
 * Each page has at most 40 consecutive parser-derived sections; long books remain navigable.
 */
public final class KnowledgeBookStudyOutline {
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookStudyOutline() { }

    public static String markdown(final String bookTitle, final String sha256,
                                  final KnowledgeBookText.Result extracted,
                                  final int pageIndex) throws IOException {
        if (bookTitle == null || bookTitle.trim().isEmpty() || bookTitle.length() > 250
                || sha256 == null || !sha256.matches("[0-9a-f]{64}")
                || extracted == null) {
            throw new IOException("Invalid book outline identity");
        }
        final List<KnowledgeBookSections.Section> sections = KnowledgeBookSections.from(extracted);
        final List<KnowledgeBookSections.Section> page =
                KnowledgeBookSections.page(sections, pageIndex);
        if (page.isEmpty()) throw new IOException("No sections on requested outline page");

        final StringBuilder note = new StringBuilder();
        note.append("# Черновик структурного конспекта книги\n\n")
                .append("**Книга:** ").append(KnowledgeBookCitation.escape(bookTitle))
                .append("\n**SHA-256 оригинала:** `").append(sha256).append("`\n")
                .append("**Часть конспекта:** ").append(pageIndex + 1).append(" из ")
                .append(KnowledgeBookSections.pageCount(sections)).append("\n\n")
                .append("> Пустой шаблон для ручного изучения. Заголовки разделов извлечены ")
                .append("парсером и не являются подтверждённым оглавлением издателя. ")
                .append("Ссылки только открывают исходный текст для повторной проверки. ")
                .append("Позиция фрагмента проверяется вместе с его точным отпечатком. ")
                .append("Никакие выводы не подтверждены и не записаны в журнал решений DPKS.\n\n");

        for (int i = 0; i < page.size(); i++) {
            final KnowledgeBookSections.Section section = page.get(i);
            final KnowledgeBookText.Passage first =
                    extracted.passages.get(section.firstPassageIndex);
            if (section.title == null || section.title.length() > 500) {
                throw new IOException("Invalid extracted section title");
            }
            final String link = KnowledgeBookNoteLink.create(
                    sha256, first, section.firstPassageIndex);
            final int number = pageIndex * KnowledgeBookSections.PAGE_SIZE + i + 1;
            note.append("## ").append(number).append(". ")
                    .append(KnowledgeBookCitation.escape(section.title)).append("\n\n")
                    .append("**Фрагментов в разделе:** ").append(section.passageCount)
                    .append("\n[Открыть первый фрагмент раздела в DPKS](")
                    .append(link).append(")\n\n")
                    .append("**Мои основные мысли:** _заполнить вручную_\n\n")
                    .append("**Вопросы и возражения:** _заполнить вручную_\n\n")
                    .append("**Что проверить по оригиналу:** _заполнить вручную_\n\n");
        }
        final String result = note.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Book outline exceeds private-note limit");
        }
        return result;
    }

    public static String suggestedName(final String sha256, final int pageIndex)
            throws IOException {
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}") || pageIndex < 0) {
            throw new IOException("Invalid outline filename identity");
        }
        return "book-outline-" + sha256.substring(0, 12)
                + "-part-" + (pageIndex + 1) + ".md";
    }
}
