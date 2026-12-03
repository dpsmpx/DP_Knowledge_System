/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Pure-Java, bounded page-to-citation conversion. Locations reflect PDF page numbers. */
public final class KnowledgeBookPdfPages {
    public static final int MAX_PAGES = 300;
    public static final int MAX_PAGE_CHARS = 120_000;
    private static final int MAX_TOTAL_CHARS = 2_000_000;
    private static final int MAX_PASSAGES = 10_000;
    private static final int MAX_FRAGMENT_CHARS = 4_000;

    private final List<KnowledgeBookText.Passage> passages = new ArrayList<>();
    private int totalChars;

    public void addPage(final int page, final String text) throws IOException {
        if (page < 1 || page > MAX_PAGES || text == null
                || text.length() > MAX_PAGE_CHARS || text.length() > MAX_TOTAL_CHARS - totalChars) {
            throw new IOException("PDF page or text exceeds analysis limit");
        }
        totalChars += text.length();
        int fragment = 0;
        for (final String line : text.replace('\r', '\n').split("\n", -1)) {
            final String cleaned = line.trim().replaceAll("\\s+", " ");
            for (int start = 0; start < cleaned.length();) {
                int end = Math.min(cleaned.length(), start + MAX_FRAGMENT_CHARS);
                // Do not break a UTF-16 surrogate pair between citation fragments.
                if (end < cleaned.length() && Character.isHighSurrogate(cleaned.charAt(end - 1))
                        && Character.isLowSurrogate(cleaned.charAt(end))) end--;
                if (passages.size() >= MAX_PASSAGES) {
                    throw new IOException("PDF contains too many text fragments");
                }
                passages.add(new KnowledgeBookText.Passage("Страница " + page,
                        ++fragment, cleaned.substring(start, end), "фрагмент"));
                start = end;
            }
        }
    }

    public KnowledgeBookText.Result result() throws IOException {
        if (passages.isEmpty()) {
            throw new IOException("PDF has no text layer; OCR is not installed or enabled");
        }
        return new KnowledgeBookText.Result(passages);
    }
}
