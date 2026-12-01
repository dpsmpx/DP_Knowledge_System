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

    @Test public void indexedBookmarksDistinguishDuplicatesButLegacyAmbiguityIsStale()
            throws Exception {
        final KnowledgeBookText.Passage first = new KnowledgeBookText.Passage("Раздел", 1, "Повтор");
        final KnowledgeBookText.Passage second = new KnowledgeBookText.Passage("Раздел", 1, "Повтор");
        final KnowledgeBookText.Passage other = new KnowledgeBookText.Passage("Другой", 1, "Текст");
        final KnowledgeBookText.Result book = new KnowledgeBookText.Result(
                Arrays.asList(first, second, other));
        final String legacy = KnowledgeBookBookmarks.reference(SOURCE, first);
        final String indexedFirst = KnowledgeBookBookmarks.reference(SOURCE, first, 0);
        final String indexedSecond = KnowledgeBookBookmarks.reference(SOURCE, second, 1);
        final String uniqueLegacy = KnowledgeBookBookmarks.reference(SOURCE, other);
        final KnowledgeBookBookmarks.Checked resolved = KnowledgeBookBookmarks.resolve(
                SOURCE, book, new HashSet<>(Arrays.asList(legacy, indexedFirst,
                        indexedSecond, uniqueLegacy)));
        assertEquals(Arrays.asList(first, second, other), resolved.passages);
        assertEquals(Arrays.asList(0, 1, 2), resolved.passageIndices);
        assertEquals(1, resolved.staleCount);
        assertEquals(new HashSet<>(Arrays.asList(indexedFirst, indexedSecond, uniqueLegacy)),
                resolved.validReferences);
        final KnowledgeBookBookmarks.Checked mismatched = KnowledgeBookBookmarks.resolve(
                SOURCE, book, new HashSet<>(Arrays.asList(
                        KnowledgeBookBookmarks.reference(SOURCE, other, 0),
                        KnowledgeBookBookmarks.reference(SOURCE, first, 99))));
        assertEquals(2, mismatched.staleCount);
        assertTrue(mismatched.passages.isEmpty());
    }

    @Test public void toggleUsesIndexedReferencesAndRemovesUniqueLegacyWithoutMigration()
            throws Exception {
        final KnowledgeBookText.Passage first = new KnowledgeBookText.Passage("Глава", 1, "Один");
        final KnowledgeBookText.Passage second = new KnowledgeBookText.Passage("Глава", 2, "Два");
        final KnowledgeBookText.Result book = new KnowledgeBookText.Result(
                Arrays.asList(first, second));
        final String old = KnowledgeBookBookmarks.reference(SOURCE, first);
        final String indexedSecond = KnowledgeBookBookmarks.reference(SOURCE, second, 1);
        final KnowledgeBookBookmarks.Change removeOld = KnowledgeBookBookmarks.toggle(
                SOURCE, book, new HashSet<>(Arrays.asList(old, indexedSecond)), 0);
        assertTrue(removeOld.removed);
        assertEquals(new HashSet<>(Arrays.asList(indexedSecond)), removeOld.references);
        final KnowledgeBookBookmarks.Change add = KnowledgeBookBookmarks.toggle(
                SOURCE, book, removeOld.references, 0);
        assertFalse(add.removed);
        assertTrue(add.references.contains(KnowledgeBookBookmarks.reference(SOURCE, first, 0)));
        assertTrue(KnowledgeBookBookmarks.toggle(SOURCE, book, add.references, 0).removed);
        assertTrue(KnowledgeBookBookmarks.toggle(SOURCE, book,
                new HashSet<>(Arrays.asList(old,
                        KnowledgeBookBookmarks.reference(SOURCE, first, 0))), 0).references.isEmpty());
    }

    @Test public void togglingDuplicateLeavesUnverifiableLegacyForExplicitCleanup()
            throws Exception {
        final KnowledgeBookText.Passage first = new KnowledgeBookText.Passage("Глава", 1, "Один");
        final KnowledgeBookText.Passage duplicate = new KnowledgeBookText.Passage("Глава", 1, "Один");
        final KnowledgeBookText.Result book = new KnowledgeBookText.Result(
                Arrays.asList(first, duplicate));
        final String legacy = KnowledgeBookBookmarks.reference(SOURCE, first);
        final KnowledgeBookBookmarks.Change changed = KnowledgeBookBookmarks.toggle(
                SOURCE, book, new HashSet<>(Arrays.asList(legacy)), 1);
        assertFalse(changed.removed);
        assertTrue(changed.references.contains(legacy));
        assertTrue(changed.references.contains(KnowledgeBookBookmarks.reference(SOURCE, duplicate, 1)));
        assertEquals(1, KnowledgeBookBookmarks.resolve(SOURCE, book, changed.references).staleCount);
    }

    @Test public void crossBookSearchBookmarkRequiresExactIndexedReextraction()
            throws Exception {
        final KnowledgeBookText.Passage repeated =
                new KnowledgeBookText.Passage("Раздел", 1, "Одинаковая цитата");
        final KnowledgeBookText.Passage other =
                new KnowledgeBookText.Passage("Раздел", 2, "Другой фрагмент");
        final KnowledgeBookText.Result verified = new KnowledgeBookText.Result(
                Arrays.asList(repeated, other, repeated));
        final String expected = KnowledgeBookBookmarks.reference(SOURCE, repeated, 2);
        final KnowledgeBookBookmarks.Change added = KnowledgeBookBookmarks.toggleVerified(
                SOURCE, verified, new HashSet<>(), expected);
        assertFalse(added.removed);
        assertEquals(new HashSet<>(Arrays.asList(expected)), added.references);
        assertEquals(Arrays.asList(repeated), KnowledgeBookBookmarks.resolve(
                SOURCE, verified, added.references).passages);
        assertEquals(Arrays.asList(2), KnowledgeBookBookmarks.resolve(
                SOURCE, verified, added.references).passageIndices);
        final KnowledgeBookBookmarks.Change removed = KnowledgeBookBookmarks.toggleVerified(
                SOURCE, verified, added.references, expected);
        assertTrue(removed.removed);
        assertTrue(removed.references.isEmpty());

        final String foreign = KnowledgeBookBookmarks.reference(
                "0".repeat(64) + ".epub", repeated, 2);
        final String legacy = KnowledgeBookBookmarks.reference(SOURCE, repeated);
        final String wrongPosition = KnowledgeBookBookmarks.reference(SOURCE, repeated, 1);
        for (final String suspect : Arrays.asList(foreign, legacy, wrongPosition, "bad")) {
            try {
                KnowledgeBookBookmarks.toggleVerified(SOURCE, verified,
                        new HashSet<>(), suspect);
                fail("Unverified search bookmark accepted: " + suspect);
            } catch (IOException expectedFailure) { /* Refuse stale or unindexed hits. */ }
        }
        final KnowledgeBookText.Result changed = new KnowledgeBookText.Result(
                Arrays.asList(repeated, other,
                        new KnowledgeBookText.Passage("Раздел", 1, "Изменено")));
        try {
            KnowledgeBookBookmarks.toggleVerified(SOURCE, changed, new HashSet<>(), expected);
            fail("A changed extracted passage was bookmarked");
        } catch (IOException expectedFailure) { /* Refuse changed passages. */ }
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
