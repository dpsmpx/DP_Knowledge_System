/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import static org.junit.Assert.*;

public class KnowledgeBookReadingPositionTest {
    private static final String HASH = "abcdef0123456789".repeat(4);

    @Test public void identityContainsNoBookTitleAndIsEditionBound() {
        assertEquals("last_opened_" + HASH + ".epub",
                KnowledgeBookReadingPosition.key(HASH + ".epub"));
        assertNotEquals(KnowledgeBookReadingPosition.key(HASH + ".epub"),
                KnowledgeBookReadingPosition.key(HASH + ".pdf"));
        assertNotEquals(KnowledgeBookReadingPosition.key(HASH + ".epub"),
                KnowledgeBookReadingPosition.key("0".repeat(64) + ".epub"));
        assertNull(KnowledgeBookReadingPosition.key("Private book title.epub"));
        assertNull(KnowledgeBookReadingPosition.key("../" + HASH + ".epub"));
        assertNull(KnowledgeBookReadingPosition.key(HASH + ".epub.name"));
        assertNull(KnowledgeBookReadingPosition.key(HASH.toUpperCase() + ".epub"));
    }

    @Test public void invalidOrStalePositionNeverPointsAtWrongPassage() {
        assertEquals(0, KnowledgeBookReadingPosition.validIndex(0, 1));
        assertEquals(9, KnowledgeBookReadingPosition.validIndex(9, 10));
        assertEquals(-1, KnowledgeBookReadingPosition.validIndex(-1, 10));
        assertEquals(-1, KnowledgeBookReadingPosition.validIndex(10, 10));
        assertEquals(-1, KnowledgeBookReadingPosition.validIndex(0, 0));
        assertEquals(-1, KnowledgeBookReadingPosition.validIndex(Integer.MAX_VALUE, 10));
    }
}
