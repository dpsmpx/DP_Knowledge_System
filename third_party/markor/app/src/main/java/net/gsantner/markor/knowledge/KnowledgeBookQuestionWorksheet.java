/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A manually completed worksheet with literal book anchors, never a generated answer. */
public final class KnowledgeBookQuestionWorksheet {
    public static final int MAX_SOURCES = 5;
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookQuestionWorksheet() { }

    public static String markdown(final String bookTitle, final String sha256,
                                  final KnowledgeBookText.Result source, final String question,
                                  final int pageIndex) throws IOException {
        return markdown(bookTitle, sha256, source, question, pageIndex, null);
    }

    /** Chosen indices are zero-based positions on the specified ranked page, not passage IDs. */
    public static String markdown(final String bookTitle, final String sha256,
                                  final KnowledgeBookText.Result source, final String question,
                                  final int pageIndex, final List<Integer> selectedPositions)
            throws IOException {
        validateIdentity(bookTitle, sha256);
        final KnowledgeBookQuestionEvidence.Summary evidence =
                KnowledgeBookQuestionEvidence.find(source, question);
        final List<KnowledgeBookQuestionEvidence.Hit> page = evidence.page(pageIndex);
        if (page.isEmpty()) throw new IOException("No literal evidence on requested page");

        final List<Integer> positions = checkedPositions(selectedPositions, page.size());
        final int count = positions.size();
        final StringBuilder note = new StringBuilder();
        note.append("# Рабочий лист: вопрос по книге\n\n")
                .append("> Это подбор буквальных совпадений, **не ответ ИИ** и не проверка ")
                .append("истинности утверждений. Фрагменты нужно открыть и сопоставить ")
                .append("с вопросом самостоятельно. Текст не добавляется в журнал ")
                .append("подтверждённых решений DPKS.\n\n")
                .append("**Книга:** ").append(KnowledgeBookCitation.escape(bookTitle))
                .append("\n**SHA-256 оригинала:** `").append(sha256).append("`\n")
                .append("**Страница результатов:** ").append(pageIndex + 1)
                .append("\n**Совпадающих фрагментов всего:** ").append(evidence.hits.size())
                .append(" из ").append(evidence.scannedPassages)
                .append("\n**Ссылок в этом листе:** ").append(count)
                .append(selectedPositions == null ? " (первые по рейтингу на выбранной странице)"
                        : " (выбраны вручную на этой странице)")
                .append("\n\n")
                .append("## Исходный вопрос\n\n")
                .append(KnowledgeBookCitation.escape(question.trim()))
                .append("\n\n## Мой предварительный ответ\n\n")
                .append("_Заполнить вручную после чтения источников._\n\n")
                .append("## Что ещё нужно проверить\n\n")
                .append("_Заполнить вручную. Буквальное совпадение не означает подтверждение._\n\n")
                .append("## Фрагменты для проверки\n\n");

        for (int i = 0; i < count; i++) {
            final int pagePosition = positions.get(i);
            final KnowledgeBookQuestionEvidence.Hit hit = page.get(pagePosition);
            if (hit.passageIndex < 0 || hit.passageIndex >= source.passages.size()
                    || source.passages.get(hit.passageIndex) != hit.passage) {
                throw new IOException("Evidence is detached from the original extraction");
            }
            final KnowledgeBookText.Passage part = hit.passage;
            if (part.section == null || part.section.length() > 500
                    || part.text == null || part.text.length() > 20_000
                    || part.unit == null || part.number <= 0) {
                throw new IOException("Invalid literal evidence passage");
            }
            final String link = KnowledgeBookNoteLink.create(sha256, part, hit.passageIndex);
            final String preview = KnowledgeBookSearchSnippet.previewForWords(
                    part.text, evidence.terms, 260);
            note.append("### ").append(i + 1).append(". ")
                    .append(KnowledgeBookCitation.escape(part.section)).append(" · ")
                    .append(KnowledgeBookCitation.escape(part.unit)).append(' ')
                    .append(part.number).append("\n\n")
                    .append("**Позиция в исходной выдаче:** ")
                    .append((long) pageIndex * KnowledgeBookQuestionEvidence.PAGE_SIZE
                            + pagePosition + 1).append("\n")
                    .append("**Совпало значимых слов:** ").append(hit.matchedTerms)
                    .append(" из ").append(evidence.questionTerms).append("\n")
                    .append("**Буквально найдены:** ")
                    .append(KnowledgeBookCitation.escape(evidence.matchedWords(hit)))
                    .append("\n")
                    .append("**Не найдены в этом фрагменте:** ")
                    .append(hit.matchedTerms == evidence.questionTerms ? "—"
                            : KnowledgeBookCitation.escape(evidence.missingWords(hit)))
                    .append("\n\n")
                    .append("**Начало фрагмента (не полная цитата):**\n\n> ")
                    .append(KnowledgeBookCitation.escape(preview)).append("\n\n")
                    .append("[Открыть полный фрагмент и проверить оригинал в DPKS](")
                    .append(link).append(")\n\n")
                    .append("**Что именно он подтверждает или опровергает:** ")
                    .append("_заполнить вручную_\n\n");
        }
        note.append("> При одинаковом тексте в разных местах ссылка может вести ")
                .append("к первому совпадающему фрагменту. Проверяйте раздел и контекст.\n");
        final String result = note.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Question worksheet exceeds private-note size limit");
        }
        return result;
    }

    private static List<Integer> checkedPositions(final List<Integer> selected,
                                                   final int pageSize) throws IOException {
        final List<Integer> positions = new ArrayList<>();
        if (selected == null) {
            for (int i = 0; i < Math.min(MAX_SOURCES, pageSize); i++) positions.add(i);
        } else {
            if (selected.isEmpty() || selected.size() > MAX_SOURCES) {
                throw new IOException("Select between one and five literal sources");
            }
            final Set<Integer> seen = new HashSet<>();
            for (final Integer index : selected) {
                if (index == null || index < 0 || index >= pageSize || !seen.add(index)) {
                    throw new IOException("Invalid or duplicate evidence position");
                }
                positions.add(index);
            }
        }
        return positions;
    }

    public static String suggestedName(final String sha256, final String question,
                                       final int pageIndex) throws IOException {
        return suggestedName(sha256, question, pageIndex, null);
    }

    public static String suggestedName(final String sha256, final String question,
                                       final int pageIndex, final List<Integer> selectedPositions)
            throws IOException {
        validateIdentity("question", sha256);
        if (pageIndex < 0 || pageIndex == Integer.MAX_VALUE) {
            throw new IOException("Invalid worksheet page");
        }
        // Reuse the exact question input policy, including control/format checks.
        KnowledgeBookQuestionEvidence.validateQuestion(question);
        final StringBuilder filename = new StringBuilder("book-question-")
                .append(sha256, 0, 12).append("-q")
                .append(shortHash(question.trim())).append("-part-").append(pageIndex + 1);
        if (selectedPositions != null) {
            // The selected subset must change the filename to prevent accidental overwrite.
            final List<Integer> checked = checkedPositions(selectedPositions,
                    KnowledgeBookQuestionEvidence.PAGE_SIZE);
            filename.append("-s").append(shortHash(checked.toString()));
        }
        return filename.append(".md").toString();
    }

    private static String shortHash(final String value) throws IOException {
        final byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("SHA-256 is unavailable", unavailable);
        }
        final StringBuilder hex = new StringBuilder(12);
        for (int i = 0; i < 6; i++) {
            hex.append(String.format(java.util.Locale.ROOT, "%02x", digest[i] & 0xff));
        }
        return hex.toString();
    }

    private static void validateIdentity(final String bookTitle, final String sha256)
            throws IOException {
        if (bookTitle == null || bookTitle.trim().isEmpty() || bookTitle.length() > 250
                || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid worksheet book identity");
        }
    }
}
