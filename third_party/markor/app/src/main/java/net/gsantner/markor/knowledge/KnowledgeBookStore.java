/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** User-owned book originals in private filesDir; included by full migration inventory. */
public final class KnowledgeBookStore {
    public static final String DIRECTORY = "dpks-books-v1";

    public static final class Book {
        public final String title;
        public final File file;
        public final String extension;

        Book(final String title, final File file, final String extension) {
            this.title = title;
            this.file = file;
            this.extension = extension;
        }
    }

    private final File root;

    public KnowledgeBookStore(final File root) { this.root = root; }

    public static String extension(final String filename) throws IOException {
        if (filename == null) throw new IOException("Book filename is missing");
        final int dot = filename.lastIndexOf('.');
        final String ext = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!KnowledgeBookText.supported(ext)) throw new IOException("Unsupported book format");
        return ext;
    }

    /** Never trusts the provider's size/name, and never overwrites an existing book. */
    public Book importBook(final InputStream source, final String filename) throws IOException {
        final String ext = extension(filename);
        final String cleanName = displayName(filename);
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create book library");
        final File staged = new File(root, ".import-" + UUID.randomUUID());
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException missing) { throw new IOException(missing); }
        long total = 0;
        try {
            try (FileOutputStream output = new FileOutputStream(staged)) {
                final byte[] buffer = new byte[8192];
                int read;
                while ((read = source.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()
                            || total > KnowledgeBookText.MAX_SOURCE_BYTES - read) {
                        throw new IOException("Book size limit or import cancelled");
                    }
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                    total += read;
                }
                output.getFD().sync();
            }
            if (total == 0) throw new IOException("Book is empty");
            // Validate source before it becomes part of the user's library.
            KnowledgeBookReader.extract(staged, ext);
            final StringBuilder hex = new StringBuilder(64);
            for (final byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            final String id = hex + "." + ext;
            final File stored = new File(root, id);
            final boolean newOriginal = !stored.isFile();
            if (newOriginal) {
                if (stored.exists() || !staged.renameTo(stored)) {
                    throw new IOException("Cannot commit imported book");
                }
            }
            final File title = new File(root, id + ".name");
            try {
                if (!title.exists()) {
                    final File temporaryTitle = new File(root, ".name-" + UUID.randomUUID());
                    try {
                        try (FileOutputStream output = new FileOutputStream(temporaryTitle)) {
                            output.write(cleanName.getBytes(StandardCharsets.UTF_8));
                            output.getFD().sync();
                        }
                        if (!temporaryTitle.renameTo(title) && !title.exists()) {
                            throw new IOException("Cannot store book title");
                        }
                    } finally {
                        if (temporaryTitle.exists()) temporaryTitle.delete();
                    }
                }
            } catch (IOException problem) {
                if (newOriginal) stored.delete();
                throw problem;
            }
            return new Book(readName(title, cleanName), stored, ext);
        } finally {
            if (staged.exists()) staged.delete();
        }
    }

    public List<Book> list() {
        final File[] files = root.listFiles();
        if (files == null) return Collections.emptyList();
        final List<Book> books = new ArrayList<>();
        for (final File file : files) {
            final String name = file.getName();
            final int dot = name.lastIndexOf('.');
            if (!file.isFile() || dot != 64 || !name.substring(0, 64).matches("[0-9a-f]{64}")) {
                continue;
            }
            final String ext = name.substring(dot + 1);
            if (!KnowledgeBookText.supported(ext)) continue;
            books.add(new Book(readName(new File(root, name + ".name"), name), file, ext));
        }
        books.sort(Comparator.comparing(book -> book.title.toLowerCase(Locale.ROOT)));
        return books;
    }

    /** Revalidate the imported original before presenting or exporting evidence. */
    public void verify(final Book book) throws IOException {
        if (book == null || !book.file.isFile()
                || !root.getCanonicalFile().equals(book.file.getCanonicalFile().getParentFile())) {
            throw new IOException("Book is outside the private library");
        }
        final String name = book.file.getName();
        if (!name.matches("[0-9a-f]{64}\\.(epub|fb2|docx|txt|md|markdown|pdf|xhtml)")
                || !name.endsWith("." + book.extension)
                || book.file.length() > KnowledgeBookText.MAX_SOURCE_BYTES) {
            throw new IOException("Invalid stored book identity");
        }
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException missing) { throw new IOException(missing); }
        long readTotal = 0;
        try (InputStream input = new FileInputStream(book.file)) {
            final byte[] bytes = new byte[8192];
            int read;
            while ((read = input.read(bytes)) != -1) {
                if (Thread.currentThread().isInterrupted()
                        || readTotal > KnowledgeBookText.MAX_SOURCE_BYTES - read) {
                    throw new IOException("Book hash validation cancelled or oversized");
                }
                digest.update(bytes, 0, read);
                readTotal += read;
            }
        }
        final StringBuilder hex = new StringBuilder(64);
        for (final byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        if (!name.substring(0, 64).equals(hex.toString())) {
            throw new IOException("Imported book changed or was damaged; reimport it");
        }
    }

    public void remove(final Book book) throws IOException {
        if (book == null || !listContains(book.file.getName())) throw new IOException("Invalid book");
        if (!book.file.delete()) throw new IOException("Cannot remove book");
        final File title = new File(root, book.file.getName() + ".name");
        if (title.exists() && !title.delete()) throw new IOException("Cannot remove book title");
    }

    private boolean listContains(final String filename) {
        for (final Book current : list()) if (current.file.getName().equals(filename)) return true;
        return false;
    }

    private static String readName(final File file, final String fallback) {
        if (!file.isFile() || file.length() > 1024) return fallback;
        final byte[] raw = new byte[(int) file.length()];
        try (InputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < raw.length) {
                final int n = in.read(raw, offset, raw.length - offset);
                if (n < 0) return fallback;
                offset += n;
            }
            return displayName(new String(raw, StandardCharsets.UTF_8));
        } catch (IOException invalid) { return fallback; }
    }

    private static String displayName(final String input) {
        final StringBuilder clean = new StringBuilder();
        for (int i = 0; i < input.length() && clean.length() < 200; i++) {
            final char c = input.charAt(i);
            // Don't let untrusted SAF filenames spoof paths, controls or RTL UI.
            if (c == '/' || c == '\\' || Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT) clean.append('_');
            else clean.append(c);
        }
        return clean.length() == 0 ? "Книга" : clean.toString();
    }
}
