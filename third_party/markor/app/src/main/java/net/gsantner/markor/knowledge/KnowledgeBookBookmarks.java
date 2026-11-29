/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Bounded, private-only book bookmarks. Persist source/passsage fingerprints, never text. */
public final class KnowledgeBookBookmarks {
    public static final String PREFERENCES = "dpks-book-bookmarks-v1";
    public static final int MAX_BOOKMARKS = 32;

    public static final class Checked {
        public final List<KnowledgeBookText.Passage> passages;
        public final Set<String> validReferences;
        public final int staleCount;

        private Checked(final List<KnowledgeBookText.Passage> passages,
                        final Set<String> validReferences, final int staleCount) {
            this.passages = Collections.unmodifiableList(new ArrayList<>(passages));
            this.validReferences = Collections.unmodifiableSet(new HashSet<>(validReferences));
            this.staleCount = staleCount;
        }
    }

    private KnowledgeBookBookmarks() { }

    public static String key(final String bookFileName) {
        return KnowledgeBookReadingPosition.key(bookFileName) == null
                ? null : "bookmarks_" + bookFileName;
    }

    public static String reference(final String bookFileName,
                                   final KnowledgeBookText.Passage passage) throws IOException {
        if (key(bookFileName) == null) throw new IOException("Invalid book identity");
        return KnowledgeBookNoteLink.create(bookFileName.substring(0, 64), passage);
    }

    /** Validate against the exact original and current extraction; never trust saved URIs. */
    public static Checked resolve(final String bookFileName, final KnowledgeBookText.Result text,
                                  final Set<String> saved) throws IOException {
        if (key(bookFileName) == null || text == null) throw new IOException("Invalid book");
        if (saved == null || saved.isEmpty()) {
            return new Checked(Collections.emptyList(), Collections.emptySet(), 0);
        }
        if (saved.size() > MAX_BOOKMARKS) throw new IOException("Too many book bookmarks");
        final Set<String> unresolved = new HashSet<>();
        int stale = 0;
        for (final String uri : saved) {
            final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(uri);
            if (reference == null || !KnowledgeBookReadingPosition.matchesSource(
                    bookFileName, reference.originalSha256)) stale++;
            else unresolved.add(uri);
        }
        final List<KnowledgeBookText.Passage> passages = new ArrayList<>();
        final Set<String> valid = new HashSet<>();
        for (final KnowledgeBookText.Passage passage : text.passages) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Bookmark scan cancelled");
            final String uri;
            try { uri = reference(bookFileName, passage); }
            catch (IOException invalidPassage) { continue; }
            if (unresolved.remove(uri)) {
                passages.add(passage);
                valid.add(uri);
            }
        }
        return new Checked(passages, valid, stale + unresolved.size());
    }
}
