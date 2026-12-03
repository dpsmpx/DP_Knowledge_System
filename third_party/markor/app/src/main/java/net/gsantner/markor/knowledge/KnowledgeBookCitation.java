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
        return markdown(bookTitle, sha256, quote, -1);
    }

    /** New citations use an exact extracted position; -1 retains the legacy v1 format. */
    public static String markdown(final String bookTitle, final String sha256,
                                  final KnowledgeBookText.Passage quote,
                                  final int passageIndex) throws IOException {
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
                .append(passageIndex == -1
                        ? KnowledgeBookNoteLink.create(sha256, quote)
                        : KnowledgeBookNoteLink.create(sha256, quote, passageIndex))
                .append(")\n");
        if (result.toString().getBytes(StandardCharsets.UTF_8).length > 96_000) {
            throw new IOException("Citation Markdown is too large");
        }
        return result.toString();
    }

    /** Resolve an exact position in a freshly verified extraction, never choose a duplicate. */
    static int verifiedIndex(final String sha256, final KnowledgeBookText.Result extracted,
                             final KnowledgeBookText.Passage requested,
                             final int knownIndex) throws IOException {
        if (extracted == null || requested == null || knownIndex < -1) {
            throw new IOException("Missing verified citation position");
        }
        final String uri = knownIndex < 0
                ? KnowledgeBookNoteLink.create(sha256, requested)
                : KnowledgeBookNoteLink.create(sha256, requested, knownIndex);
        final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(uri);
        final KnowledgeBookText.Passage found = KnowledgeBookNoteLink.findVerifiedPassage(
                extracted, reference);
        final int index = knownIndex < 0 ? extracted.passages.indexOf(found) : knownIndex;
        if (index < 0) throw new IOException("Citation missing in verified extraction");
        return index;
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

    /** Position suffix avoids collisions between otherwise identical extracted fragments. */
    public static String suggestedName(final String sha256,
                                       final KnowledgeBookText.Passage quote,
                                       final int passageIndex) throws IOException {
        final String legacy = suggestedName(sha256, quote);
        if (passageIndex < 0 || passageIndex > 9_999) {
            throw new IOException("Invalid indexed citation filename");
        }
        return legacy.substring(0, legacy.length() - 3) + "-i" + passageIndex + ".md";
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
