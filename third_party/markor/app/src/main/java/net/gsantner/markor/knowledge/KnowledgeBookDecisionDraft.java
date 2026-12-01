/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** User-authored candidate for later review; never writes to the decision journal. */
public final class KnowledgeBookDecisionDraft {
    public static final int MAX_CLAIM_CHARS = 1_500;
    public static final int MAX_CHECKS_CHARS = 2_000;
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookDecisionDraft() { }

    public static String markdown(final String bookTitle, final String originalSha256,
                                  final KnowledgeBookText.Passage passage,
                                  final String claim, final String checks) throws IOException {
        return markdown(bookTitle, originalSha256, passage, -1, claim, checks);
    }

    public static String markdown(final String bookTitle, final String originalSha256,
                                  final KnowledgeBookText.Passage passage, final int passageIndex,
                                  final String claim, final String checks) throws IOException {
        final String userClaim = validatedClaim(claim);
        final String userChecks = validatedChecks(checks);
        final String quote = KnowledgeBookCitation.markdown(
                bookTitle, originalSha256, passage, passageIndex);
        final StringBuilder result = new StringBuilder(quote.length()
                + userClaim.length() * 2 + userChecks.length() * 2 + 350);
        result.append(quote)
                .append("\n## Утверждение пользователя для проверки\n\n")
                .append("**Статус:** черновик; не принято и не доказано.\n\n");
        appendPlainText(result, userClaim);
        result.append("\n## Что нужно проверить\n\n");
        if (userChecks.isEmpty()) {
            result.append("Не заполнено. Требуется отдельная оценка источника и контраргументов.\n");
        } else {
            appendPlainText(result, userChecks);
        }
        result.append("\n**Важно:** цитата подтверждает только наличие текста в импортированном "
                + "оригинале. Утверждение пользователя не становится фактом или решением "
                + "DPKS автоматически. Этот Markdown находится вне журнала решений.\n");
        final String markdown = result.toString();
        if (markdown.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Book review draft exceeds safe Markdown size");
        }
        return markdown;
    }

    public static String suggestedName(final String originalSha256,
                                       final KnowledgeBookText.Passage passage) throws IOException {
        return KnowledgeBookCitation.suggestedName(originalSha256, passage)
                .replaceFirst("^book-quote-", "book-review-");
    }

    public static String suggestedName(final String originalSha256,
                                       final KnowledgeBookText.Passage passage,
                                       final int passageIndex) throws IOException {
        return KnowledgeBookCitation.suggestedName(originalSha256, passage, passageIndex)
                .replaceFirst("^book-quote-", "book-review-");
    }

    public static String validatedClaim(final String value) throws IOException {
        if (value == null || value.length() > MAX_CLAIM_CHARS || value.trim().isEmpty()) {
            throw new IOException("Review claim must contain 1–1500 characters");
        }
        return value.trim();
    }

    public static String validatedChecks(final String value) throws IOException {
        if (value == null || value.length() > MAX_CHECKS_CHARS) {
            throw new IOException("Review questions exceed 2000 characters");
        }
        return value.trim();
    }

    private static void appendPlainText(final StringBuilder out, final String input) {
        final String normalized = input.replace("\r\n", "\n").replace('\r', '\n');
        for (final String line : normalized.split("\n", -1)) {
            out.append(KnowledgeBookCitation.escape(line)).append('\n');
        }
    }
}
