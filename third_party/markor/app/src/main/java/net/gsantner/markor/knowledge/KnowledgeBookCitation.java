/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Literal book quote → safe, transparent Markdown note. No inferred facts or AI. */
public final class KnowledgeBookCitation {
    private static final int MAX_QUOTE_CHARS = 20_000;

    private KnowledgeBookCitation() { }

    public static String markdown(final String bookTitle, final String sha256,
                                  final KnowledgeBookText.Passage quote) throws IOException {
        validate(sha256, quote);
        if (bookTitle == null || bookTitle.isEmpty() || bookTitle.length() > 250
                || quote.section == null || quote.section.length() > 500
                || quote.text == null || quote.text.length() > MAX_QUOTE_CHARS) {
            throw new IOException("Citation too large or missing source details");
        }
        final StringBuilder result = new StringBuilder();
        result.append("# Цитата из книги\n\n");
        final String normalized = quote.text.replace("\r\n", "\n").replace('\r', '\n');
        for (final String line : normalized.split("\n", -1)) {
            result.append("> ").append(escape(line)).append('\n');
        }
        result.append("\n**Книга:** ").append(escape(bookTitle))
                .append("\n**").append("фрагмент".equals(quote.unit) ? "Страница" : "Раздел")
                .append(":** ").append(escape("фрагмент".equals(quote.unit)
                        ? quote.section.replaceFirst("^Страница\\s+", "") : quote.section))
                .append("\n**").append("фрагмент".equals(quote.unit) ? "Фрагмент"
                        : "ячейка".equals(quote.unit) ? "Ячейка"
                        : "подпись таблицы".equals(quote.unit) ? "Подпись таблицы"
                        : "подпись иллюстрации".equals(quote.unit) ? "Подпись иллюстрации"
                        : "термин".equals(quote.unit) ? "Термин"
                        : "определение".equals(quote.unit) ? "Определение"
                        : "код".equals(quote.unit) ? "Код" : "Абзац")
                .append(":** ").append(quote.number)
                .append("\n**SHA-256 оригинала:** `").append(sha256).append("`\n")
                .append("\n[Открыть источник и проверить цитату в DPKS](")
                .append(KnowledgeBookNoteLink.create(sha256, quote)).append(")\n");
        if (result.toString().getBytes(StandardCharsets.UTF_8).length > 96_000) {
            throw new IOException("Citation Markdown is too large");
        }
        return result.toString();
    }

    public static String suggestedName(final String sha256,
                                       final KnowledgeBookText.Passage quote) throws IOException {
        validate(sha256, quote);
        final String locator = "фрагмент".equals(quote.unit)
                ? "-page" + quote.section.replaceAll("[^0-9]", "") + "-f" + quote.number
                : "ячейка".equals(quote.unit) ? "-cell" + quote.number
                : "подпись таблицы".equals(quote.unit) ? "-caption" + quote.number
                : "подпись иллюстрации".equals(quote.unit) ? "-figcaption" + quote.number
                : "термин".equals(quote.unit) ? "-term" + quote.number
                : "определение".equals(quote.unit) ? "-definition" + quote.number
                : "код".equals(quote.unit) ? "-code" + quote.number
                : "-p" + quote.number;
        return "book-quote-" + sha256.substring(0, 12) + locator + ".md";
    }

    private static void validate(final String sha256, final KnowledgeBookText.Passage quote)
            throws IOException {
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")
                || quote == null || quote.number <= 0) {
            throw new IOException("Invalid book citation identity");
        }
    }

    /** Markdown + HTML-entity escaping preserves visible text and disables inline HTML. */
    /** Shared with user-written book annotations: never interpret untrusted text as markup. */
    static String escape(final String value) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c == '&') out.append("&amp;");
            else if (c == '<') out.append("&lt;");
            else if (c == '>') out.append("&gt;");
            else if (c == '\\' || c == '`' || c == '*' || c == '_' || c == '[' || c == ']'
                    || c == '#' || c == '!' || c == '~' || c == '|') out.append('\\').append(c);
            else if (Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT) out.append(' ');
            else out.append(c);
        }
        return out.toString();
    }
}
