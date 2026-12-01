/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;

import static org.junit.Assert.*;

public class KnowledgeBookReadThroughTest {
    private static final String SOURCE = "a".repeat(64) + ".epub";
    private static final KnowledgeBookText.Passage FIRST =
            new KnowledgeBookText.Passage("Глава", 1, "Первый текст");
    private static final KnowledgeBookText.Passage SECOND =
            new KnowledgeBookText.Passage("Глава", 2, "Второй текст");

    @Test public void manualCheckpointStoresOnlyHashesAndCountsExtractedFragments() throws Exception {
        final KnowledgeBookText.Result book = new KnowledgeBookText.Result(
                Arrays.asList(FIRST, SECOND));
        final String saved = KnowledgeBookReadThrough.checkpoint(SOURCE, book, SECOND);
        assertEquals("read_through_" + SOURCE, KnowledgeBookReadThrough.key(SOURCE));
        assertFalse(saved.contains("Второй"));
        assertTrue(saved.startsWith("v2:2:2:"));
        assertTrue(saved.contains(":dpksbook://source/"));
        assertTrue(saved.endsWith("&p=1"));
        final KnowledgeBookReadThrough.Checked checked =
                KnowledgeBookReadThrough.resolve(SOURCE, book, saved);
        assertNotNull(checked);
        assertEquals(2, checked.ordinal);
        assertEquals(2, checked.total);
        assertSame(SECOND, checked.passage);
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE, book, null));
    }

    @Test public void deletedChangedOrCrossBookSourceCannotBecomeReadingProgress()
            throws Exception {
        final KnowledgeBookText.Result original = new KnowledgeBookText.Result(
                Arrays.asList(FIRST, SECOND));
        final String saved = KnowledgeBookReadThrough.checkpoint(SOURCE, original, SECOND);
        final KnowledgeBookText.Result changed = new KnowledgeBookText.Result(Arrays.asList(
                FIRST, new KnowledgeBookText.Passage("Глава", 2, "Исправлено")));
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE, changed, saved));
        assertNull(KnowledgeBookReadThrough.resolve("b".repeat(64) + ".epub",
                new KnowledgeBookText.Result(Arrays.asList(FIRST, SECOND)), saved));
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE,
                new KnowledgeBookText.Result(Arrays.asList(FIRST, SECOND)), "bad"));
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE,
                new KnowledgeBookText.Result(Arrays.asList(SECOND, FIRST)), saved));
        assertNull(KnowledgeBookReadThrough.key("Private title.epub"));
    }

    @Test public void indexedCheckpointCanMarkDuplicatesButLegacyAmbiguityStillFails()
            throws Exception {
        final KnowledgeBookText.Passage third =
                new KnowledgeBookText.Passage("Ещё глава", 1, "Третий текст");
        final KnowledgeBookText.Result original = new KnowledgeBookText.Result(Arrays.asList(
                FIRST, SECOND, third));
        final KnowledgeBookText.Result ambiguous = new KnowledgeBookText.Result(Arrays.asList(
                FIRST, SECOND, new KnowledgeBookText.Passage("Глава", 2, "Второй текст")));
        final String saved = KnowledgeBookReadThrough.checkpoint(SOURCE, original, SECOND);
        assertNotNull(KnowledgeBookReadThrough.resolve(SOURCE, ambiguous, saved));
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE, original,
                saved.replace("v2:2:3:", "v2:3:3:")));
        final String indexedDuplicate = KnowledgeBookReadThrough.checkpoint(
                SOURCE, ambiguous, ambiguous.passages.get(2));
        assertEquals(3, KnowledgeBookReadThrough.resolve(
                SOURCE, ambiguous, indexedDuplicate).ordinal);
        final String legacy = saved.replace("v2:", "v1:").replace("&p=1", "");
        assertNotNull(KnowledgeBookReadThrough.resolve(SOURCE, original, legacy));
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE, ambiguous, legacy));
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE, original,
                saved.replace("&p=1", "&p=0")));
        try {
            KnowledgeBookReadThrough.checkpoint("book.epub", original, SECOND);
            fail("A title-based preference key was accepted");
        } catch (IOException expected) { /* No private title in the preference key. */ }
    }

    @Test public void changedEarlierPassagesInvalidateEvenIfTargetIndexStaysTheSame()
            throws Exception {
        final KnowledgeBookText.Passage third =
                new KnowledgeBookText.Passage("Финал", 1, "Третий текст");
        final KnowledgeBookText.Result original = new KnowledgeBookText.Result(Arrays.asList(
                FIRST, SECOND, third));
        final KnowledgeBookText.Result reordered = new KnowledgeBookText.Result(Arrays.asList(
                SECOND, FIRST, third));
        final String saved = KnowledgeBookReadThrough.checkpoint(SOURCE, original, third);
        assertNull(KnowledgeBookReadThrough.resolve(SOURCE, reordered, saved));
        assertNotNull(KnowledgeBookReadThrough.resolve(SOURCE, original, saved));
    }
}
