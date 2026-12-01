/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded, private-only book bookmarks. Persist source/passsage fingerprints, never text. */
public final class KnowledgeBookBookmarks {
    public static final String PREFERENCES = "dpks-book-bookmarks-v1";
    public static final int MAX_BOOKMARKS = 32;

    public static final class Checked {
        public final List<KnowledgeBookText.Passage> passages;
        /** Exact zero-based positions in the current extraction, parallel to passages. */
        public final List<Integer> passageIndices;
        public final Set<String> validReferences;
        public final int staleCount;

        private Checked(final List<KnowledgeBookText.Passage> passages,
                        final List<Integer> passageIndices,
                        final Set<String> validReferences, final int staleCount) {
            this.passages = Collections.unmodifiableList(new ArrayList<>(passages));
            this.passageIndices = Collections.unmodifiableList(new ArrayList<>(passageIndices));
            this.validReferences = Collections.unmodifiableSet(new HashSet<>(validReferences));
            this.staleCount = staleCount;
        }
    }

    /** A manual toggle result; the caller persists the new set only after book verification. */
    public static final class Change {
        public final Set<String> references;
        public final boolean removed;

        private Change(final Set<String> references, final boolean removed) {
            this.references = Collections.unmodifiableSet(new HashSet<>(references));
            this.removed = removed;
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

    /** New bookmarks pin both the verified fingerprint and its extracted position. */
    public static String reference(final String bookFileName,
                                   final KnowledgeBookText.Passage passage,
                                   final int index) throws IOException {
        if (key(bookFileName) == null) throw new IOException("Invalid book identity");
        return KnowledgeBookNoteLink.create(bookFileName.substring(0, 64), passage, index);
    }

    /** Do not silently migrate legacy bookmarks; remove a unique v1 entry if it is toggled. */
    public static Change toggle(final String bookFileName, final KnowledgeBookText.Result text,
                                final Set<String> saved, final int index) throws IOException {
        if (key(bookFileName) == null || text == null || saved == null
                || index < 0 || index >= text.passages.size()) {
            throw new IOException("Invalid book bookmark position");
        }
        if (saved.size() > MAX_BOOKMARKS) throw new IOException("Too many book bookmarks");
        final KnowledgeBookText.Passage passage = text.passages.get(index);
        final String indexed = reference(bookFileName, passage, index);
        final String legacy = reference(bookFileName, passage);
        final Set<String> updated = new HashSet<>(saved);
        boolean removed = updated.remove(indexed);
        if (updated.contains(legacy)) {
            try {
                final KnowledgeBookNoteLink.Reference parsed = KnowledgeBookNoteLink.parse(legacy);
                if (KnowledgeBookNoteLink.findVerifiedPassage(text, parsed) == passage) {
                    updated.remove(legacy);
                    removed = true;
                }
            } catch (IOException staleOrAmbiguous) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("Bookmark toggle cancelled", staleOrAmbiguous);
                }
                // Preserve ambiguous legacy data for explicit user-directed cleanup.
            }
        }
        if (!removed) {
            if (updated.size() >= MAX_BOOKMARKS) throw new IOException("Too many book bookmarks");
            updated.add(indexed);
        }
        return new Change(updated, removed);
    }

    /** A search hit is only a hint: re-extracted source, position and fingerprint must agree. */
    public static Change toggleVerified(final String bookFileName,
                                        final KnowledgeBookText.Result reextracted,
                                        final Set<String> saved,
                                        final String expectedIndexedReference) throws IOException {
        final KnowledgeBookNoteLink.Reference reference =
                KnowledgeBookNoteLink.parse(expectedIndexedReference);
        if (key(bookFileName) == null || reference == null || reference.passageIndex < 0
                || !KnowledgeBookReadingPosition.matchesSource(
                        bookFileName, reference.originalSha256)) {
            throw new IOException("Invalid indexed search bookmark");
        }
        KnowledgeBookNoteLink.findVerifiedPassage(reextracted, reference);
        return toggle(bookFileName, reextracted, saved, reference.passageIndex);
    }

    /** Validate against the exact original and current extraction; never trust saved URIs. */
    public static Checked resolve(final String bookFileName, final KnowledgeBookText.Result text,
                                  final Set<String> saved) throws IOException {
        if (key(bookFileName) == null || text == null) throw new IOException("Invalid book");
        if (saved == null || saved.isEmpty()) {
            return new Checked(Collections.emptyList(), Collections.emptyList(),
                    Collections.emptySet(), 0);
        }
        if (saved.size() > MAX_BOOKMARKS) throw new IOException("Too many book bookmarks");
        final Set<String> legacy = new HashSet<>();
        final Set<Integer> located = new HashSet<>();
        final Set<String> valid = new HashSet<>();
        int stale = 0;
        for (final String uri : saved) {
            final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(uri);
            if (reference == null || !KnowledgeBookReadingPosition.matchesSource(
                    bookFileName, reference.originalSha256)) {
                stale++;
            } else if (reference.passageIndex < 0) {
                legacy.add(uri);
            } else {
                final int index = reference.passageIndex;
                if (index >= text.passages.size()) {
                    stale++;
                    continue;
                }
                try {
                    if (!uri.equals(reference(bookFileName, text.passages.get(index), index))) {
                        stale++;
                        continue;
                    }
                } catch (IOException invalidPassage) {
                    stale++;
                    continue;
                }
                located.add(index);
                valid.add(uri);
            }
        }
        if (!legacy.isEmpty()) {
            final Map<String, Integer> first = new HashMap<>();
            final Set<String> duplicates = new HashSet<>();
            for (int index = 0; index < text.passages.size(); index++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Bookmark scan cancelled");
                final String uri;
                try { uri = reference(bookFileName, text.passages.get(index)); }
                catch (IOException invalidPassage) { continue; }
                if (legacy.contains(uri)) {
                    if (first.containsKey(uri)) duplicates.add(uri);
                    else first.put(uri, index);
                }
            }
            for (final String uri : legacy) {
                if (!first.containsKey(uri) || duplicates.contains(uri)) {
                    stale++;
                } else {
                    located.add(first.get(uri));
                    valid.add(uri);
                }
            }
        }
        final List<KnowledgeBookText.Passage> passages = new ArrayList<>();
        final List<Integer> indices = new ArrayList<>();
        for (int index = 0; index < text.passages.size(); index++) {
            if (located.contains(index)) {
                passages.add(text.passages.get(index));
                indices.add(index);
            }
        }
        return new Checked(passages, indices, valid, stale);
    }
}
