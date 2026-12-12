/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * On-demand backlinks from user notes to an exact imported book hash.
 * Never indexes, caches, or exports note text; an invalid/incomplete scan fails closed.
 */
public final class KnowledgeBookBacklinks {
    public static final String EXTRA_BOOK_SHA = "net.gsantner.markor.dpks.BOOK_BACKLINK_SHA";
    public static final String EXTRA_PASSAGE_URI = "net.gsantner.markor.dpks.BOOK_BACKLINK_PASSAGE";
    public static final int PAGE_SIZE = 40;
    private static final int MAX_SHARED_NOTES = 20_000;
    private static final int MAX_SHARED_ENTRIES = 25_000;
    private static final int MAX_FOLDER_DEPTH = 12;
    private static final long MAX_SHARED_BYTES = 128L * 1024 * 1024;
    private static final int MAX_LINK_CANDIDATES_PER_NOTE = 5_000;

    public static final class Summary {
        public final List<String> names;
        public final int scannedNotes;

        private Summary(final List<String> found, final int scanned) {
            final List<String> ordered = new ArrayList<>(found);
            Collections.sort(ordered);
            names = Collections.unmodifiableList(ordered);
            scannedNotes = scanned;
        }
    }

    private static final class Folder {
        final File directory;
        final int depth;

        Folder(final File source, final int level) {
            directory = source;
            depth = level;
        }
    }

    private KnowledgeBookBacklinks() { }

    public static boolean validSha(final String sha) {
        return sha != null && sha.matches("[0-9a-f]{64}");
    }

    /** A fragment filter must be a complete indexed link for this exact book. */
    public static boolean validPassage(final String sha, final String uri) {
        final KnowledgeBookNoteLink.Reference ref = KnowledgeBookNoteLink.parse(uri);
        return validSha(sha) && ref != null && ref.passageIndex >= 0
                && sha.equals(ref.originalSha256) && uri.equals(ref.uri);
    }

    private static void requireScope(final String sha, final String uri) throws IOException {
        requireSha(sha);
        if (uri != null && !validPassage(sha, uri)) throw new IOException("Invalid passage scope");
    }

    /** Already-unlocked archive bytes; caller must scrub the map when the session closes. */
    public static Summary privateNotes(final Map<String, byte[]> notes, final String sha)
            throws IOException {
        return privateNotes(notes, sha, null);
    }

    public static Summary privateNotes(final Map<String, byte[]> notes, final String sha,
            final String uri) throws IOException {
        requireScope(sha, uri);
        if (notes == null || notes.size() > KnowledgeNotesArchive.MAX_NOTES) {
            throw new IOException("Invalid private note collection");
        }
        final List<String> names = new ArrayList<>();
        int scanned = 0;
        long total = 0;
        for (final Map.Entry<String, byte[]> item : notes.entrySet()) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Scan cancelled");
            final String path = item.getKey();
            final byte[] content = item.getValue();
            if (!KnowledgeNotesArchive.validNotePath(path) || content == null
                    || content.length > KnowledgeNotesArchive.MAX_NOTE_BYTES
                    || total > KnowledgeNotesArchive.MAX_TOTAL_BYTES - content.length) {
                throw new IOException("Unsafe private note during backlink scan");
            }
            total += content.length;
            scanned++;
            if (matches(content, sha, uri)) names.add(path);
        }
        return new Summary(names, scanned);
    }

    /** Only the configured shared notebook, no arbitrary SAF provider or external traversal. */
    public static Summary sharedNotebook(final File directory, final String sha)
            throws IOException {
        return sharedNotebook(directory, sha, null);
    }

    public static Summary sharedNotebook(final File directory, final String sha, final String uri)
            throws IOException {
        requireScope(sha, uri);
        if (directory == null) throw new IOException("Shared notebook missing");
        final File root = directory.getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Shared notebook missing");
        final String prefix = root.getPath() + File.separator;
        final ArrayDeque<Folder> queue = new ArrayDeque<>();
        final Set<String> visited = new HashSet<>();
        final List<String> names = new ArrayList<>();
        queue.add(new Folder(root, 0));
        int entries = 0;
        int scanned = 0;
        long total = 0;
        while (!queue.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Scan cancelled");
            final Folder folder = queue.removeFirst();
            if (!visited.add(folder.directory.getCanonicalPath())) {
                throw new IOException("Shared notebook contains a directory loop");
            }
            final File[] children = folder.directory.listFiles();
            if (children == null) throw new IOException("Shared notebook cannot be read");
            for (final File child : children) {
                if (++entries > MAX_SHARED_ENTRIES) throw new IOException("Shared notebook has too many entries");
                if (Thread.currentThread().isInterrupted()) throw new IOException("Scan cancelled");
                if (child.getName().startsWith(".")) continue; // Obsidian/app hidden metadata.
                final File real = child.getCanonicalFile();
                if (!real.getPath().startsWith(prefix)) {
                    throw new IOException("Shared notebook has an unsafe external link");
                }
                if (real.isDirectory()) {
                    if (folder.depth >= MAX_FOLDER_DEPTH) {
                        throw new IOException("Shared notebook nesting is too deep");
                    }
                    queue.addLast(new Folder(real, folder.depth + 1));
                } else if (real.isFile()) {
                    final String relative = real.getPath().substring(prefix.length())
                            .replace(File.separatorChar, '/');
                    if (!KnowledgeNotesArchive.validNotePath(relative)) continue;
                    if (++scanned > MAX_SHARED_NOTES || real.length() < 0
                            || real.length() > KnowledgeNotesArchive.MAX_NOTE_BYTES
                            || total > MAX_SHARED_BYTES - real.length()) {
                        throw new IOException("Shared notebook scan exceeds safety budget");
                    }
                    total += real.length();
                    if (readMatchingNote(real, sha, uri)) names.add(relative);
                }
            }
        }
        return new Summary(names, scanned);
    }

    /** Recheck the exact selected file before sending it to the ordinary Markdown editor. */
    public static File verifiedSharedNote(final File directory, final String relative,
                                          final String sha) throws IOException {
        return verifiedSharedNote(directory, relative, sha, null);
    }

    public static File verifiedSharedNote(final File directory, final String relative,
            final String sha, final String uri) throws IOException {
        requireScope(sha, uri);
        if (directory == null || !KnowledgeNotesArchive.validNotePath(relative)) {
            throw new IOException("Invalid shared note path");
        }
        final File root = directory.getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Shared notebook missing");
        final String prefix = root.getPath() + File.separator;
        final File note = new File(root, relative).getCanonicalFile();
        if (!note.getPath().startsWith(prefix) || !note.isFile()
                || !readMatchingNote(note, sha, uri)) {
            throw new IOException("Note no longer links to the verified book");
        }
        return note;
    }

    /** Recheck a selected private note against the same indexed scope before opening. */
    public static boolean matchesPassage(final byte[] content, final String sha, final String uri)
            throws IOException {
        if (!validPassage(sha, uri) || content == null) throw new IOException("Invalid passage scope");
        return matches(content, sha, uri);
    }

    private static boolean readMatchingNote(final File note, final String sha, final String uri)
            throws IOException {
        if (note.length() < 0 || note.length() > KnowledgeNotesArchive.MAX_NOTE_BYTES) {
            throw new IOException("Shared note is too large");
        }
        final byte[] content;
        try (InputStream input = new FileInputStream(note)) {
            content = readBounded(input, KnowledgeNotesArchive.MAX_NOTE_BYTES);
        }
        try {
            return matches(content, sha, uri);
        } finally {
            Arrays.fill(content, (byte) 0);
        }
    }

    private static byte[] readBounded(final InputStream source, final int maxBytes)
            throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final byte[] chunk = new byte[8_192];
        int read;
        while ((read = source.read(chunk)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Scan cancelled");
            if (read > maxBytes - output.size()) throw new IOException("Oversized note during scan");
            output.write(chunk, 0, read);
        }
        return output.toByteArray();
    }

    private static boolean matches(final byte[] raw, final String sha, final String uri) throws IOException {
        if (raw.length > KnowledgeNotesArchive.MAX_NOTE_BYTES) {
            throw new IOException("Oversized note during scan");
        }
        final String markdown;
        try {
            markdown = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("Note is not UTF-8", invalid);
        }
        int start = markdown.indexOf(KnowledgeBookNoteLink.PREFIX);
        int inspected = 0;
        while (start >= 0) {
            if (++inspected > MAX_LINK_CANDIDATES_PER_NOTE) {
                throw new IOException("Too many book links in note");
            }
            final KnowledgeBookNoteLink.Reference candidate =
                    KnowledgeBookNoteLink.parseAt(markdown, start);
            if (candidate != null && sha.equals(candidate.originalSha256)
                    && (uri == null || uri.equals(candidate.uri))) return true;
            start = markdown.indexOf(KnowledgeBookNoteLink.PREFIX,
                    start + KnowledgeBookNoteLink.PREFIX.length());
        }
        return false;
    }

    private static void requireSha(final String sha) throws IOException {
        if (!validSha(sha)) throw new IOException("Invalid book source identity");
    }

    public static int pageCount(final Summary summary) {
        return summary.names.isEmpty() ? 0 : (summary.names.size() - 1) / PAGE_SIZE + 1;
    }

    public static List<String> page(final Summary summary, final int pageIndex) {
        if (pageIndex < 0 || pageIndex >= pageCount(summary)) return Collections.emptyList();
        final int from = pageIndex * PAGE_SIZE;
        return summary.names.subList(from, Math.min(from + PAGE_SIZE, summary.names.size()));
    }
}
