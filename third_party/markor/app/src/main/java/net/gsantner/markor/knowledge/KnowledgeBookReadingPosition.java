/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

/** Bounded, content-addressed identity for the last opened book fragment, not a read receipt. */
public final class KnowledgeBookReadingPosition {
    private KnowledgeBookReadingPosition() { }

    /** Store only a SHA-256-derived identity, never a title, quote or external path. */
    public static String key(final String bookFileName) {
        if (bookFileName == null || !bookFileName.matches(
                "[0-9a-f]{64}\\.(epub|fb2|docx|txt|md|markdown|pdf)")) return null;
        return "last_opened_" + bookFileName;
    }

    /** Invalid or obsolete positions never open another fragment by accident. */
    public static int validIndex(final int savedIndex, final int passageCount) {
        return savedIndex >= 0 && savedIndex < passageCount ? savedIndex : -1;
    }
}
