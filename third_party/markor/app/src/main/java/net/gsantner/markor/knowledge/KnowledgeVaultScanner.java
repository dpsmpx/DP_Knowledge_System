/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Added to the Markor fork for DP Knowledge System.
 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Read-only, bounded discovery of Markdown files in a local notebook folder.
 *
 * No note is opened for content reading, modified, moved, or deleted. Canonical
 * paths ensure that a symlink never escapes the selected notebook root.
 */
public final class KnowledgeVaultScanner {
    public static final int MAX_NOTES = 200_000;

    public interface Cancellation {
        boolean isCancelled();
    }

    /** Bounded count-only progress: never exposes names or note content. */
    public interface Progress {
        void onProgress(int discoveredNotes, int visitedDirectories);
    }

    public static final class Note {
        public final File file;
        public final String relativePath;
        public final long sizeBytes;
        public final long modifiedAtMillis;

        private Note(final File file, final String relativePath) {
            this.file = file;
            this.relativePath = relativePath;
            this.sizeBytes = file.length();
            this.modifiedAtMillis = file.lastModified();
        }
    }

    public static final class Snapshot {
        public final List<Note> notes;
        public final int unreadableDirectories;
        public final boolean truncated;

        // In-memory only: bind even an empty or partial scan to its selected root.
        private final String canonicalRoot;

        private Snapshot(final String canonicalRoot, final List<Note> notes,
                         final int unreadableDirectories, final boolean truncated) {
            this.canonicalRoot = canonicalRoot;
            this.notes = Collections.unmodifiableList(notes);
            this.unreadableDirectories = unreadableDirectories;
            this.truncated = truncated;
        }

        boolean belongsToCanonicalRoot(final String path) {
            return canonicalRoot.equals(path);
        }
    }

    private static final Comparator<Note> NOTE_ORDER = (left, right) -> {
        final int folded = left.relativePath.compareToIgnoreCase(right.relativePath);
        return folded != 0 ? folded : left.relativePath.compareTo(right.relativePath);
    };

    private KnowledgeVaultScanner() {
    }

    public static Snapshot scan(final File notebook, final int limit, final Cancellation cancellation)
            throws IOException {
        return scan(notebook, limit, cancellation, null);
    }

    public static Snapshot scan(final File notebook, final int limit,
                                final Cancellation cancellation, final Progress progress)
            throws IOException {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        if (notebook == null) {
            throw new IOException("Notebook is not selected");
        }

        final File root = notebook.getCanonicalFile();
        if (!root.isDirectory()) {
            throw new IOException("Notebook directory is unavailable");
        }
        final String rootPrefix = root.getPath().endsWith(File.separator)
                ? root.getPath() : root.getPath() + File.separator;
        final ArrayDeque<File> queue = new ArrayDeque<>();
        final Set<String> scheduledDirectories = new HashSet<>();
        final Set<String> visitedFiles = new HashSet<>();
        final List<Note> notes = new ArrayList<>();
        int unreadable = 0;
        int inspectedDirectories = 0;
        boolean truncated = false;
        scheduledDirectories.add(root.getPath());
        queue.add(root);

        while (!queue.isEmpty()) {
            checkCancelled(cancellation);
            final File directory = queue.removeFirst();
            inspectedDirectories++;
            final String canonicalDirectory;
            try {
                canonicalDirectory = directory.getCanonicalPath();
            } catch (IOException ignored) {
                unreadable++;
                continue;
            }
            // A queued canonical directory may have been replaced by a symlink.
            // Mark this traversal partial instead of trusting an altered target.
            if (!directory.getPath().equals(canonicalDirectory)
                    || !isInsideRoot(root.getPath(), rootPrefix, canonicalDirectory)) {
                unreadable++;
                continue;
            }
            final File[] children = directory.listFiles();
            if (children == null) {
                unreadable++;
                continue;
            }

            for (final File child : children) {
                checkCancelled(cancellation);
                if (child.getName().startsWith(".")) {
                    continue; // Internal vault metadata, caches, and hidden files.
                }
                final String childPath;
                try {
                    childPath = child.getCanonicalPath();
                } catch (IOException ignored) {
                    unreadable++;
                    continue;
                }
                if (!childPath.startsWith(rootPrefix)) {
                    continue; // Do not traverse or expose external symlink targets.
                }
                if (hasHiddenComponent(childPath, rootPrefix.length())) {
                    continue; // Visible aliases must not expose hidden vault metadata.
                }
                final File canonicalChild = new File(childPath);
                if (canonicalChild.isDirectory()) {
                    if (scheduledDirectories.add(childPath)) queue.addLast(canonicalChild);
                } else if (canonicalChild.isFile() && isMarkdown(child.getName())
                        // A Markdown alias cannot turn a non-Markdown target
                        // into a note. Keep the existing lexical-name filter.
                        && (child.getName().equals(canonicalChild.getName())
                                || isMarkdown(canonicalChild.getName()))
                        && visitedFiles.add(childPath)) {
                    // Exactly limit unique notes is still a complete scan.
                    // Only an additional distinct eligible note proves truncation.
                    if (notes.size() == limit) {
                        truncated = true;
                        queue.clear();
                        break;
                    }
                    notes.add(new Note(canonicalChild,
                            childPath.substring(rootPrefix.length()).replace(File.separatorChar, '/')));
                    if (progress != null && notes.size() % 512 == 0) {
                        progress.onProgress(notes.size(), inspectedDirectories);
                    }
                }
            }
        }

        Collections.sort(notes, NOTE_ORDER);
        checkCancelled(cancellation);
        if (progress != null) {
            progress.onProgress(notes.size(), inspectedDirectories);
        }
        return new Snapshot(root.getPath(), notes, unreadable, truncated);
    }

    private static boolean isInsideRoot(final String root, final String prefix, final String path) {
        return path.equals(root) || path.startsWith(prefix);
    }

    // Inspect canonical components below the selected root, without allocating a split array.
    private static boolean hasHiddenComponent(final String path, final int relativeStart) {
        for (int i = relativeStart; i < path.length(); i++) {
            if (path.charAt(i) == '.' && (i == relativeStart
                    || path.charAt(i - 1) == File.separatorChar)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMarkdown(final String name) {
        final String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md") || lower.endsWith(".markdown");
    }

    private static void checkCancelled(final Cancellation cancellation) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()
                || (cancellation != null && cancellation.isCancelled())) {
            throw new InterruptedIOException("Vault scan cancelled");
        }
    }
}
