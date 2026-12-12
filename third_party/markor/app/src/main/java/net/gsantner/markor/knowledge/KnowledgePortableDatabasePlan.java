/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Diagnostic only. A plausible SQLite header is NOT a consistent snapshot.
 * No SQL is executed, no staged or live database is opened by SQLite. */
final class KnowledgePortableDatabasePlan {
    enum Header { OTHER, JOURNAL, MALFORMED, ROLLBACK_MODE, WAL_MODE }
    enum Status { DERIVED, ORPHAN_SIDECARS, RECOVERY_REQUIRED, UNKNOWN_FORMAT, OFFLINE_CHECK_REQUIRED }

    static final class Family {
        final String base;
        final List<String> paths;
        final Status status;
        Family(String base, List<String> paths, Status status) {
            this.base = base;
            final List<String> sorted = new ArrayList<>(paths);
            Collections.sort(sorted);
            this.paths = Collections.unmodifiableList(sorted);
            this.status = status;
        }
    }

    final List<Family> families;
    final int derived, orphan, recovery, unknown, offlineCheck;

    private KnowledgePortableDatabasePlan(List<Family> families) {
        this.families = Collections.unmodifiableList(new ArrayList<>(families));
        int d = 0, o = 0, r = 0, u = 0, c = 0;
        for (Family family : families) {
            switch (family.status) {
                case DERIVED: d++; break;
                case ORPHAN_SIDECARS: o++; break;
                case RECOVERY_REQUIRED: r++; break;
                case UNKNOWN_FORMAT: u++; break;
                case OFFLINE_CHECK_REQUIRED: c++; break;
            }
        }
        derived = d; orphan = o; recovery = r; unknown = u; offlineCheck = c;
    }

    private static String base(String path) {
        final String lower = path.toLowerCase(Locale.ROOT);
        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) {
            if (lower.endsWith(suffix)) return path.substring(0, path.length() - suffix.length());
        }
        return path;
    }

    static Set<String> sidecarBases(KnowledgeMigrationPackage.Verified verified) {
        final Set<String> result = new HashSet<>();
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            if (!KnowledgePortableRestorePolicy.deferredDatabase(entry.path)) continue;
            final String base = base(entry.path);
            if (!base.equals(entry.path)) result.add(base);
        }
        return result;
    }

    static Header header(File file, long length) throws IOException {
        final byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
        final byte[] bytes = new byte[100];
        if (length < 8) return Header.OTHER;
        int n = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            while (n < bytes.length) {
                final int count = in.read(bytes, n, bytes.length - n);
                if (count < 0) break;
                n += count;
            }
        }
        if (n != Math.min(length, bytes.length)) throw new IOException("Staged database header changed");
        if (KnowledgePortableRestorePolicy.sqliteJournalHeader(bytes, n)) return Header.JOURNAL;
        if (n < magic.length) return Header.OTHER;
        for (int k = 0; k < magic.length; k++) if (bytes[k] != magic[k]) return Header.OTHER;
        if (n < bytes.length) return Header.MALFORMED;
        int page = ((bytes[16] & 255) << 8) | (bytes[17] & 255);
        if (page == 1) page = 65536;
        if (page < 512 || page > 65536 || (page & (page - 1)) != 0
                || length < page || length % page != 0
                || (bytes[18] != 1 && bytes[18] != 2) || (bytes[19] != 1 && bytes[19] != 2)) {
            return Header.MALFORMED;
        }
        return bytes[18] == 2 || bytes[19] == 2 ? Header.WAL_MODE : Header.ROLLBACK_MODE;
    }

    static KnowledgePortableDatabasePlan inspect(List<KnowledgePortablePrivatePlan.Item> items) {
        final Map<String, List<KnowledgePortablePrivatePlan.Item>> grouped = new TreeMap<>();
        for (KnowledgePortablePrivatePlan.Item item : items) {
            if (item.databaseDeferred) grouped.computeIfAbsent(base(item.entry.path), ignored -> new ArrayList<>()).add(item);
        }
        final List<Family> result = new ArrayList<>();
        for (Map.Entry<String, List<KnowledgePortablePrivatePlan.Item>> e : grouped.entrySet()) {
            final String path = e.getKey();
            KnowledgePortablePrivatePlan.Item main = null;
            final List<String> paths = new ArrayList<>();
            for (KnowledgePortablePrivatePlan.Item item : e.getValue()) {
                paths.add(item.entry.path);
                if (path.equals(item.entry.path)) main = item;
            }
            final Status status;
            if ("nobackup/knowledge_index_v1.sqlite".equals(path)) status = Status.DERIVED;
            else if (main == null || main.databaseHeader == Header.JOURNAL) status = Status.ORPHAN_SIDECARS;
            else if (paths.size() > 1 || main.databaseHeader == Header.WAL_MODE) status = Status.RECOVERY_REQUIRED;
            else if (main.databaseHeader != Header.ROLLBACK_MODE) status = Status.UNKNOWN_FORMAT;
            else status = Status.OFFLINE_CHECK_REQUIRED;
            result.add(new Family(path, paths, status));
        }
        return new KnowledgePortableDatabasePlan(result);
    }

    void requireUnchanged(KnowledgePortableDatabasePlan current) throws IOException {
        if (current == null || families.size() != current.families.size()) throw new IOException("Database plan changed");
        for (int k = 0; k < families.size(); k++) {
            final Family a = families.get(k), b = current.families.get(k);
            if (!a.base.equals(b.base) || !a.paths.equals(b.paths) || a.status != b.status) {
                throw new IOException("Database plan changed");
            }
        }
    }
}
