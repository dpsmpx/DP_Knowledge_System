/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A bounded, source-only UI preview near a literal hit; not an AI summary. */
public final class KnowledgeBookSearchSnippet {
    private KnowledgeBookSearchSnippet() { }

    public static String preview(final String text, final String phrase, final int maxChars) {
        validate(text, maxChars);
        final String query = phrase == null ? "" : phrase.trim();
        final int hit = query.isEmpty() ? -1 : text.toLowerCase(Locale.ROOT)
                .indexOf(query.toLowerCase(Locale.ROOT));
        return around(text, hit, query.length(), maxChars);
    }

    /**
     * Preview a literal question hit near its first *whole-word* match, never a substring
     * of a longer word. Terms come from the bounded lexical finder, not an LLM.
     */
    public static String previewForWords(final String text, final List<String> queryTerms,
                                         final int maxChars) {
        validate(text, maxChars);
        if (queryTerms == null || queryTerms.isEmpty()
                || queryTerms.size() > KnowledgeBookQuestionEvidence.MAX_TERMS
                || text.length() > 20_000) {
            throw new IllegalArgumentException("Invalid question preview source");
        }
        final Set<String> wanted = new HashSet<>(queryTerms);
        int start = -1;
        for (int offset = 0; offset <= text.length();) {
            final int cp = offset == text.length() ? -1 : text.codePointAt(offset);
            if (cp >= 0 && Character.isLetterOrDigit(cp)) {
                if (start < 0) start = offset;
            } else if (start >= 0) {
                final int length = offset - start;
                if (length <= 48 && wanted.contains(text.substring(start, offset)
                        .toLowerCase(Locale.ROOT))) {
                    return around(text, start, length, maxChars);
                }
                start = -1;
            }
            if (cp < 0) break;
            offset += Character.charCount(cp);
        }
        // Defensive fallback if a previously ranked extraction is unexpectedly different.
        return around(text, -1, 0, maxChars);
    }

    private static void validate(final String text, final int maxChars) {
        if (text == null || maxChars < 20 || maxChars > 500) {
            throw new IllegalArgumentException("Invalid book preview budget");
        }
    }

    private static String around(final String text, final int hit,
                                 final int matchLength, final int maxChars) {
        int start = hit < 0 ? 0 : Math.max(0, hit - maxChars / 3);
        start = Math.min(start, Math.max(0, text.length() - maxChars));
        int end = Math.min(text.length(), start + maxChars);
        if (hit >= 0 && hit + matchLength > end) {
            start = Math.max(0, Math.min(hit + matchLength - maxChars,
                    text.length() - maxChars));
            end = Math.min(text.length(), start + maxChars);
        }
        // Never cut the middle of a UTF-16 surrogate pair (emoji, supplementary scripts).
        if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start--;
        if (end < text.length() && end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        final String value = text.substring(start, end).replace('\n', ' ').replace('\r', ' ');
        return (start == 0 ? "" : "…") + value + (end == text.length() ? "" : "…");
    }
}
