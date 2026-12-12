/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Bounded Markdown-only ZIP codec. It is plaintext only inside memory; callers
 * must encrypt before persistent storage or portable encrypted export.
 */
public final class KnowledgeNotesArchive {
    public static final int MAX_NOTES = 2_000;
    public static final int MAX_NOTE_BYTES = 2_000_000;
    public static final int MAX_TOTAL_BYTES = 28_000_000;
    private static final int MAX_PATH_BYTES = 512;

    private KnowledgeNotesArchive() {
    }

    public static boolean validNotePath(final String path) {
        if (path == null || path.isEmpty() || path.startsWith("/")
                || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0
                || StandardCharsets.UTF_8.encode(path).remaining() > MAX_PATH_BYTES) {
            return false;
        }
        final String[] segments = path.split("/", -1);
        for (final String segment : segments) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
                    || segment.startsWith(".")) {
                return false;
            }
        }
        final String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md") || lower.endsWith(".markdown")
                || lower.endsWith(".txt");
    }

    public static byte[] encode(final Map<String, byte[]> notes) throws IOException {
        if (notes == null || notes.size() > MAX_NOTES) {
            throw new IOException("Too many notes");
        }
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        int total = 0;
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            for (final Map.Entry<String, byte[]> entry : new TreeMap<>(notes).entrySet()) {
                final byte[] body = entry.getValue();
                if (!validNotePath(entry.getKey()) || body == null
                        || body.length > MAX_NOTE_BYTES
                        || (total += body.length) > MAX_TOTAL_BYTES) {
                    throw new IOException("Invalid note path or size");
                }
                final ZipEntry item = new ZipEntry(entry.getKey());
                item.setTime(0L);
                zip.putNextEntry(item);
                zip.write(body);
                zip.closeEntry();
            }
        }
        if (output.size() > KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES) {
            throw new IOException("Note archive exceeds encrypted storage limit");
        }
        return output.toByteArray();
    }

    public static Map<String, byte[]> decode(final byte[] zipBytes) throws IOException {
        if (zipBytes == null || zipBytes.length > KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES) {
            throw new IOException("Invalid archive size");
        }
        return decode(new ByteArrayInputStream(zipBytes));
    }

    /** The input stream belongs to the caller and is not closed here. */
    public static Map<String, byte[]> decode(final InputStream source) throws IOException {
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        int total = 0;
        final ZipInputStream zip = new ZipInputStream(source, StandardCharsets.UTF_8);
        ZipEntry entry;
        while ((entry = zip.getNextEntry()) != null) {
            if (entry.isDirectory()) {
                // Directory entries have no semantic meaning; validate them as well.
                final String name = entry.getName();
                if (name == null || !validDirectory(name)) {
                    throw new IOException("Unsafe directory in ZIP");
                }
                zip.closeEntry();
                continue;
            }
            final String name = entry.getName();
            if (!validNotePath(name) || notes.containsKey(name)
                    || notes.size() >= MAX_NOTES || entry.getSize() > MAX_NOTE_BYTES) {
                throw new IOException("Unsafe, duplicate, or oversized ZIP entry");
            }
            final ByteArrayOutputStream body = new ByteArrayOutputStream();
            final byte[] buffer = new byte[8192];
            int count;
            while ((count = zip.read(buffer)) != -1) {
                if (body.size() + count > MAX_NOTE_BYTES
                        || total + body.size() + count > MAX_TOTAL_BYTES) {
                    throw new IOException("ZIP expanded beyond limit");
                }
                body.write(buffer, 0, count);
            }
            final byte[] raw = body.toByteArray();
            ensureUtf8(raw);
            total += raw.length;
            notes.put(name, raw);
            zip.closeEntry();
        }
        return Collections.unmodifiableMap(notes);
    }

    private static boolean validDirectory(final String name) {
        if (!name.endsWith("/") || name.length() < 2) return false;
        return validNotePath(name + "placeholder.md");
    }

    public static void ensureUtf8(final byte[] text) throws IOException {
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(text));
        } catch (CharacterCodingException e) {
            throw new IOException("Note is not valid UTF-8", e);
        }
    }
}
