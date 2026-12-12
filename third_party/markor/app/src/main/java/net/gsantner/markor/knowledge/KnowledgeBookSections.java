/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Navigation derived only from an already-extracted book, never a claimed publisher TOC.
 * Repeated section names are kept separate when they occur in different places.
 */
public final class KnowledgeBookSections {
    public static final int PAGE_SIZE = 40;

    public static final class Section {
        public final String title;
        public final int firstPassageIndex;
        public final int passageCount;

        private Section(final String name, final int start, final int count) {
            title = name;
            firstPassageIndex = start;
            passageCount = count;
        }
    }

    private KnowledgeBookSections() { }

    public static List<Section> from(final KnowledgeBookText.Result text) {
        if (text == null || text.passages.isEmpty()) return Collections.emptyList();
        final List<Section> found = new ArrayList<>();
        String title = text.passages.get(0).section;
        int start = 0;
        for (int i = 1; i < text.passages.size(); i++) {
            final String next = text.passages.get(i).section;
            if (title.equals(next)) continue;
            found.add(new Section(title, start, i - start));
            title = next;
            start = i;
        }
        found.add(new Section(title, start, text.passages.size() - start));
        return Collections.unmodifiableList(found);
    }

    public static int pageCount(final List<Section> sections) {
        if (sections == null || sections.isEmpty()) return 0;
        return (sections.size() - 1) / PAGE_SIZE + 1;
    }

    public static List<Section> page(final List<Section> sections, final int pageIndex) {
        final int pages = pageCount(sections);
        if (pageIndex < 0 || pageIndex >= pages) return Collections.emptyList();
        final int first = pageIndex * PAGE_SIZE;
        return sections.subList(first, Math.min(first + PAGE_SIZE, sections.size()));
    }
}
