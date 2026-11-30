/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Manual question research across several books: verified source links, no AI answer. */
public final class KnowledgeBookLibraryQuestionWorksheet {
    public static final int MIN_BOOKS = 2;
    public static final int MAX_BOOKS = 5;
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookLibraryQuestionWorksheet() { }

    /** Re-scan all originals on export; never trust the UI's previous ranked snapshot. */
    public static String markdown(final KnowledgeBookStore store,
                                  final List<KnowledgeBookStore.Book> allBooks,
                                  final String question, final List<String> chosenNames)
            throws IOException {
        validateSelection(question, chosenNames);
        final KnowledgeBookLibraryQuestionEvidence.Summary verified =
                KnowledgeBookLibraryQuestionEvidence.find(store, allBooks, question);
        final Set<String> wanted = new HashSet<>(chosenNames);
        final List<KnowledgeBookLibraryQuestionEvidence.Hit> selected = new ArrayList<>();
        for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : verified.hits) {
            if (wanted.contains(hit.book.file.getName())) selected.add(hit);
        }
        if (selected.size() != chosenNames.size()) {
            throw new IOException("Selected book no longer has verifiable literal evidence");
        }

        final StringBuilder note = new StringBuilder();
        note.append("# Рабочий лист: вопрос по нескольким книгам\n\n")
                .append("> Только буквальные основания из проверенных оригиналов. ")
                .append("Это не ответ ИИ, не проверка истинности аргументов и не ")
                .append("подтверждённое решение DPKS. Все выводы заполняются вручную.\n\n")
                .append("**Исходный вопрос:** ")
                .append(KnowledgeBookCitation.escape(question.trim())).append("\n")
                .append("**Выбрано книг:** ").append(selected.size())
                .append("\n**Проверено книг в библиотеке:** ").append(verified.scannedBooks)
                .append("\n**Всего буквальных совпадений:** ")
                .append(verified.totalMatchingPassages).append("\n")
                .append("**Представлено в листе:** по одному наиболее подходящему ")
                .append("фрагменту из каждой выбранной книги, не вся выдача.\n\n")
                .append("## Мой предварительный ответ\n\n")
                .append("_Заполнить вручную после чтения источников._\n\n");

        appendLiteralCoverage(note, selected, KnowledgeBookQuestionEvidence.questionTerms(question));

        for (int i = 0; i < selected.size(); i++) {
            final KnowledgeBookLibraryQuestionEvidence.Hit hit = selected.get(i);
            final KnowledgeBookText.Passage passage = hit.passage;
            if (hit.book.title == null || hit.book.title.trim().isEmpty()
                    || hit.book.title.length() > 250 || passage == null
                    || passage.text == null || passage.text.length() > 20_000
                    || passage.section == null || passage.section.length() > 500
                    || passage.unit == null || passage.number <= 0
                    || !hit.sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("Invalid cited book evidence");
            }
            final String link = KnowledgeBookNoteLink.create(hit.sha256, passage);
            final String preview = KnowledgeBookSearchSnippet.previewForWords(
                    passage.text, Arrays.asList(hit.matchedWords.split(", ")), 260);
            note.append("## Источник ").append(i + 1).append(": ")
                    .append(KnowledgeBookCitation.escape(hit.book.title)).append("\n\n")
                    .append("**SHA-256 оригинала:** `").append(hit.sha256).append("`\n")
                    .append("**Совпавших фрагментов в книге:** ")
                    .append(hit.matchingPassagesInBook).append("\n")
                    .append("**Точное совпадение:** ").append(hit.matchedTerms)
                    .append(" из ").append(hit.questionTerms).append(" слов\n")
                    .append("**Найдены:** ")
                    .append(KnowledgeBookCitation.escape(hit.matchedWords)).append("\n")
                    .append("**Не найдены в этом фрагменте:** ")
                    .append(hit.missingWords.isEmpty() ? "—"
                            : KnowledgeBookCitation.escape(hit.missingWords)).append("\n")
                    .append("**Раздел:** ")
                    .append(KnowledgeBookCitation.escape(passage.section)).append(" · ")
                    .append(KnowledgeBookCitation.escape(passage.unit)).append(' ')
                    .append(passage.number).append("\n\n")
                    .append("**Дословное превью (не полная цитата):**\n\n> ")
                    .append(KnowledgeBookCitation.escape(preview)).append("\n\n")
                    .append("[Открыть полный фрагмент и проверить книгу в DPKS](")
                    .append(link).append(")\n\n")
                    .append("**Моё понимание позиции автора:** _заполнить вручную_\n\n")
                    .append("**Ограничения и контраргументы:** _заполнить вручную_\n\n");
        }
        note.append("## Мой анализ нескольких источников\n\n")
                .append("**Общие тезисы:** _заполнить вручную_\n\n")
                .append("**Расхождения и противоречия:** _заполнить вручную_\n\n")
                .append("**Какие первоисточники нужно перепроверить:** _заполнить вручную_\n\n")
                .append("> Отсутствие буквального слова в одном фрагменте не означает ")
                .append("отсутствие идеи в книге. Ссылки могут стать недействительными ")
                .append("после изменения оригинала.\n");
        final String result = note.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Cross-book question worksheet exceeds note size limit");
        }
        return result;
    }

    /** This reports only one verified excerpt per selected book, never claims book-wide absence. */
    private static void appendLiteralCoverage(final StringBuilder note,
            final List<KnowledgeBookLibraryQuestionEvidence.Hit> selected,
            final List<String> terms) {
        final List<Set<String>> matches = new ArrayList<>();
        for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : selected) {
            matches.add(new HashSet<>(Arrays.asList(hit.matchedWords.split(", "))));
        }
        note.append("## Матрица буквальных совпадений в выбранных фрагментах\n\n")
                .append("Каждая колонка «Источник N» соответствует разделу ниже. «Да» означает ")
                .append("только точное слово в одном приведённом фрагменте; «—» — его ")
                .append("отсутствие **в этом фрагменте**, не в книге целиком. ")
                .append("Другие формы слов и синонимы не проверяются.\n\n")
                .append("| Слово вопроса |");
        for (int i = 0; i < selected.size(); i++) note.append(" Источник ").append(i + 1).append(" |");
        note.append(" Фрагментов с совпадением |\n| --- |");
        for (int i = 0; i <= selected.size(); i++) note.append(" --- |");
        note.append('\n');
        int coveredTerms = 0;
        final List<String> uncovered = new ArrayList<>();
        for (final String term : terms) {
            note.append("| ").append(term).append(" |");
            int sources = 0;
            for (final Set<String> words : matches) {
                final boolean present = words.contains(term);
                if (present) sources++;
                note.append(present ? " Да |" : " — |");
            }
            note.append(' ').append(sources).append('/').append(selected.size()).append(" |\n");
            if (sources > 0) coveredTerms++;
            else uncovered.add(term);
        }
        note.append("\n**Есть хотя бы в одной выбранной выдержке:** ")
                .append(coveredTerms).append('/').append(terms.size()).append(" слов.\n")
                .append("**Не найдены ни в одной выбранной выдержке:** ");
        if (uncovered.isEmpty()) note.append('—');
        for (int i = 0; i < uncovered.size(); i++) {
            if (i > 0) note.append(", ");
            note.append(uncovered.get(i));
        }
        note.append(". Это подсказка для дальнейшего чтения, не вывод о книгах.\n\n");
    }

    public static String suggestedName(final String question, final List<String> chosenNames)
            throws IOException {
        validateSelection(question, chosenNames);
        final List<String> stable = new ArrayList<>(chosenNames);
        Collections.sort(stable);
        final StringBuilder identity = new StringBuilder(question.trim());
        for (final String name : stable) identity.append('\n').append(name);
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.toString().getBytes(StandardCharsets.UTF_8));
            final StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(Character.forDigit((digest[i] >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(digest[i] & 0xf, 16));
            }
            return "book-question-library-" + hex + ".md";
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("SHA-256 is unavailable", unavailable);
        }
    }

    private static void validateSelection(final String question, final List<String> names)
            throws IOException {
        KnowledgeBookQuestionEvidence.validateQuestion(question);
        if (names == null || names.size() < MIN_BOOKS || names.size() > MAX_BOOKS) {
            throw new IOException("Select between two and five source books");
        }
        final Set<String> unique = new HashSet<>();
        for (final String name : names) {
            if (name == null || !name.matches("[0-9a-f]{64}\\.[a-z0-9]{2,8}")
                    || !unique.add(name)) {
                throw new IOException("Invalid or duplicate chosen book identity");
            }
        }
    }
}
