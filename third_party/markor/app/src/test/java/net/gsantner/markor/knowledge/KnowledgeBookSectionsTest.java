/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookSectionsTest {
    @Test public void repeatedNamesStaySeparateAndKeepTheirFirstPassage() {
        final List<KnowledgeBookText.Passage> passages = new ArrayList<>();
        passages.add(new KnowledgeBookText.Passage("Введение", 1, "Один"));
        passages.add(new KnowledgeBookText.Passage("Введение", 2, "Два"));
        passages.add(new KnowledgeBookText.Passage("Глава", 1, "Три"));
        passages.add(new KnowledgeBookText.Passage("Введение", 1, "Четыре"));
        final List<KnowledgeBookSections.Section> sections = KnowledgeBookSections.from(
                new KnowledgeBookText.Result(passages));
        assertEquals(3, sections.size());
        assertEquals("Введение", sections.get(0).title);
        assertEquals(0, sections.get(0).firstPassageIndex);
        assertEquals(2, sections.get(0).passageCount);
        assertEquals(2, sections.get(1).firstPassageIndex);
        assertEquals(3, sections.get(2).firstPassageIndex);
        assertEquals("Введение", sections.get(2).title);
    }

    @Test public void sectionPagesAreBoundedAndAllSectionsAreReachable() {
        final List<KnowledgeBookText.Passage> passages = new ArrayList<>();
        for (int i = 0; i < 91; i++) {
            passages.add(new KnowledgeBookText.Passage("Раздел " + i, 1, "Текст"));
        }
        final List<KnowledgeBookSections.Section> sections = KnowledgeBookSections.from(
                new KnowledgeBookText.Result(passages));
        assertEquals(3, KnowledgeBookSections.pageCount(sections));
        assertEquals(40, KnowledgeBookSections.page(sections, 0).size());
        assertEquals(40, KnowledgeBookSections.page(sections, 1).size());
        assertEquals(11, KnowledgeBookSections.page(sections, 2).size());
        assertEquals(80, KnowledgeBookSections.page(sections, 2).get(0).firstPassageIndex);
        assertEquals(90, KnowledgeBookSections.page(sections, 2).get(10).firstPassageIndex);
        assertTrue(KnowledgeBookSections.page(sections, 3).isEmpty());
        assertTrue(KnowledgeBookSections.page(sections, -1).isEmpty());
        assertTrue(KnowledgeBookSections.from(null).isEmpty());
        assertEquals(0, KnowledgeBookSections.pageCount(null));
    }
}
