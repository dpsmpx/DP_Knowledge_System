/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.Locale;

/** A bounded, source-only UI preview near a literal hit; not an AI summary. */
public final class KnowledgeBookSearchSnippet {
    private KnowledgeBookSearchSnippet() { }

    public static String preview(final String text, final String phrase, final int maxChars) {
        if (text == null || maxChars < 20 || maxChars > 500) {
            throw new IllegalArgumentException("Invalid book preview budget");
        }
        final String query = phrase == null ? "" : phrase.trim();
        final int hit = query.isEmpty() ? -1 : text.toLowerCase(Locale.ROOT)
                .indexOf(query.toLowerCase(Locale.ROOT));
        int start = hit < 0 ? 0 : Math.max(0, hit - maxChars / 3);
        start = Math.min(start, Math.max(0, text.length() - maxChars));
        int end = Math.min(text.length(), start + maxChars);
        if (hit >= 0 && hit + query.length() > end) {
            start = Math.max(0, Math.min(hit + query.length() - maxChars,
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
