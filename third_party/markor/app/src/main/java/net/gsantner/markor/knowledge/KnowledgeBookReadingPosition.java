/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

/** Content-addressed identity for the last opened book fragment, not a read receipt. */
public final class KnowledgeBookReadingPosition {
    private KnowledgeBookReadingPosition() { }

    /** Store only a SHA-256-derived identity, never a title, quote or external path. */
    public static String key(final String bookFileName) {
        if (bookFileName == null || !bookFileName.matches(
                "[0-9a-f]{64}\\.(epub|fb2|docx|txt|md|markdown|pdf|xhtml)")) return null;
        return "last_opened_" + bookFileName;
    }

    /** A cross-book or malformed reference must never restore a fragment. */
    public static boolean matchesSource(final String bookFileName, final String sourceSha256) {
        return key(bookFileName) != null && sourceSha256 != null
                && bookFileName.substring(0, 64).equals(sourceSha256);
    }
}
