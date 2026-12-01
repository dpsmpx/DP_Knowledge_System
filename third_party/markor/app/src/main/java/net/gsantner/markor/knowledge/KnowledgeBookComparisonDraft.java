/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Manual cross-book worksheet: literal search evidence only, no synthesized conclusions. */
public final class KnowledgeBookComparisonDraft {
    public static final int MIN_BOOKS = 2;
    public static final int MAX_BOOKS = 6;
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookComparisonDraft() { }

    public static String markdown(final String query,
                                  final List<KnowledgeBookLibrarySearch.BookCount> books)
            throws IOException {
        validate(query, books);
        final StringBuilder note = new StringBuilder();
        note.append("# Черновик сравнения книг\n\n")
                .append("**Буквальная поисковая фраза:** ")
                .append(KnowledgeBookCitation.escape(query.trim())).append("\n")
                .append("**Выбрано источников:** ").append(books.size()).append("\n\n")
                .append("> Это шаблон для ручного анализа, а не смысловое сравнение ИИ. ")
                .append("Числа означают совпадения буквальной фразы в извлечённых фрагментах. ")
                .append("Ссылки открывают оригиналы только после повторной проверки. ")
                .append("Выводы не подтверждены и не передаются в журнал решений DPKS.\n\n");
        for (int i = 0; i < books.size(); i++) {
            final KnowledgeBookLibrarySearch.BookCount count = books.get(i);
            final KnowledgeBookLibrarySearch.Hit hit = count.firstHit;
            final KnowledgeBookText.Passage first = hit.passage;
            note.append("## Источник ").append(i + 1).append(": ")
                    .append(KnowledgeBookCitation.escape(count.book.title)).append("\n\n")
                    .append("**SHA-256 оригинала:** `").append(hit.sha256).append("`\n")
                    .append("**Совпавших фрагментов:** ").append(count.matches).append("\n")
                    .append("**Первое совпадение:** ")
                    .append(KnowledgeBookCitation.escape(first.section)).append(", ")
                    .append(KnowledgeBookCitation.escape(first.unit)).append(" ")
                    .append(first.number).append("\n")
                    .append("[Проверить первое совпадение в DPKS](")
                    .append(KnowledgeBookNoteLink.create(hit.sha256, first,
                            hit.passageIndex)).append(")\n\n")
                    .append("**Моё прочтение позиции автора:** _заполнить вручную_\n\n")
                    .append("**Контекст, ограничения и возражения:** _заполнить вручную_\n\n");
        }
        note.append("## Ручное сопоставление\n\n")
                .append("**Сходства:** _заполнить вручную после чтения_\n\n")
                .append("**Различия и противоречия:** _заполнить вручную после чтения_\n\n")
                .append("**Что нужно проверить по первоисточникам:** _заполнить вручную_\n");
        final String result = note.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Comparison draft exceeds private-note limit");
        }
        return result;
    }

    public static String suggestedName(final String query,
                                       final List<KnowledgeBookLibrarySearch.BookCount> books)
            throws IOException {
        validate(query, books);
        final StringBuilder identity = new StringBuilder(query.trim());
        for (final KnowledgeBookLibrarySearch.BookCount book : books) {
            identity.append(':').append(book.firstHit.sha256);
        }
        try {
            final byte[] sum = MessageDigest.getInstance("SHA-256")
                    .digest(identity.toString().getBytes(StandardCharsets.UTF_8));
            final StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(Character.forDigit((sum[i] >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(sum[i] & 0xf, 16));
            }
            return "book-compare-" + hex + ".md";
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException("SHA-256 unavailable", missing);
        }
    }

    private static void validate(final String query,
                                 final List<KnowledgeBookLibrarySearch.BookCount> books)
            throws IOException {
        if (query == null || books == null || books.size() < MIN_BOOKS
                || books.size() > MAX_BOOKS || query.trim().length() < 2
                || query.length() > 200) {
            throw new IOException("Select two to six matching books and a valid search phrase");
        }
        for (int i = 0; i < query.length(); i++) {
            if (Character.isISOControl(query.charAt(i))
                    || Character.getType(query.charAt(i)) == Character.FORMAT
                    || Character.getType(query.charAt(i)) == Character.LINE_SEPARATOR
                    || Character.getType(query.charAt(i)) == Character.PARAGRAPH_SEPARATOR) {
                throw new IOException("Unsafe comparison phrase");
            }
        }
        final Set<String> unique = new HashSet<>();
        for (final KnowledgeBookLibrarySearch.BookCount count : books) {
            if (count == null || count.book == null || count.firstHit == null
                    || count.matches <= 0 || count.firstHit.book != count.book
                    || count.book.title == null || count.book.title.trim().isEmpty()
                    || count.book.title.length() > 250
                    || count.firstHit.passage == null
                    || count.firstHit.passage.section == null
                    || count.firstHit.passage.section.length() > 500
                    || count.firstHit.passageIndex < 0
                    || count.firstHit.passageIndex > 9_999
                    || count.firstHit.sha256 == null
                    || !count.firstHit.sha256.matches("[0-9a-f]{64}")
                    || !unique.add(count.firstHit.sha256)) {
                throw new IOException("Invalid or repeated comparison source");
            }
            // The same link-validation limits must apply to both private and SAF exports.
            KnowledgeBookNoteLink.create(count.firstHit.sha256, count.firstHit.passage,
                    count.firstHit.passageIndex);
        }
    }
}
