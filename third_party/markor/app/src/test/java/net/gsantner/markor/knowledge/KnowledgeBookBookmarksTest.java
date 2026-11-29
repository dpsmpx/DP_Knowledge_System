/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.*;

public class KnowledgeBookBookmarksTest {
    private static final String SOURCE = "f".repeat(64) + ".epub";

    @Test public void bookmarksReferenceExactPassagesWithoutSavingText() throws Exception {
        final KnowledgeBookText.Passage one = new KnowledgeBookText.Passage("Глава 1", 1, "Секрет");
        final KnowledgeBookText.Passage two = new KnowledgeBookText.Passage("Глава 2", 2, "Второй");
        final KnowledgeBookText.Result book = new KnowledgeBookText.Result(Arrays.asList(one, two));
        final String refOne = KnowledgeBookBookmarks.reference(SOURCE, one);
        final String refTwo = KnowledgeBookBookmarks.reference(SOURCE, two);
        assertFalse(refOne.contains("Секрет"));
        assertFalse(KnowledgeBookBookmarks.key(SOURCE).contains("Секрет"));
        final KnowledgeBookBookmarks.Checked resolved = KnowledgeBookBookmarks.resolve(
                SOURCE, book, new HashSet<>(Arrays.asList(refTwo, refOne)));
        assertEquals(Arrays.asList(one, two), resolved.passages);
        assertEquals(2, resolved.validReferences.size());
        assertEquals(0, resolved.staleCount);
    }

    @Test public void changedOrCrossBookBookmarksAreNotPresented() throws Exception {
        final KnowledgeBookText.Passage original = new KnowledgeBookText.Passage("Глава", 1, "До");
        final KnowledgeBookText.Result changed = new KnowledgeBookText.Result(Arrays.asList(
                new KnowledgeBookText.Passage("Глава", 1, "После")));
        final String old = KnowledgeBookBookmarks.reference(SOURCE, original);
        final String foreign = KnowledgeBookBookmarks.reference("0".repeat(64) + ".epub", original);
        final KnowledgeBookBookmarks.Checked result = KnowledgeBookBookmarks.resolve(
                SOURCE, changed, new HashSet<>(Arrays.asList(old, foreign, "bad")));
        assertTrue(result.passages.isEmpty());
        assertEquals(3, result.staleCount);
        assertTrue(result.validReferences.isEmpty());
    }

    @Test public void rejectsUnboundedOrMalformedBookmarkData() throws Exception {
        assertNull(KnowledgeBookBookmarks.key("../book.epub"));
        assertNull(KnowledgeBookBookmarks.key("title.epub"));
        final Set<String> tooMany = new HashSet<>();
        for (int i = 0; i < 33; i++) tooMany.add("malformed-" + i);
        try {
            KnowledgeBookBookmarks.resolve(SOURCE, new KnowledgeBookText.Result(Arrays.asList(
                    new KnowledgeBookText.Passage("Глава", 1, "Текст"))), tooMany);
            fail("Unbounded preference set accepted");
        } catch (IOException expected) { /* Safe refusal. */ }
    }
}
