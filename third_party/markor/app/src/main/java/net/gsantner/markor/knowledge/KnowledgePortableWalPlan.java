/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Conservative WAL preflight, not a recovery or installation permission.
 * Format: https://sqlite.org/fileformat2.html#walformat */
final class KnowledgePortableWalPlan {
    private static final long MASK = 0xffffffffL;
    static final class Result {
        final long frames, committedPages;
        final int pageSize;
        Result(long frames, long committedPages, int pageSize) {
            this.frames = frames;
            this.committedPages = committedPages;
            this.pageSize = pageSize;
        }
    }
    private KnowledgePortableWalPlan() { }

    static Result inspect(KnowledgeMigrationPackage.Verified verified,
            KnowledgePortableDatabasePlan.Family family, KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        guard(access);
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)
                || family == null || family.status != KnowledgePortableDatabasePlan.Status.RECOVERY_REQUIRED
                || !KnowledgeMigrationPackage.validPath(family.base)) throw new IOException("WAL family required");
        KnowledgeMigrationPackage.Entry main = null, wal = null, shm = null;
        final List<String> paths = new ArrayList<>();
        long size = 0;
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            guard(access);
            final String lower = entry.path.toLowerCase(Locale.ROOT);
            final String base = family.base.toLowerCase(Locale.ROOT);
            if (!(lower.equals(base) || lower.equals(base + "-wal") || lower.equals(base + "-shm")
                    || lower.equals(base + "-journal"))) continue;
            if (entry.path.equals(family.base) && main == null) main = entry;
            else if (entry.path.equals(family.base + "-wal") && wal == null) wal = entry;
            else if (entry.path.equals(family.base + "-shm") && shm == null) shm = entry;
            else throw new IOException("Ambiguous WAL family or rollback journal");
            if (entry.bytes < 0 || entry.bytes > KnowledgePortableDatabaseOffline.MAX_BYTES - size)
                throw new IOException("WAL family size limit");
            size += entry.bytes;
            paths.add(entry.path);
        }
        Collections.sort(paths);
        if (main == null || wal == null || !paths.equals(family.paths)) throw new IOException("Incomplete WAL family");
        final File db = verified.stagedFile(main), log = verified.stagedFile(wal);
        if (!KnowledgePortableNotebookPlan.matches(db, main, access)
                || !KnowledgePortableNotebookPlan.matches(log, wal, access)
                || (shm != null && !KnowledgePortableNotebookPlan.matches(verified.stagedFile(shm), shm, access))
                || KnowledgePortableDatabasePlan.header(db, main.bytes) != KnowledgePortableDatabasePlan.Header.WAL_MODE)
            throw new IOException("WAL payload changed or incompatible");
        final int page;
        try (DataInputStream input = new DataInputStream(new FileInputStream(db))) {
            final byte[] header = new byte[20];
            input.readFully(header);
            final int encoded = ((header[16] & 255) << 8) | (header[17] & 255);
            page = encoded == 1 ? 65536 : encoded;
            if (header[18] != 2 || header[19] != 2) throw new IOException("Mixed database journal modes");
        }
        final Result result = scan(log, wal.bytes, page, access);
        if (!KnowledgePortableNotebookPlan.matches(db, main, access)
                || !KnowledgePortableNotebookPlan.matches(log, wal, access)
                || (shm != null && !KnowledgePortableNotebookPlan.matches(verified.stagedFile(shm), shm, access)))
            throw new IOException("WAL family changed");
        guard(access);
        return result;
    }

    static Result scan(File file, long length, int page, KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        guard(access);
        if (page < 512 || page > 65536 || (page & (page - 1)) != 0
                || length < 32L + 24 + page || length > KnowledgePortableDatabaseOffline.MAX_BYTES
                || (length - 32) % (24 + page) != 0 || !file.isFile()
                || !file.equals(file.getCanonicalFile()) || file.length() != length)
            throw new IOException("Invalid WAL dimensions");
        final long frames = (length - 32) / (24 + page);
        final byte[] header = new byte[32], frame = new byte[24], data = new byte[page];
        final long[] sums = new long[2];
        long pages = 0;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(header);
            final long magic = word(header, 0, false);
            if ((magic != 0x377f0682L && magic != 0x377f0683L)
                    || word(header, 4, false) != 3007000 || word(header, 8, false) != page)
                throw new IOException("Invalid WAL header");
            final boolean little = magic == 0x377f0682L;
            checksum(header, 24, little, sums);
            requireChecksum(header, 24, sums);
            for (long i = 0; i < frames; i++) {
                guard(access);
                in.readFully(frame);
                in.readFully(data);
                final long number = word(frame, 0, false);
                pages = word(frame, 4, false);
                if (number == 0 || number > KnowledgePortableDatabaseOffline.MAX_BYTES / page
                        || pages > KnowledgePortableDatabaseOffline.MAX_BYTES / page
                        || word(frame, 8, false) != word(header, 16, false)
                        || word(frame, 12, false) != word(header, 20, false))
                    throw new IOException("Invalid WAL frame");
                checksum(frame, 8, little, sums);
                checksum(data, page, little, sums);
                requireChecksum(frame, 16, sums);
            }
            // Refuse uncommitted/torn/reused tails rather than guessing a prefix.
            if (pages == 0 || in.read() != -1) throw new IOException("WAL does not end at a commit");
        }
        guard(access);
        if (file.length() != length) throw new IOException("WAL length changed");
        return new Result(frames, pages, page);
    }

    private static long word(byte[] bytes, int offset, boolean little) {
        long value = 0;
        for (int i = 0; i < 4; i++) value = (value << 8) | (bytes[offset + (little ? 3 - i : i)] & 255);
        return value;
    }

    private static void checksum(byte[] bytes, int length, boolean little, long[] sums) {
        for (int i = 0; i < length; i += 8) {
            sums[0] = (sums[0] + word(bytes, i, little) + sums[1]) & MASK;
            sums[1] = (sums[1] + word(bytes, i + 4, little) + sums[0]) & MASK;
        }
    }

    private static void requireChecksum(byte[] bytes, int offset, long[] sums) throws IOException {
        if (word(bytes, offset, false) != sums[0] || word(bytes, offset + 4, false) != sums[1])
            throw new IOException("WAL checksum mismatch");
    }

    private static void guard(KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed())
            throw new IOException("WAL diagnostic cancelled");
    }
}
