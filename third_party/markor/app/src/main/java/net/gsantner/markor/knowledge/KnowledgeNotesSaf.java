/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.File;
import java.io.FileInputStream;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Reads SAF tree, ordinary ZIP, or encrypted .dpksn into bounded memory. */
public final class KnowledgeNotesSaf {
    private static final int MAX_DEPTH = 10;

    private KnowledgeNotesSaf() {
    }

    public static Map<String, byte[]> readTree(final Context context, final Uri tree)
            throws IOException {
        final DocumentFile root = DocumentFile.fromTreeUri(context, tree);
        if (root == null || !root.isDirectory()) throw new IOException("Invalid SAF folder");
        final ArrayDeque<Folder> pending = new ArrayDeque<>();
        final Set<Uri> visited = new HashSet<>();
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        pending.add(new Folder(root, "", 0));
        int total = 0;
        int visitedEntries = 0;
        while (!pending.isEmpty()) {
            final Folder folder = pending.removeFirst();
            if (!visited.add(folder.file.getUri()) || folder.depth > MAX_DEPTH) {
                throw new IOException("Repeated or excessively deep SAF directory");
            }
            final DocumentFile[] children = folder.file.listFiles();
            for (final DocumentFile child : children) {
                if (++visitedEntries > 20_000) throw new IOException("Too many SAF entries");
                if (Thread.currentThread().isInterrupted()) throw new IOException("Import cancelled");
                final String name = child.getName();
                if (name == null || name.isEmpty() || name.equals(".")
                        || name.equals("..") || name.indexOf('/') >= 0
                        || name.indexOf('\\') >= 0) {
                    throw new IOException("Unsafe SAF filename");
                }
                if (name.startsWith(".")) continue; // App metadata, not user notes.
                final String path = folder.prefix + name;
                if (child.isDirectory()) {
                    if (folder.depth >= MAX_DEPTH) throw new IOException("Folder nesting too deep");
                    pending.addLast(new Folder(child, path + "/", folder.depth + 1));
                } else if (child.isFile() && KnowledgeNotesArchive.validNotePath(path)) {
                    if (notes.size() >= KnowledgeNotesArchive.MAX_NOTES || notes.containsKey(path)
                            || child.length() > KnowledgeNotesArchive.MAX_NOTE_BYTES) {
                        throw new IOException("Too many, duplicate, or oversized SAF notes");
                    }
                    final byte[] content;
                    try (InputStream input = context.getContentResolver().openInputStream(
                            child.getUri())) {
                        if (input == null) throw new IOException("Cannot open SAF note");
                        content = KnowledgePrivateNotesStore.readBounded(input,
                                KnowledgeNotesArchive.MAX_NOTE_BYTES);
                    }
                    KnowledgeNotesArchive.ensureUtf8(content);
                    if ((total += content.length) > KnowledgeNotesArchive.MAX_TOTAL_BYTES) {
                        throw new IOException("SAF notes exceed total size limit");
                    }
                    notes.put(path, content);
                }
            }
        }
        return notes;
    }

    /** Non-destructive import from DPKS's existing selected shared notebook. */
    public static Map<String, byte[]> readLocalFolder(final File directory) throws IOException {
        final File root = directory.getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Shared notebook directory missing");
        final String prefix = root.getPath() + File.separator;
        final ArrayDeque<LocalFolder> pending = new ArrayDeque<>();
        final Set<String> visited = new HashSet<>();
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        pending.add(new LocalFolder(root, 0));
        int total = 0;
        int entries = 0;
        while (!pending.isEmpty()) {
            final LocalFolder folder = pending.removeFirst();
            if (!visited.add(folder.file.getCanonicalPath()) || folder.depth > MAX_DEPTH) {
                throw new IOException("Loop or deeply nested shared folder");
            }
            final File[] children = folder.file.listFiles();
            if (children == null) throw new IOException("Cannot read shared folder");
            for (final File child : children) {
                if (++entries > 20_000 || Thread.currentThread().isInterrupted()) {
                    throw new IOException("Shared folder scan limit or cancellation");
                }
                if (child.getName().startsWith(".")) continue;
                final File canonical = child.getCanonicalFile();
                if (!canonical.getPath().startsWith(prefix)) {
                    continue; // Never follow external symlinks.
                }
                if (canonical.isDirectory()) {
                    if (folder.depth >= MAX_DEPTH) throw new IOException("Folder nesting too deep");
                    pending.add(new LocalFolder(canonical, folder.depth + 1));
                } else if (canonical.isFile()) {
                    final String path = canonical.getPath().substring(prefix.length())
                            .replace(File.separatorChar, '/');
                    if (!KnowledgeNotesArchive.validNotePath(path)) continue;
                    if (notes.size() >= KnowledgeNotesArchive.MAX_NOTES || notes.containsKey(path)
                            || canonical.length() > KnowledgeNotesArchive.MAX_NOTE_BYTES) {
                        throw new IOException("Too many or oversized shared notes");
                    }
                    final byte[] bytes;
                    try (InputStream input = new FileInputStream(canonical)) {
                        bytes = KnowledgePrivateNotesStore.readBounded(input,
                                KnowledgeNotesArchive.MAX_NOTE_BYTES);
                    }
                    KnowledgeNotesArchive.ensureUtf8(bytes);
                    if ((total += bytes.length) > KnowledgeNotesArchive.MAX_TOTAL_BYTES) {
                        throw new IOException("Shared notes exceed total size limit");
                    }
                    notes.put(path, bytes);
                }
            }
        }
        return notes;
    }

    public static Map<String, byte[]> readZip(final InputStream source) throws IOException {
        final byte[] raw = KnowledgePrivateNotesStore.readBounded(source,
                KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES);
        try {
            return KnowledgeNotesArchive.decode(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    public static Map<String, byte[]> readEncrypted(final InputStream source,
                                                     final char[] password)
            throws IOException, GeneralSecurityException {
        final byte[] raw = KnowledgePrivateNotesStore.readBounded(source,
                KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES + 64);
        try {
            final byte[] archive = KnowledgeNotesCrypto.decrypt(raw, password);
            try {
                return KnowledgeNotesArchive.decode(archive);
            } finally {
                Arrays.fill(archive, (byte) 0);
            }
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    private static final class Folder {
        final DocumentFile file;
        final String prefix;
        final int depth;

        Folder(final DocumentFile file, final String prefix, final int depth) {
            this.file = file;
            this.prefix = prefix;
            this.depth = depth;
        }
    }

    private static final class LocalFolder {
        final File file;
        final int depth;

        LocalFolder(final File file, final int depth) {
            this.file = file;
            this.depth = depth;
        }
    }
}
