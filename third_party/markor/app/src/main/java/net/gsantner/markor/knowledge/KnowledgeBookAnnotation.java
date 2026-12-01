/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** An explicitly user-written, source-linked comment; no generated or inferred claims. */
public final class KnowledgeBookAnnotation {
    public static final int MAX_CHARS = 4_000;
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookAnnotation() { }

    public static String markdown(final String bookTitle, final String originalSha256,
                                  final KnowledgeBookText.Passage source,
                                  final String userText) throws IOException {
        return markdown(bookTitle, originalSha256, source, -1, userText);
    }

    public static String markdown(final String bookTitle, final String originalSha256,
                                  final KnowledgeBookText.Passage source,
                                  final int passageIndex, final String userText) throws IOException {
        final String clean = validatedText(userText);
        final String citation = KnowledgeBookCitation.markdown(
                bookTitle, originalSha256, source, passageIndex);
        final StringBuilder result = new StringBuilder(citation.length() + clean.length() * 2 + 50);
        result.append(citation).append("\n## Моя аннотация\n\n");
        final String normalized = clean.replace("\r\n", "\n").replace('\r', '\n');
        for (final String line : normalized.split("\n", -1)) {
            result.append(KnowledgeBookCitation.escape(line)).append('\n');
        }
        final String markdown = result.toString();
        if (markdown.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Book annotation exceeds safe Markdown size");
        }
        return markdown;
    }

    public static String suggestedName(final String originalSha256,
                                       final KnowledgeBookText.Passage source) throws IOException {
        return KnowledgeBookCitation.suggestedName(originalSha256, source)
                .replaceFirst("^book-quote-", "book-note-");
    }

    public static String suggestedName(final String originalSha256,
                                       final KnowledgeBookText.Passage source,
                                       final int passageIndex) throws IOException {
        return KnowledgeBookCitation.suggestedName(originalSha256, source, passageIndex)
                .replaceFirst("^book-quote-", "book-note-");
    }

    public static String validatedText(final String value) throws IOException {
        if (value == null || value.length() > MAX_CHARS || value.trim().isEmpty()) {
            throw new IOException("Annotation must contain 1–4000 characters");
        }
        return value.trim();
    }
}
