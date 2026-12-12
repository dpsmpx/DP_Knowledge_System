/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * A completely disposable, local-only SQLite FTS4 projection of a Markdown vault.
 *
 * The database lives in noBackupFilesDir: neither Android cloud backup nor
 * Git can accidentally treat this derived index as an authoritative vault.
 * Sync commits atomically, and cancellation rolls back the complete batch.
 */
public final class KnowledgeLocalIndex {
    public static final int MAX_INDEX_BYTES_PER_NOTE = 2_000_000;
    private static final String DB_NAME = "knowledge_index_v1.sqlite";
    private static final int SCHEMA_VERSION = 5;
    private static final int RECONCILE_PAGE_SIZE = 256;
    private static final int MAX_SEMANTIC_CANDIDATES = 45_000;

    public interface Progress {
        void onProgress(int processed, int total);
    }

    public static final class Hit {
        public final String relativePath;
        public final String title;
        /** False for a preserved row not seen in the most recent partial scan. */
        public final boolean confirmedInLastScan;
        /** Indexed file identity for LLM evidence; -1 for ordinary browsing hits. */
        public final long modifiedAtMillis;
        public final long sizeBytes;

        private Hit(final String relativePath, final String title, final boolean confirmed) {
            this(relativePath, title, confirmed, -1, -1);
        }

        private Hit(final String relativePath, final String title, final boolean confirmed,
                    final long modified, final long size) {
            this.relativePath = relativePath;
            this.title = title;
            confirmedInLastScan = confirmed;
            modifiedAtMillis = modified;
            sizeBytes = size;
        }
    }

    /** Stable, bounded search page. A total does not imply source freshness. */
    public static final class SearchPage {
        public final List<Hit> hits;
        public final int total;
        public final int offset;
        public final int nextOffset;

        SearchPage(final List<Hit> hits, final int total, final int offset,
                   final int nextOffset) {
            this.hits = Collections.unmodifiableList(new ArrayList<>(hits));
            this.total = total;
            this.offset = offset;
            this.nextOffset = nextOffset;
        }
    }

    public static final class SyncResult {
        public final int indexed;
        public final int reused;
        public final int oversized;
        public final int removed;
        public final boolean keptMissingEntries;
        public final int unverified;

        private SyncResult(final int indexed, final int reused, final int oversized,
                           final int removed, final boolean keptMissingEntries,
                           final int unverified) {
            this.indexed = indexed;
            this.reused = reused;
            this.oversized = oversized;
            this.removed = removed;
            this.keptMissingEntries = keptMissingEntries;
            this.unverified = unverified;
        }
    }

    public static final class SemanticHit {
        public final String relativePath;
        public final String title;
        public final int excerptStart;
        public final int excerptLength;
        public final double score;
        public final long modifiedAtMillis;
        public final long sizeBytes;

        SemanticHit(final String path, final String displayTitle, final int offset,
                            final int length, final double similarity,
                            final long modified, final long size) {
            relativePath = path;
            title = displayTitle;
            excerptStart = offset;
            excerptLength = length;
            score = similarity;
            modifiedAtMillis = modified;
            sizeBytes = size;
        }
    }

    /** Read-only, count-only diagnostics; no source paths or private note text. */
    public static final class IndexHealth {
        public final String quickCheck;
        public final String notesQuickCheck;
        public final String ftsQuickCheck;
        /** Read-only per-table checks, excluding the FTS4 virtual-table xIntegrity hook. */
        public final String baseTablesQuickCheck;
        public final String ftsStorageQuickCheck;
        public final String sqliteVersion;
        public final int sources;
        public final int textRows;
        public final int missingTextRows;
        public final int orphanTextRows;
        public final int links;
        public final int embeddedNotes;
        public final int embeddedChunks;
        public final int lshRows;
        public final int incompleteEmbeddings;
        public final int truncatedEmbeddings;
        public final int orphanEmbeddingNotes;
        public final int orphanChunks;
        public final int orphanLsh;
        public final int unverifiedSources;
        public final int scannedBodyRows;
        public final int scannedFilenameOnlyRows;
        public final int scannedMissingFts;
        public final int vectorComplete;
        public final int vectorTruncated;
        public final int vectorIncomplete;
        public final int vectorNotCurrent;
        public final long lastScanMillis;
        public final int lastScanCount;
        public final boolean lastScanIncomplete;
        public final int unreadableDirectories;

        public final int[] configuredModelCoverage;

        private IndexHealth(final SQLiteDatabase db, final String modelKey) {
            try (Cursor version = db.rawQuery("SELECT sqlite_version()", null)) {
                sqliteVersion = version.moveToFirst() ? version.getString(0) : "unknown";
            }
            String check = "unknown";
            try (Cursor c = db.rawQuery("PRAGMA quick_check(1)", null)) {
                if (c.moveToFirst()) {
                    check = c.getString(0);
                }
            }
            quickCheck = check == null ? "unknown" : check;
            // Table-scoped PRAGMAs are diagnostics only. A non-ok result on
            // the complete database does not tell us whether ordinary B-tree
            // pages or the FTS4 virtual table caused it. These hard-coded
            // names never come from the user's vault; no data is modified.
            // SQLite 3.44.0 introduced virtual-table xIntegrity, whose FTS
            // read-only check was fixed upstream in 3.45.1. Probe ordinary
            // B-trees separately if the global check fails, without opening
            // the user's index read/write or declaring the FTS index healthy.
            baseTablesQuickCheck = "ok".equals(quickCheck) ? "not-needed"
                    : readOnlyBtreeCheck(db, new String[]{"sqlite_schema", "meta", "notes",
                            "links", "embedding_notes", "embedding_chunks", "embedding_lsh"});
            ftsStorageQuickCheck = "ok".equals(quickCheck) ? "not-needed"
                    : readOnlyBtreeCheck(db, new String[]{"documents_fts_content",
                            "documents_fts_segments", "documents_fts_segdir",
                            "documents_fts_docsize", "documents_fts_stat"});
            notesQuickCheck = scopedQuickCheck(db, "PRAGMA quick_check(notes)");
            ftsQuickCheck = scopedQuickCheck(db, "PRAGMA quick_check(documents_fts)");
            sources = count(db, "SELECT COUNT(*) FROM notes");
            final String lastGeneration = getMeta(db, "last_scan_generation");
            if (lastGeneration == null) {
                unverifiedSources = sources;
            } else {
                try (Cursor c = db.rawQuery(
                        "SELECT COUNT(*) FROM notes WHERE generation<>?",
                        new String[]{lastGeneration})) {
                    unverifiedSources = c.moveToFirst() ? c.getInt(0) : sources;
                }
            }
            // Last committed scan coverage, not live verification. Old
            // generations retained by a partial scan cannot inflate it.
            try (Cursor c = db.rawQuery(
                    "SELECT COUNT(CASE WHEN f.docid IS NOT NULL AND n.oversized=0 THEN 1 END), "
                    + "COUNT(CASE WHEN f.docid IS NOT NULL AND n.oversized<>0 THEN 1 END), "
                    + "COUNT(CASE WHEN f.docid IS NULL THEN 1 END) "
                    + "FROM notes n LEFT JOIN documents_fts f ON f.docid=n.id WHERE n.generation=?",
                    new String[]{lastGeneration == null ? "" : lastGeneration})) {
                if (lastGeneration != null && c.moveToFirst()) {
                    scannedBodyRows = c.getInt(0);
                    scannedFilenameOnlyRows = c.getInt(1);
                    scannedMissingFts = c.getInt(2);
                } else {
                    scannedBodyRows = 0;
                    scannedFilenameOnlyRows = 0;
                    scannedMissingFts = 0;
                }
            }
            final int[] allCoverage = vectorCoverage(db, lastGeneration, scannedBodyRows, null);
            vectorComplete = allCoverage[0];
            vectorTruncated = allCoverage[1];
            vectorIncomplete = allCoverage[2];
            vectorNotCurrent = allCoverage[3];
            configuredModelCoverage = modelKey == null ? null
                    : vectorCoverage(db, lastGeneration, scannedBodyRows, modelKey);
            textRows = count(db, "SELECT COUNT(*) FROM documents_fts");
            missingTextRows = count(db, "SELECT COUNT(*) FROM notes n "
                    + "LEFT JOIN documents_fts f ON f.docid=n.id WHERE f.docid IS NULL");
            orphanTextRows = count(db, "SELECT COUNT(*) FROM documents_fts f "
                    + "LEFT JOIN notes n ON n.id=f.docid WHERE n.id IS NULL");
            links = count(db, "SELECT COUNT(*) FROM links");
            embeddedNotes = count(db, "SELECT COUNT(*) FROM embedding_notes");
            embeddedChunks = count(db, "SELECT COUNT(*) FROM embedding_chunks");
            lshRows = count(db, "SELECT COUNT(*) FROM embedding_lsh");
            incompleteEmbeddings = count(db, "SELECT COUNT(*) FROM embedding_notes "
                    + "WHERE completed<chunks");
            truncatedEmbeddings = count(db, "SELECT COUNT(*) FROM embedding_notes "
                    + "WHERE truncated<>0");
            orphanEmbeddingNotes = count(db, "SELECT COUNT(*) FROM embedding_notes e "
                    + "LEFT JOIN notes n ON n.path=e.path WHERE n.path IS NULL "
                    + "OR n.modified<>e.modified OR n.size<>e.size");
            orphanChunks = count(db, "SELECT COUNT(*) FROM embedding_chunks v "
                    + "LEFT JOIN embedding_notes e ON e.path=v.path WHERE e.path IS NULL "
                    + "OR v.chunk>=e.completed");
            orphanLsh = count(db, "SELECT COUNT(*) FROM embedding_lsh l "
                    + "LEFT JOIN embedding_chunks v ON v.path=l.path AND v.chunk=l.chunk "
                    + "WHERE v.path IS NULL");
            lastScanMillis = parseLong(getMeta(db, "last_scan_ms"));
            lastScanCount = (int) parseLong(getMeta(db, "last_scan_count"));
            lastScanIncomplete = "1".equals(getMeta(db, "last_scan_incomplete"));
            unreadableDirectories = (int) parseLong(getMeta(db, "last_scan_unreadable"));
        }

        // Counts metadata only, preserving the full body-index denominator.
        private static int[] vectorCoverage(final SQLiteDatabase db, final String lastGeneration,
                                            final int bodyRows, final String modelKey) {
            if (lastGeneration == null || db.getVersion() < SCHEMA_VERSION) {
                return new int[]{0, 0, 0, bodyRows};
            }
            final String maxChunks = Integer.toString(KnowledgeEmbeddingChunks.MAX_CHUNKS_PER_NOTE);
            final String version = Integer.toString(KnowledgeEmbeddingChunks.CHUNKER_VERSION);
            final String[] args = modelKey == null
                    ? new String[]{maxChunks, version, lastGeneration}
                    : new String[]{maxChunks, version, modelKey, lastGeneration};
            try (Cursor c = db.rawQuery(
                    "SELECT COUNT(CASE WHEN coverage=1 THEN 1 END), "
                    + "COUNT(CASE WHEN coverage=2 THEN 1 END), "
                    + "COUNT(CASE WHEN coverage=3 THEN 1 END), "
                    + "COUNT(CASE WHEN coverage=0 THEN 1 END) FROM ("
                    + "SELECT CASE WHEN e.path IS NULL OR e.completed<0 "
                    + "OR e.completed>e.chunks OR e.chunks<1 OR e.chunks>? "
                    + "OR e.truncated NOT IN (0,1) "
                    + "OR (e.completed>0 AND e.dimension<=0) THEN 0 "
                    + "WHEN e.completed<e.chunks THEN 3 WHEN e.truncated=1 THEN 2 "
                    + "ELSE 1 END AS coverage FROM notes n "
                    + "JOIN documents_fts f ON f.docid=n.id LEFT JOIN embedding_notes e "
                    + "ON e.path=n.path AND e.modified=n.modified AND e.size=n.size "
                    + "AND length(n.raw_sha256)=32 AND n.raw_sha256=e.source_sha256 "
                    + "AND e.chunker_version=?"
                    + (modelKey == null ? "" : " AND e.model_key=?")
                    + " WHERE n.generation=? AND n.oversized=0)",
                    args)) {
                if (!c.moveToFirst()) {
                    throw new IllegalStateException("Missing vector coverage aggregate");
                }
                return new int[]{c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3)};
            }
        }

        /** Fixed names only: no source paths, dynamic identifiers or private text in SQL. */
        private static String readOnlyBtreeCheck(final SQLiteDatabase db,
                                                 final String[] tables) {
            try {
                for (final String table : tables) {
                    if (!"sqlite_schema".equals(table)) {
                        try (Cursor exists = db.rawQuery("SELECT 1 FROM sqlite_master "
                                + "WHERE type='table' AND name=? LIMIT 1",
                                new String[]{table})) {
                            if (!exists.moveToFirst()) {
                                return "missing-table";
                            }
                        }
                    }
                    try (Cursor check = db.rawQuery("PRAGMA quick_check(\"" + table + "\")", null)) {
                        if (!check.moveToFirst() || !"ok".equals(check.getString(0))
                                || check.moveToNext()) {
                            return "not-ok";
                        }
                    }
                }
                return "ok";
            } catch (RuntimeException unavailable) {
                // Unsupported table-scoped PRAGMA is inconclusive, not PASS.
                return "unavailable";
            }
        }

        private static String scopedQuickCheck(final SQLiteDatabase db, final String query) {
            try (Cursor cursor = db.rawQuery(query, null)) {
                final String result = cursor.moveToFirst() ? cursor.getString(0) : null;
                return result == null ? "unknown" : result;
            } catch (SQLiteException unsupportedOrFailed) {
                // Older/system SQLite may not support table-scoped quick_check.
                // Never promote this optional probe to a healthy verdict.
                return "unavailable";
            }
        }

        public boolean isHealthy() {
            return "ok".equals(quickCheck) && isStructurallyHealthy();
        }

        /** Independent relationships, without trusting the SQLite PRAGMA result. */
        public boolean isStructurallyHealthy() {
            return sources == textRows
                    && missingTextRows == 0 && orphanTextRows == 0
                    && orphanEmbeddingNotes == 0 && orphanChunks == 0 && orphanLsh == 0
                    && lshRows == (long) embeddedChunks * KnowledgeEmbeddingLsh.TABLES;
        }
    }

    private final File databaseFile;
    private final boolean syntheticDatabase;

    public KnowledgeLocalIndex(final Context context) {
        databaseFile = new File(context.getApplicationContext().getNoBackupFilesDir(), DB_NAME);
        syntheticDatabase = false;
    }

    /** Isolated synthetic QA index. Never point this constructor at a real vault index. */
    KnowledgeLocalIndex(final File syntheticDatabaseFile) {
        databaseFile = syntheticDatabaseFile;
        syntheticDatabase = true;
    }

    /** Does not create or open the user's derived index. */
    public boolean hasDerivedIndex() {
        return databaseFile.isFile();
    }

    public synchronized SyncResult synchronize(final File root,
                                                final KnowledgeVaultScanner.Snapshot snapshot,
                                                final KnowledgeVaultScanner.Cancellation cancellation)
            throws IOException {
        return synchronize(root, snapshot, cancellation, null);
    }

    public synchronized SyncResult synchronize(final File root,
                                                final KnowledgeVaultScanner.Snapshot snapshot,
                                                final KnowledgeVaultScanner.Cancellation cancellation,
                                                final Progress progress)
            throws IOException {
        final String canonicalRoot = root.getCanonicalPath();
        if (!snapshot.belongsToCanonicalRoot(canonicalRoot) || !root.isDirectory()) {
            throw new IOException("Notebook changed during indexing; retry scan");
        }
        final String generation = UUID.randomUUID().toString();
        final SQLiteDatabase db = open();
        int indexed = 0;
        int reused = 0;
        int oversized = 0;
        int removed = 0;
        int unverified = 0;
        db.beginTransaction();
        try (SQLiteStatement markCurrent = db.compileStatement(
                     "UPDATE notes SET generation=? WHERE id=?");
             SQLiteStatement insertLink = db.compileStatement(
                     "INSERT OR IGNORE INTO links(source_path, target_key) VALUES(?,?)")) {
            // Both statements belong to this transaction only. Rebinding the
            // varying parameters avoids a fresh statement/argument array per row.
            markCurrent.bindString(1, generation);
            final String previousRoot = getMeta(db, "root");
            if (previousRoot != null && !previousRoot.equals(canonicalRoot)) {
                // The old derived projection belongs to another user-selected vault.
                db.execSQL("DELETE FROM embedding_lsh");
                db.execSQL("DELETE FROM embedding_chunks");
                db.execSQL("DELETE FROM embedding_notes");
                db.execSQL("DELETE FROM links");
                db.execSQL("DELETE FROM documents_fts");
                db.execSQL("DELETE FROM notes");
            }
            setMeta(db, "root", canonicalRoot);

            int processed = 0;
            for (final KnowledgeVaultScanner.Note note : snapshot.notes) {
                checkCancelled(cancellation);
                checkNoteUnchanged(note);
                processed++;
                if (progress != null && (processed % 512 == 0
                        || processed == snapshot.notes.size())) {
                    progress.onProgress(processed, snapshot.notes.size());
                    checkNoteUnchanged(note);
                }
                final long existingId;
                final long existingModified;
                final long existingSize;
                final byte[] existingRawSha256;
                try (Cursor c = db.rawQuery(
                        "SELECT id, modified, size, raw_sha256 FROM notes WHERE path=?",
                        new String[]{note.relativePath})) {
                    if (c.moveToFirst()) {
                        existingId = c.getLong(0);
                        existingModified = c.getLong(1);
                        existingSize = c.getLong(2);
                        existingRawSha256 = c.getBlob(3);
                    } else {
                        existingId = -1;
                        existingModified = -1;
                        existingSize = -1;
                        existingRawSha256 = null;
                    }
                }
                byte[] bounded = null;
                if (existingId >= 0 && existingModified == note.modifiedAtMillis
                        && existingSize == note.sizeBytes) {
                    if ((existingRawSha256 != null && existingRawSha256.length == 32)
                            || note.sizeBytes > MAX_INDEX_BYTES_PER_NOTE) {
                        checkNoteUnchanged(note);
                        markCurrent.bindLong(2, existingId);
                        markCurrent.executeUpdateDelete();
                        reused++;
                        // Coverage counts all current scan entries, not only
                        // newly indexed rows. An unchanged title-only note
                        // still has no indexed body after incremental sync.
                        if (note.sizeBytes > MAX_INDEX_BYTES_PER_NOTE) {
                            oversized++;
                        }
                        continue;
                    }
                    // Schema v3 contains decoded FTS text but no original-byte seal.
                    // Backfill only when the current source still decodes to the
                    // indexed body. Preserve expensive embeddings for that case.
                    bounded = KnowledgeBoundedFileReader.read(note.file, note.sizeBytes,
                            MAX_INDEX_BYTES_PER_NOTE, cancellation == null ? null : cancellation::isCancelled);
                    checkNoteUnchanged(note);
                    if (bounded != null && matchesStoredBody(db, existingId,
                            new String(bounded, StandardCharsets.UTF_8))) {
                        db.execSQL("UPDATE notes SET generation=?, raw_sha256=? WHERE id=?",
                                new Object[]{generation, KnowledgeLlmEvidence.rawSha256(bounded),
                                        existingId});
                        reused++;
                        continue;
                    }
                }

                // Only known oversized files are indexed by filename. A
                // size change during a bounded read aborts this transaction.
                if (bounded == null && note.sizeBytes <= MAX_INDEX_BYTES_PER_NOTE) {
                    bounded = KnowledgeBoundedFileReader.read(note.file, note.sizeBytes,
                            MAX_INDEX_BYTES_PER_NOTE, cancellation == null ? null : cancellation::isCancelled);
                }
                checkNoteUnchanged(note);
                final boolean tooLarge = bounded == null;
                final String text = tooLarge ? "" : new String(bounded, StandardCharsets.UTF_8);
                final KnowledgeMarkdownMetadata.Parsed parsed =
                        KnowledgeMarkdownMetadata.parse(note.relativePath, text,
                                () -> Thread.currentThread().isInterrupted()
                                        || (cancellation != null && cancellation.isCancelled()));
                final String title = tooLarge
                        ? KnowledgeMarkdownMetadata.filenameTitle(note.relativePath) : parsed.title;
                final ContentValues values = new ContentValues();
                values.put("path", note.relativePath);
                values.put("modified", note.modifiedAtMillis);
                values.put("size", note.sizeBytes);
                values.put("title", title);
                values.put("oversized", tooLarge ? 1 : 0);
                values.put("generation", generation);
                values.put("raw_sha256", tooLarge ? null : KnowledgeLlmEvidence.rawSha256(bounded));
                final long rowId;
                if (existingId < 0) {
                    rowId = db.insertOrThrow("notes", null, values);
                } else {
                    rowId = existingId;
                    db.update("notes", values, "id=?", new String[]{Long.toString(rowId)});
                    db.delete("embedding_lsh", "path=?", new String[]{note.relativePath});
                    db.delete("embedding_chunks", "path=?", new String[]{note.relativePath});
                    db.delete("embedding_notes", "path=?", new String[]{note.relativePath});
                    db.execSQL("DELETE FROM documents_fts WHERE docid=?", new Object[]{rowId});
                    db.delete("links", "source_path=?", new String[]{note.relativePath});
                }
                db.execSQL("INSERT INTO documents_fts(docid, path, title, body) VALUES(?,?,?,?)",
                        new Object[]{rowId, note.relativePath, title, text});
                int insertedLinks = 0;
                if (!parsed.possibleLinks.isEmpty()) insertLink.bindString(1, note.relativePath);
                for (final String link : parsed.possibleLinks) {
                    if (insertedLinks > 0 && (insertedLinks & 63) == 0) {
                        checkCancelled(cancellation);
                    }
                    insertLink.bindString(2, link);
                    insertLink.executeInsert();
                    insertedLinks++;
                }
                insertLink.clearBindings();
                indexed++;
                if (tooLarge) {
                    oversized++;
                }
            }

            // A partial scan is never evidence that previously indexed notes
            // were deleted. Only reconcile removals after a complete traversal.
            final boolean incomplete = snapshot.truncated || snapshot.unreadableDirectories > 0;
            if (!incomplete) {
                removed = removeStaleRows(db, generation, cancellation);
            } else {
                // Retain unseen rows for eventual recovery, but never promote
                // them as freshly confirmed sources or backlinks/evidence.
                try (Cursor c = db.rawQuery(
                        "SELECT COUNT(*) FROM notes WHERE generation<>?",
                        new String[]{generation})) {
                    unverified = c.moveToFirst() ? c.getInt(0) : 0;
                }
            }
            checkCancelled(cancellation);
            // These markers share the index transaction: a killed process can
            // never claim a partially indexed scan completed successfully.
            setMeta(db, "last_scan_ms", Long.toString(System.currentTimeMillis()));
            setMeta(db, "last_scan_count", Integer.toString(snapshot.notes.size()));
            setMeta(db, "last_scan_generation", generation);
            setMeta(db, "last_scan_incomplete", incomplete ? "1" : "0");
            setMeta(db, "last_scan_truncated", snapshot.truncated ? "1" : "0");
            setMeta(db, "last_scan_unreadable", Integer.toString(snapshot.unreadableDirectories));
            checkCancelled(cancellation);
            db.setTransactionSuccessful();
            return new SyncResult(indexed, reused, oversized, removed, incomplete, unverified);
        } finally {
            db.endTransaction();
            db.close();
        }
    }

    /** Keyset pages bound Java-side memory and SQLite bind variables.
     * The caller owns the one sync transaction.
     */
    private static int removeStaleRows(final SQLiteDatabase db, final String generation,
                                       final KnowledgeVaultScanner.Cancellation cancellation)
            throws InterruptedIOException {
        final String[] ids = new String[RECONCILE_PAGE_SIZE];
        final String[] paths = new String[RECONCILE_PAGE_SIZE];
        // notes.id is an AUTOINCREMENT primary key; generated IDs are positive.
        long lastId = 0;
        int removed = 0;
        while (true) {
            checkCancelled(cancellation);
            int size = 0;
            try (Cursor c = db.rawQuery(
                    "SELECT id, path FROM notes WHERE generation<>? AND id>? ORDER BY id LIMIT ?",
                    new String[]{generation, Long.toString(lastId),
                            Integer.toString(RECONCILE_PAGE_SIZE)})) {
                while (c.moveToNext()) {
                    checkCancelled(cancellation);
                    lastId = c.getLong(0);
                    ids[size] = Long.toString(lastId);
                    paths[size] = c.getString(1);
                    size++;
                }
            }
            if (size == 0) return removed;
            // Keep at most 256 bind variables per statement, below SQLite's
            // older 999-variable limit. The cursor is closed before mutation.
            final StringBuilder clause = new StringBuilder(" IN (");
            for (int i = 0; i < size; i++) {
                if (i > 0) clause.append(',');
                clause.append('?');
            }
            final String in = clause.append(')').toString();
            final String[] pageIds = size == ids.length ? ids : java.util.Arrays.copyOf(ids, size);
            final String[] pagePaths = size == paths.length ? paths : java.util.Arrays.copyOf(paths, size);
            checkCancelled(cancellation);
            db.delete("documents_fts", "docid" + in, pageIds);
            checkCancelled(cancellation);
            db.delete("links", "source_path" + in, pagePaths);
            checkCancelled(cancellation);
            db.delete("embedding_lsh", "path" + in, pagePaths);
            checkCancelled(cancellation);
            db.delete("embedding_chunks", "path" + in, pagePaths);
            checkCancelled(cancellation);
            db.delete("embedding_notes", "path" + in, pagePaths);
            checkCancelled(cancellation);
            db.delete("notes", "id" + in, pageIds);
            removed += size;
            java.util.Arrays.fill(paths, 0, size, null);
        }
    }

    public synchronized List<Hit> search(final String input, final int limit) {
        final List<Hit> hits = new ArrayList<>();
        final SQLiteDatabase db = open();
        try {
            final String lastScanGeneration = getMeta(db, "last_scan_generation");
            final String safe = KnowledgeMarkdownMetadata.ftsQuery(input);
            final String sql;
            final String[] arguments;
            if (safe.isEmpty()) {
                sql = "SELECT path, title, generation FROM notes "
                        + "ORDER BY CASE WHEN generation=? THEN 0 ELSE 1 END, "
                        + "path COLLATE NOCASE LIMIT ?";
                arguments = new String[]{lastScanGeneration == null ? "" : lastScanGeneration,
                        Integer.toString(limit)};
            } else {
                sql = "SELECT notes.path, notes.title, notes.generation "
                        + "FROM documents_fts JOIN notes "
                        + "ON documents_fts.docid=notes.id "
                        + "WHERE documents_fts MATCH ? "
                        + "ORDER BY CASE WHEN notes.generation=? THEN 0 ELSE 1 END, "
                        + "notes.path COLLATE NOCASE LIMIT ?";
                arguments = new String[]{safe, lastScanGeneration == null ? "" : lastScanGeneration,
                        Integer.toString(limit)};
            }
            try (Cursor c = db.rawQuery(sql, arguments)) {
                while (c.moveToNext()) {
                    hits.add(new Hit(c.getString(0), c.getString(1),
                            lastScanGeneration != null
                                    && lastScanGeneration.equals(c.getString(2))));
                }
            }
            return hits;
        } finally {
            db.close();
        }
    }

    /**
     * Read-only offset paging instead of a 250-row hard stop. The binary tie
     * breaker makes case-insensitive path ordering deterministic across pages.
     */
    public synchronized SearchPage searchPage(final String input, final int requestedOffset,
                                              final int limit) {
        if (requestedOffset < 0 || requestedOffset > 200_000
                || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid knowledge search page");
        }
        final SQLiteDatabase db = open();
        try {
            final String generation = getMeta(db, "last_scan_generation");
            final String safe = KnowledgeMarkdownMetadata.ftsQuery(input);
            final String match = safe.isEmpty() ? "" : "FROM documents_fts JOIN notes "
                    + "ON documents_fts.docid=notes.id WHERE documents_fts MATCH ?";
            final String countSql = safe.isEmpty() ? "SELECT COUNT(*) FROM notes"
                    : "SELECT COUNT(*) " + match;
            final int total;
            try (Cursor count = db.rawQuery(countSql,
                    safe.isEmpty() ? null : new String[]{safe})) {
                total = count.moveToFirst() ? count.getInt(0) : 0;
            }
            final int offset = total == 0 ? 0
                    : Math.min(requestedOffset, ((total - 1) / limit) * limit);
            final String sql = safe.isEmpty()
                    ? "SELECT path, title, generation FROM notes "
                    + "ORDER BY CASE WHEN generation=? THEN 0 ELSE 1 END, "
                    + "path COLLATE NOCASE, path COLLATE BINARY LIMIT ? OFFSET ?"
                    : "SELECT notes.path, notes.title, notes.generation " + match
                    + " ORDER BY CASE WHEN notes.generation=? THEN 0 ELSE 1 END, "
                    + "notes.path COLLATE NOCASE, notes.path COLLATE BINARY LIMIT ? OFFSET ?";
            final String[] args = safe.isEmpty()
                    ? new String[]{generation == null ? "" : generation,
                            Integer.toString(limit), Integer.toString(offset)}
                    : new String[]{safe, generation == null ? "" : generation,
                            Integer.toString(limit), Integer.toString(offset)};
            final List<Hit> rows = new ArrayList<>();
            try (Cursor c = db.rawQuery(sql, args)) {
                while (c.moveToNext()) {
                    rows.add(new Hit(c.getString(0), c.getString(1),
                            generation != null && generation.equals(c.getString(2))));
                }
            }
            return new SearchPage(rows, total, offset,
                    offset + rows.size() < total ? offset + rows.size() : -1);
        } finally {
            db.close();
        }
    }

    /** Retrieve possible source notes for a model, still entirely local/read-only. */
    public synchronized List<Hit> evidenceSearch(final String question, final int limit) {
        final List<Hit> result = new ArrayList<>();
        if (question == null || limit < 1 || limit > 40) {
            return result;
        }
        final String safe = KnowledgeMarkdownMetadata.ftsEvidenceQuery(question);
        if (safe.isEmpty()) {
            return result;
        }
        final SQLiteDatabase db = open();
        try {
            final String generation = getMeta(db, "last_scan_generation");
            if (generation == null) {
                return result;
            }
            final Set<String> seen = new HashSet<>();
            final List<String> titleTerms = KnowledgeMarkdownMetadata.ftsEvidenceTerms(question);
            // A path-ordered all-term shortlist may itself crowd out exact
            // adjacent phrases. Prefer a bounded phrase pass for 2–4 terms,
            // then all-term matches, then partial OR fallback. Never infer
            // semantic equivalence or silently synthesize synonyms.
            final String phrase = KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery(question);
            if (!phrase.isEmpty()) {
                appendEvidenceHits(db, phrase, generation, limit * 2, limit,
                        titleTerms, result, seen, false);
            }
            if (result.size() < limit) {
                final String allTerms = safe.replace(" OR ", " ");
                // Path-first windows can contain many body-only decoys and
                // completely hide a late title with *all* query terms. The
                // title-column FTS pass has its own bounded window; it is
                // deliberately after the exact phrase pass, never above it.
                if (titleTerms.size() >= 2) {
                    appendEvidenceHits(db, allTerms, generation, limit * 2, limit,
                            titleTerms, result, seen, true);
                }
                if (result.size() < limit) {
                    appendEvidenceHits(db, allTerms, generation, limit * 2, limit,
                            titleTerms, result, seen, false);
                }
            }
            if (result.size() < limit && safe.contains(" OR ")) {
                appendEvidenceHits(db, safe, generation, limit * 2, limit,
                        titleTerms, result, seen, false);
            }
        } finally {
            db.close();
        }
        return result;
    }

    private static final class EvidenceCandidate {
        final Hit hit;
        final int titleMatches;

        EvidenceCandidate(final Hit source, final int matches) {
            hit = source;
            titleMatches = matches;
        }
    }

    private static void appendEvidenceHits(final SQLiteDatabase db, final String query,
                                           final String generation, final int scanLimit,
                                           final int outputLimit, final List<String> titleTerms,
                                           final List<Hit> result, final Set<String> seen,
                                           final boolean titleColumnOnly) {
        final List<EvidenceCandidate> candidates = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT notes.path, notes.title, notes.modified, notes.size FROM documents_fts "
                        + "JOIN notes ON notes.id=documents_fts.docid "
                        + (titleColumnOnly ? "WHERE documents_fts.title MATCH ? "
                                : "WHERE documents_fts MATCH ? ")
                        + "AND notes.oversized=0 "
                        + "AND notes.generation=? "
                        + "ORDER BY notes.path COLLATE NOCASE, notes.path COLLATE BINARY LIMIT ?",
                new String[]{query, generation, Integer.toString(scanLimit)})) {
            while (c.moveToNext()) {
                final String path = c.getString(0);
                if (!seen.contains(path)) {
                    final String title = c.getString(1);
                    candidates.add(new EvidenceCandidate(
                            new Hit(path, title, true, c.getLong(2), c.getLong(3)),
                            KnowledgeMarkdownMetadata.titleEvidenceTermMatches(title, titleTerms)));
                }
            }
        }
        // Stable sort preserves SQL's NOCASE/BINARY pathname ordering on ties.
        // Never promote an ALL/OR pass above a preceding exact-phrase pass.
        Collections.sort(candidates, (left, right) ->
                Integer.compare(right.titleMatches, left.titleMatches));
        for (final EvidenceCandidate candidate : candidates) {
            if (result.size() >= outputLimit) {
                break;
            }
            if (seen.add(candidate.hit.relativePath)) {
                result.add(candidate.hit);
            }
        }
    }

    /** Fail closed on any raw-byte change, including noncanonical UTF-8 that
     * decodes to the same text. Missing v3 seals cannot authorize disclosure.
     * The decoded FTS body is also compared to reject corrupt projections.
     * Never update notes or projections here.
     */
    public synchronized boolean matchesIndexedEvidenceSource(final String path,
                                                              final long modified, final long size,
                                                              final byte[] currentBytes) {
        if (path == null || path.isEmpty() || modified <= 0 || size < 0
                || currentBytes == null || currentBytes.length != size
                || currentBytes.length > MAX_INDEX_BYTES_PER_NOTE) {
            return false;
        }
        final SQLiteDatabase db = open();
        try {
            final String generation = getMeta(db, "last_scan_generation");
            if (generation == null) {
                return false;
            }
            try (Cursor c = db.rawQuery("SELECT notes.raw_sha256, documents_fts.body FROM notes "
                            + "JOIN documents_fts ON documents_fts.docid=notes.id "
                            + "WHERE notes.path=? AND notes.modified=? AND notes.size=? "
                            + "AND notes.oversized=0 AND notes.generation=? LIMIT 1",
                    new String[]{path, Long.toString(modified), Long.toString(size), generation})) {
                return c.moveToFirst()
                        && KnowledgeLlmEvidence.matchesIndexedBytes(c.getBlob(0), currentBytes)
                        && KnowledgeLlmEvidence.matchesIndexedText(c.getString(1),
                                new String(currentBytes, StandardCharsets.UTF_8));
            }
        } finally {
            db.close();
        }
    }

    /** Legacy decoded-text gate, kept for synthetic source-regression tests. */
    public synchronized boolean matchesIndexedEvidenceText(final String path,
                                                            final long modified, final long size,
                                                            final String currentText) {
        if (path == null || path.isEmpty() || modified <= 0 || size < 0
                || currentText == null
                || currentText.length() > MAX_INDEX_BYTES_PER_NOTE) {
            return false;
        }
        final SQLiteDatabase db = open();
        try {
            final String generation = getMeta(db, "last_scan_generation");
            if (generation == null) {
                return false;
            }
            try (Cursor c = db.rawQuery("SELECT documents_fts.body FROM notes "
                            + "JOIN documents_fts ON documents_fts.docid=notes.id "
                            + "WHERE notes.path=? AND notes.modified=? AND notes.size=? "
                            + "AND notes.oversized=0 AND notes.generation=? LIMIT 1",
                    new String[]{path, Long.toString(modified), Long.toString(size), generation})) {
                return c.moveToFirst() && KnowledgeLlmEvidence.matchesIndexedText(
                        c.getString(0), currentText);
            }
        } finally {
            db.close();
        }
    }

    /** True only when every part of this unchanged document has been embedded. */
    public synchronized boolean hasEmbeddings(final String path, final long modified,
                                               final long size, final String modelKey) {
        final SQLiteDatabase db = open();
        try (Cursor c = db.rawQuery("SELECT 1 FROM embedding_notes e "
                        + "JOIN notes n ON n.path=e.path AND n.modified=e.modified "
                        + "AND n.size=e.size AND n.raw_sha256=e.source_sha256 "
                        + "WHERE e.path=? AND e.modified=? AND e.size=? AND e.model_key=? "
                        + "AND e.chunker_version=? AND e.completed=e.chunks "
                        + "AND n.generation=(SELECT value FROM meta WHERE key='last_scan_generation')",
                new String[]{path, Long.toString(modified), Long.toString(size), modelKey,
                        Integer.toString(KnowledgeEmbeddingChunks.CHUNKER_VERSION)})) {
            return c.moveToFirst();
        } finally {
            db.close();
        }
    }

    /** Already-current paths for this exact endpoint and model, in a single SQLite pass. */
    public synchronized Set<String> embeddedPaths(final String modelKey) {
        final Set<String> paths = new HashSet<>();
        final SQLiteDatabase db = open();
        try {
            final String generation = getMeta(db, "last_scan_generation");
            if (generation == null) {
                return paths;
            }
            try (Cursor c = db.rawQuery("SELECT e.path FROM embedding_notes e "
                        + "JOIN notes n ON n.path=e.path AND n.modified=e.modified "
                        + "AND n.size=e.size AND n.raw_sha256=e.source_sha256 "
                        + "WHERE e.model_key=? AND e.completed=e.chunks "
                        + "AND e.chunker_version=? AND n.generation=?",
                    new String[]{modelKey,
                            Integer.toString(KnowledgeEmbeddingChunks.CHUNKER_VERSION),
                            generation})) {
                while (c.moveToNext()) {
                    paths.add(c.getString(0));
                }
            }
        } finally {
            db.close();
        }
        return paths;
    }

    /** Read-only preview of the resumable offset; must agree with beginEmbedding
     * after consent, otherwise the upload plan is stale and must be rejected.
     */
    public synchronized int previewEmbeddingResumeOffset(final String path,
                                                          final long modified,
                                                          final long size,
                                                          final String modelKey,
                                                          final int expectedChunks,
                                                          final boolean truncated,
                                                          final byte[] sourceSha256) {
        final SQLiteDatabase db = open();
        try {
            verifyCurrentNote(db, path, modified, size, sourceSha256);
            try (Cursor c = db.rawQuery("SELECT model_key, modified, size, chunks, completed,"
                            + "chunker_version, truncated, source_sha256 "
                            + "FROM embedding_notes WHERE path=?",
                    new String[]{path})) {
                if (c.moveToFirst() && modelKey.equals(c.getString(0))
                        && modified == c.getLong(1) && size == c.getLong(2)
                        && expectedChunks == c.getInt(3)
                        && KnowledgeEmbeddingChunks.CHUNKER_VERSION == c.getInt(5)
                        && (truncated ? 1 : 0) == c.getInt(6)
                        && MessageDigest.isEqual(sourceSha256, c.getBlob(7))
                        && c.getInt(4) >= 0 && c.getInt(4) <= expectedChunks) {
                    return c.getInt(4);
                }
            }
            return 0;
        } finally {
            db.close();
        }
    }

    /** Start or resume an explicitly approved upload for the exact source hash.
     * Unsealed old vectors remain on disk, but cannot be used or resumed.
     */
    public synchronized int beginEmbedding(final String path, final long modified,
                                            final long size, final String modelKey,
                                            final int expectedChunks, final boolean truncated,
                                            final byte[] sourceSha256) {
        if (path == null || path.isEmpty() || modelKey == null || modelKey.isEmpty()
                || expectedChunks < 1
                || expectedChunks > KnowledgeEmbeddingChunks.MAX_CHUNKS_PER_NOTE
                || sourceSha256 == null || sourceSha256.length != 32) {
            throw new IllegalArgumentException("Invalid embedding note");
        }
        final SQLiteDatabase db = open();
        int start = 0;
        db.beginTransaction();
        try {
            verifyCurrentNote(db, path, modified, size, sourceSha256);
            boolean reuse = false;
            try (Cursor c = db.rawQuery("SELECT model_key, modified, size, chunks, completed,"
                            + "chunker_version, truncated, source_sha256 "
                            + "FROM embedding_notes WHERE path=?",
                    new String[]{path})) {
                if (c.moveToFirst() && modelKey.equals(c.getString(0))
                        && modified == c.getLong(1) && size == c.getLong(2)
                        && expectedChunks == c.getInt(3)
                        && KnowledgeEmbeddingChunks.CHUNKER_VERSION == c.getInt(5)
                        && (truncated ? 1 : 0) == c.getInt(6)
                        && MessageDigest.isEqual(sourceSha256, c.getBlob(7))
                        && c.getInt(4) >= 0 && c.getInt(4) <= expectedChunks) {
                    reuse = true;
                    start = c.getInt(4);
                }
            }
            if (!reuse) {
                db.delete("embedding_lsh", "path=?", new String[]{path});
                db.delete("embedding_chunks", "path=?", new String[]{path});
                db.delete("embedding_notes", "path=?", new String[]{path});
                final ContentValues note = new ContentValues();
                note.put("path", path);
                note.put("model_key", modelKey);
                note.put("modified", modified);
                note.put("size", size);
                note.put("dimension", 0);
                note.put("chunks", expectedChunks);
                note.put("completed", 0);
                note.put("truncated", truncated ? 1 : 0);
                note.put("chunker_version", KnowledgeEmbeddingChunks.CHUNKER_VERSION);
                note.put("source_sha256", sourceSha256);
                db.insertOrThrow("embedding_notes", null, note);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            db.close();
        }
        return start;
    }

    /** Commit one API batch, including its LSH posting lists, in a single transaction. */
    public synchronized void appendEmbeddingBatch(final String path, final long modified,
                                                    final long size, final String modelKey,
                                                    final List<KnowledgeEmbeddingChunks.Chunk> chunks,
                                                    final int from, final float[][] normalized,
                                                    final byte[] sourceSha256) {
        if (normalized == null || normalized.length < 1
                || normalized.length > KnowledgeEmbeddingClient.MAX_BATCH
                || from < 0 || chunks == null || from + normalized.length > chunks.size()
                || sourceSha256 == null || sourceSha256.length != 32) {
            throw new IllegalArgumentException("Invalid embedding checkpoint");
        }
        final SQLiteDatabase db = open();
        db.beginTransaction();
        try {
            verifyCurrentNote(db, path, modified, size, sourceSha256);
            int storedDimension = -1;
            try (Cursor c = db.rawQuery("SELECT completed, chunks, dimension, source_sha256 "
                            + "FROM embedding_notes "
                            + "WHERE path=? AND model_key=? AND modified=? AND size=? "
                            + "AND chunker_version=?",
                    new String[]{path, modelKey, Long.toString(modified), Long.toString(size),
                            Integer.toString(KnowledgeEmbeddingChunks.CHUNKER_VERSION)})) {
                if (!c.moveToFirst() || c.getInt(0) != from || c.getInt(1) != chunks.size()
                        || !MessageDigest.isEqual(sourceSha256, c.getBlob(3))) {
                    throw new IllegalStateException("Embedding checkpoint is stale");
                }
                storedDimension = c.getInt(2);
            }
            final int dimension = normalized[0].length;
            if (storedDimension != 0 && storedDimension != dimension) {
                throw new IllegalArgumentException("Embedding model dimension changed");
            }
            try (SQLiteStatement insertChunk = db.compileStatement(
                         "INSERT INTO embedding_chunks(path,chunk,offset,length,vector) VALUES(?,?,?,?,?)");
                 SQLiteStatement insertBucket = db.compileStatement(
                         "INSERT INTO embedding_lsh(bucket,path,chunk) VALUES(?,?,?)")) {
                insertChunk.bindString(1, path);
                insertBucket.bindString(2, path);
                for (int j = 0; j < normalized.length; j++) {
                    final int index = from + j;
                    final KnowledgeEmbeddingChunks.Chunk chunk = chunks.get(index);
                    if (normalized[j].length != dimension || chunk.start < 0
                            || chunk.text.isEmpty() || chunk.text.length() > 850
                            || chunk.start + chunk.text.length() > size) {
                        throw new IllegalArgumentException("Invalid embedding source position");
                    }
                    insertChunk.bindLong(2, index);
                    insertChunk.bindLong(3, chunk.start);
                    insertChunk.bindLong(4, chunk.text.length());
                    insertChunk.bindBlob(5, KnowledgeEmbeddingVectors.encode(normalized[j]));
                    insertChunk.executeInsert();
                    insertBucket.bindLong(3, index);
                    for (final int bucket : KnowledgeEmbeddingLsh.buckets(normalized[j])) {
                        insertBucket.bindLong(1, bucket);
                        insertBucket.executeInsert();
                    }
                }
            }
            db.execSQL("UPDATE embedding_notes SET completed=?, dimension=? WHERE path=?",
                    new Object[]{from + normalized.length, dimension, path});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            db.close();
        }
    }

    private static void verifyCurrentNote(final SQLiteDatabase db, final String path,
                                           final long modified, final long size,
                                           final byte[] sourceSha256) {
        try (Cursor c = db.rawQuery("SELECT modified, size, oversized, raw_sha256, generation "
                        + "FROM notes WHERE path=?",
                new String[]{path})) {
            if (!c.moveToFirst() || c.getLong(0) != modified
                    || c.getLong(1) != size || c.getInt(2) != 0
                    || !MessageDigest.isEqual(sourceSha256, c.getBlob(3))
                    || !c.getString(4).equals(getMeta(db, "last_scan_generation"))) {
                throw new IllegalStateException("Source changed before embedding save");
            }
        }
    }

    public synchronized int embeddingNoteCount(final String modelKey) {
        final SQLiteDatabase db = open();
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM embedding_notes e "
                        + "JOIN notes n ON n.path=e.path AND n.modified=e.modified "
                        + "AND n.size=e.size AND n.raw_sha256=e.source_sha256 "
                        + "WHERE e.model_key=? AND e.completed=e.chunks "
                        + "AND n.generation=(SELECT value FROM meta WHERE key='last_scan_generation')",
                new String[]{modelKey})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            db.close();
        }
    }

    /**
     * Indexed approximate candidate lookup (44 LSH buckets), followed by exact
     * cosine reranking and per-file deduplication. Not a proof of nearest neighbor.
     */
    public synchronized List<SemanticHit> semanticSearch(final String modelKey,
                                                          final float[] normalizedQuestion,
                                                          final int limit) {
        return semanticSearchWithBudget(modelKey, normalizedQuestion, limit,
                MAX_SEMANTIC_CANDIDATES, CandidatePolicy.PRODUCTION);
    }

    /** Alternative candidate selectors are reachable only from guarded QA. */
    private enum CandidatePolicy {
        PRODUCTION, SOURCE_QUOTA, SAMPLE_THEN_QUOTA, DEDUP_SAMPLE_THEN_QUOTA,
        MEMORY_DEDUP_SAMPLE_QUOTA
    }

    /** A deliberately small cap exercises adaptive SQL on disposable QA data
     * without allocating 45k vectors. Never available on the real index.
     */
    synchronized List<SemanticHit> syntheticSemanticSearchWithBudget(final String modelKey,
                                                                     final float[] question,
                                                                     final int limit,
                                                                     final int candidateBudget) {
        checkSyntheticSearchBudget(candidateBudget);
        return semanticSearchWithBudget(modelKey, question, limit, candidateBudget,
                CandidatePolicy.PRODUCTION);
    }

    /** Only the isolated cache-only QA can exercise the unshipped early-chunk
     * quota candidate policy. Production search keeps its existing SQL.
     */
    synchronized List<SemanticHit> syntheticSemanticSearchQuotaWithBudget(final String modelKey,
                                                                          final float[] question,
                                                                          final int limit,
                                                                          final int candidateBudget) {
        checkSyntheticSearchBudget(candidateBudget);
        return semanticSearchWithBudget(modelKey, question, limit, candidateBudget,
                CandidatePolicy.SOURCE_QUOTA);
    }

    /** Per-exact-table source sampling followed by disjoint early/late chunk
     * quotas. Duplicate raw candidates across phases still consume the cap;
     * this is diagnostic, not a production source-diversity promise.
     */
    synchronized List<SemanticHit> syntheticSemanticSearchSampleQuotaWithBudget(
            final String modelKey, final float[] question, final int limit,
            final int candidateBudget) {
        checkSyntheticSearchBudget(candidateBudget);
        return semanticSearchWithBudget(modelKey, question, limit, candidateBudget,
                CandidatePolicy.SAMPLE_THEN_QUOTA);
    }

    /** Cache-only diagnostic with a temporary per-search SQLite exclusion
     * table. Sampling, quota, and fill cannot inspect the same chunk twice.
     * Temporary index writes have not been measured on physical Android.
     */
    synchronized List<SemanticHit> syntheticSemanticSearchDedupSampleQuotaWithBudget(
            final String modelKey, final float[] question, final int limit,
            final int candidateBudget) {
        checkSyntheticSearchBudget(candidateBudget);
        return semanticSearchWithBudget(modelKey, question, limit, candidateBudget,
                CandidatePolicy.DEDUP_SAMPLE_THEN_QUOTA);
    }

    /** Only cache-generated QA sources may use bounded in-memory candidate
     * exclusion. Allows at most 4096 additional grouped SQLite rows to
     * reclaim wasted duplicate candidates; no TEMP table or index writes.
     */
    synchronized List<SemanticHit> syntheticSemanticSearchMemorySampleQuotaWithBudget(
            final String modelKey, final float[] question, final int limit,
            final int candidateBudget) {
        checkSyntheticSearchBudget(candidateBudget);
        return semanticSearchWithBudget(modelKey, question, limit, candidateBudget,
                CandidatePolicy.MEMORY_DEDUP_SAMPLE_QUOTA);
    }

    private void checkSyntheticSearchBudget(final int candidateBudget) {
        final File parent = databaseFile.getParentFile();
        if (!syntheticDatabase || parent == null
                || !parent.getName().startsWith("dpks-device-qa-")
                || !databaseFile.getName().startsWith("qa-")
                || candidateBudget < 1 || candidateBudget > MAX_SEMANTIC_CANDIDATES) {
            throw new IllegalStateException("Budget override requires isolated QA database");
        }
    }

    private List<SemanticHit> semanticSearchWithBudget(final String modelKey,
                                                       final float[] normalizedQuestion,
                                                       final int limit,
                                                       final int candidateBudget,
                                                       final CandidatePolicy candidatePolicy) {
        if (limit < 1 || limit > 40) {
            throw new IllegalArgumentException("Invalid result limit");
        }
        // Synthetic quota policies use exact buckets only. Do not compute
        // all 44 probes before entering a branch that never consumes them.
        final int[] probes = candidatePolicy == CandidatePolicy.PRODUCTION
                ? KnowledgeEmbeddingLsh.probes(normalizedQuestion) : null;
        final SemanticTopK best = new SemanticTopK(limit);
        final SQLiteDatabase db = open();
        final boolean temporaryExclusion =
                candidatePolicy == CandidatePolicy.DEDUP_SAMPLE_THEN_QUOTA;
        try {
            if (temporaryExclusion) {
                // Pin all TEMP-table SQL to one Android SQLite connection
                // even if its pool uses more than one connection.
                db.beginTransaction();
            }
            if (candidatePolicy != CandidatePolicy.PRODUCTION) {
                // Deliberately experimental: test the same bounded source
                // count / early-chunk quota as the offline SQL mirror.
                // Only the cache-only QA entry point can reach this branch.
                final int[] exact = KnowledgeEmbeddingLsh.buckets(normalizedQuestion);
                final long completedSources;
                try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM embedding_notes e "
                                + "JOIN notes n ON n.path=e.path AND n.modified=e.modified "
                                + "AND n.size=e.size AND n.raw_sha256=e.source_sha256 "
                                + "WHERE e.model_key=? AND e.dimension=? "
                                + "AND e.completed=e.chunks AND n.oversized=0 "
                                + "AND n.generation=(SELECT value FROM meta "
                                + "WHERE key='last_scan_generation')",
                        new String[]{modelKey, Integer.toString(normalizedQuestion.length)})) {
                    completedSources = c.moveToFirst() ? c.getLong(0) : 0;
                }
                if (completedSources == 0) {
                    return Collections.emptyList();
                }
                final boolean deduplicate = temporaryExclusion;
                final boolean memoryDedup =
                        candidatePolicy == CandidatePolicy.MEMORY_DEDUP_SAMPLE_QUOTA;
                final Set<String> inMemorySeen = memoryDedup ? new HashSet<>() : null;
                final int rawScanLimit = memoryDedup
                        ? candidateBudget + Math.min(candidateBudget, 4096) : candidateBudget;
                if (deduplicate) {
                    // TEMP schema belongs to this synthetic DB connection;
                    // closing it discards the table and its private index.
                    db.execSQL("CREATE TEMP TABLE qa_seen_lsh_candidates("
                            + "path TEXT NOT NULL, chunk INTEGER NOT NULL, "
                            + "PRIMARY KEY(path,chunk))");
                }
                int sampled = 0;
                if (candidatePolicy == CandidatePolicy.SAMPLE_THEN_QUOTA
                        || deduplicate || memoryDedup) {
                    for (final int bucket : exact) {
                        if (sampled == rawScanLimit
                                || (memoryDedup && inMemorySeen.size() == candidateBudget)) {
                            break;
                        }
                        final int rows = appendSemanticCandidatesRange(db,
                                new int[]{bucket}, modelKey, normalizedQuestion,
                                rawScanLimit - sampled, null, null, null,
                                true, deduplicate, inMemorySeen, candidateBudget, best);
                        if (rows < 0) return Collections.emptyList();
                        sampled += rows;
                    }
                }
                final int accepted = memoryDedup ? inMemorySeen.size() : sampled;
                if (sampled == rawScanLimit || accepted == candidateBudget) {
                    // The raw scan or distinct-candidate limit is spent.
                    return best.ranked();
                }
                final int remaining = candidateBudget - accepted;
                final int quota = (int) Math.max(1L, remaining / completedSources);
                final int early = appendSemanticCandidatesRange(db, exact, modelKey,
                        normalizedQuestion, rawScanLimit - sampled, null, null, quota,
                        false, deduplicate, inMemorySeen, candidateBudget, best);
                if (early < 0) {
                    return Collections.emptyList();
                }
                sampled += early;
                if (sampled < rawScanLimit
                        && (memoryDedup ? inMemorySeen.size() < candidateBudget
                                : early < remaining)
                        && appendSemanticCandidatesRange(db, exact, modelKey,
                                normalizedQuestion, rawScanLimit - sampled,
                                null, quota, null, false, deduplicate,
                                inMemorySeen, candidateBudget, best) < 0) {
                    return Collections.emptyList();
                }
            } else {
                // A chunk cap cannot truncate any source while the entire
                // disposable vector index contains no more chunks. Preserve
                // the original single SQL in this common case.
                final boolean canTruncate;
                try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM embedding_chunks", null)) {
                    canTruncate = c.moveToFirst() && c.getLong(0) > candidateBudget;
                }
                if (!canTruncate) {
                    if (appendSemanticCandidates(db, probes, modelKey, normalizedQuestion,
                            candidateBudget, null, best) < 0) {
                        return Collections.emptyList();
                    }
                } else {
                    // Prioritize exact LSH signatures before one-bit neighbors.
                    // Keep both passes bounded without a full-vector scan.
                    final int stride = KnowledgeEmbeddingLsh.BITS + 1;
                    final int[] exact = new int[KnowledgeEmbeddingLsh.TABLES];
                    final int[] neighbors = new int[probes.length - exact.length];
                    int next = 0;
                    for (int i = 0; i < probes.length; i++) {
                        if (i % stride == 0) {
                            exact[i / stride] = probes[i];
                        } else {
                            neighbors[next++] = probes[i];
                        }
                    }
                    final int exactRows = appendSemanticCandidates(db, exact, modelKey,
                            normalizedQuestion, candidateBudget, null, best);
                    if (exactRows < 0 || (exactRows < candidateBudget
                            && appendSemanticCandidates(db, neighbors, modelKey,
                                    normalizedQuestion, candidateBudget - exactRows, exact,
                                    best) < 0)) {
                        return Collections.emptyList();
                    }
                }
            }
        } finally {
            try {
                if (temporaryExclusion && db.inTransaction()) {
                    // TEMP table and candidate inserts are never committed.
                    db.endTransaction();
                }
            } finally {
                db.close();
            }
        }
        return best.ranked();
    }

    /** Keep only the best K distinct paths. The worst retained rank can only
     * improve: an evicted path can re-enter only with a strictly better rank.
     * Equal scores on an already retained path keep its first passage.
     * Cosine accumulation starts at +0, so its finite zero scores are +0.
     */
    static final class SemanticTopK {
        private static final Comparator<SemanticHit> ORDER =
                Comparator.comparingDouble((SemanticHit hit) -> hit.score).reversed()
                        .thenComparing(hit -> hit.relativePath);
        private final int limit;
        private final Map<String, SemanticHit> byPath = new HashMap<>();
        private final TreeSet<SemanticHit> ordered = new TreeSet<>(ORDER);

        SemanticTopK(final int limit) {
            if (limit < 1 || limit > 40) throw new IllegalArgumentException("Invalid result limit");
            this.limit = limit;
        }

        boolean accepts(final String path, final double score) {
            if (!Double.isFinite(score)) return false;
            final SemanticHit previous = byPath.get(path);
            if (previous != null) return score > previous.score;
            if (ordered.size() < limit) return true;
            final SemanticHit worst = ordered.last();
            final int comparison = Double.compare(score, worst.score);
            return comparison > 0
                    || (comparison == 0 && path.compareTo(worst.relativePath) < 0);
        }

        void addAccepted(final SemanticHit hit) {
            final SemanticHit previous = byPath.get(hit.relativePath);
            if (previous != null) {
                ordered.remove(previous);
            } else if (ordered.size() == limit) {
                final SemanticHit evicted = ordered.pollLast();
                byPath.remove(evicted.relativePath);
            }
            byPath.put(hit.relativePath, hit);
            ordered.add(hit);
        }

        List<SemanticHit> ranked() {
            return new ArrayList<>(ordered);
        }
    }

    /** Return the number of grouped SQL rows inspected in this pass, or -1
     * if interrupted. The caller owns the connection and cosine ranking.
     * Optional exact-bucket exclusion avoids overlap in production's two
     * passes. Synthetic sample/quota phases may revisit a chunk, but every
     * row still consumes their shared raw-candidate budget.
     */
    private static int appendSemanticCandidates(final SQLiteDatabase db, final int[] buckets,
                                                final String modelKey,
                                                final float[] normalizedQuestion,
                                                final int candidateLimit,
                                                final int[] excludedBuckets,
                                                final SemanticTopK best) {
        return appendSemanticCandidatesRange(db, buckets, modelKey, normalizedQuestion,
                candidateLimit, excludedBuckets, null, null, best);
    }

    private static int appendSemanticCandidatesRange(final SQLiteDatabase db,
                                                     final int[] buckets, final String modelKey,
                                                     final float[] normalizedQuestion,
                                                     final int candidateLimit,
                                                     final int[] excludedBuckets,
                                                     final Integer minChunk,
                                                     final Integer maxChunk,
                                                     final SemanticTopK best) {
        return appendSemanticCandidatesRange(db, buckets, modelKey, normalizedQuestion,
                candidateLimit, excludedBuckets, minChunk, maxChunk, false, false,
                null, 0, best);
    }

    private static int appendSemanticCandidatesRange(final SQLiteDatabase db,
                                                     final int[] buckets, final String modelKey,
                                                     final float[] normalizedQuestion,
                                                     final int candidateLimit,
                                                     final int[] excludedBuckets,
                                                     final Integer minChunk,
                                                     final Integer maxChunk,
                                                     final boolean samplePerSource,
                                                     final boolean excludePreviouslyInspected,
                                                     final Set<String> inMemorySeen,
                                                     final int uniqueCap,
                                                     final SemanticTopK best) {
        final StringBuilder placeholders = new StringBuilder();
        final int excluded = excludedBuckets == null ? 0 : excludedBuckets.length;
        final int ranged = (minChunk == null ? 0 : 1) + (maxChunk == null ? 0 : 1);
        final String[] args = new String[buckets.length + excluded + ranged + 3];
        for (int i = 0; i < buckets.length; i++) {
            if (i > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            args[i] = Integer.toString(buckets[i]);
        }
        final StringBuilder exclusion = new StringBuilder();
        if (excluded > 0) {
            exclusion.append(" AND NOT EXISTS (SELECT 1 FROM embedding_lsh prior "
                    + "WHERE prior.path=l.path AND prior.chunk=l.chunk AND prior.bucket IN (");
            for (int i = 0; i < excluded; i++) {
                if (i > 0) exclusion.append(',');
                exclusion.append('?');
                args[buckets.length + i] = Integer.toString(excludedBuckets[i]);
            }
            exclusion.append("))");
        }
        final StringBuilder chunkRange = new StringBuilder();
        int argument = buckets.length + excluded;
        if (minChunk != null) {
            chunkRange.append(" AND l.chunk>=?");
            args[argument++] = Integer.toString(minChunk);
        }
        if (maxChunk != null) {
            chunkRange.append(" AND l.chunk<?");
            args[argument++] = Integer.toString(maxChunk);
        }
        args[argument++] = modelKey;
        args[argument++] = Integer.toString(normalizedQuestion.length);
        args[argument] = Integer.toString(candidateLimit);
        final String sql = "SELECT e.path, n.title, v.offset, v.length, v.vector, e.modified, e.size"
                + (excludePreviouslyInspected || inMemorySeen != null ? ", l.chunk " : " ")
                + "FROM embedding_lsh l JOIN embedding_chunks v "
                + "ON v.path=l.path AND v.chunk=l.chunk "
                + "JOIN embedding_notes e ON e.path=v.path "
                + "JOIN notes n ON n.path=e.path AND n.modified=e.modified AND n.size=e.size "
                + "AND n.raw_sha256=e.source_sha256 "
                + "WHERE l.bucket IN (" + placeholders + ")" + exclusion + chunkRange
                + (excludePreviouslyInspected
                        ? " AND NOT EXISTS (SELECT 1 FROM qa_seen_lsh_candidates seen "
                                + "WHERE seen.path=l.path AND seen.chunk=l.chunk)"
                        : "")
                + " AND e.model_key=? "
                + "AND e.dimension=? AND e.completed=e.chunks "
                + "AND n.generation=(SELECT value FROM meta WHERE key='last_scan_generation') "
                + (samplePerSource ? "GROUP BY l.path LIMIT ?"
                        : "GROUP BY l.path, l.chunk LIMIT ?");
        int inspected = 0;
        final List<String[]> selected = excludePreviouslyInspected ? new ArrayList<>() : null;
        try (Cursor c = db.rawQuery(sql, args)) {
            while (c.moveToNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    return -1;
                }
                inspected++;
                if (selected != null) {
                    selected.add(new String[]{c.getString(0), Integer.toString(c.getInt(7))});
                }
                boolean reachedUniqueCap = false;
                if (inMemorySeen != null) {
                    final String path = c.getString(0);
                    final String key = path.length() + ":" + path + ":" + c.getInt(7);
                    if (!inMemorySeen.add(key)) {
                        continue;
                    }
                    reachedUniqueCap = inMemorySeen.size() == uniqueCap;
                }
                final double score = KnowledgeEmbeddingVectors.similarity(normalizedQuestion,
                        c.getBlob(4));
                if (!Double.isFinite(score)) {
                    if (reachedUniqueCap) break;
                    continue;
                }
                final String path = c.getString(0);
                if (best.accepts(path, score)) {
                    best.addAccepted(new SemanticHit(path, c.getString(1), c.getInt(2),
                            c.getInt(3), score, c.getLong(5), c.getLong(6)));
                }
                if (reachedUniqueCap) break;
            }
        }
        if (selected != null && !selected.isEmpty()) {
            final SQLiteStatement insert = db.compileStatement(
                    "INSERT OR IGNORE INTO qa_seen_lsh_candidates(path,chunk) VALUES(?,?)");
            try {
                for (final String[] pair : selected) {
                    insert.clearBindings();
                    insert.bindString(1, pair[0]);
                    insert.bindLong(2, Integer.parseInt(pair[1]));
                    insert.executeInsert();
                }
            } finally {
                insert.close();
            }
        }
        return inspected;
    }

    public synchronized void clearEmbeddings() {
        final SQLiteDatabase db = open();
        db.beginTransaction();
        try {
            db.delete("embedding_lsh", null, null);
            db.delete("embedding_chunks", null, null);
            db.delete("embedding_notes", null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            db.close();
        }
    }

    /** Snapshot-only integrity report. Never rewrites, repairs or exports private notes. */
    public synchronized IndexHealth healthReport() {
        return healthReport(null);
    }

    /** Optional exact model key; null keeps aggregate-only diagnostics. */
    public synchronized IndexHealth healthReport(final String modelKey) {
        // Do not call open(): that method initializes and migrates the schema.
        // Diagnostics must never change the index under investigation.
        final SQLiteDatabase db = SQLiteDatabase.openDatabase(databaseFile.getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READONLY);
        try {
            return new IndexHealth(db, modelKey);
        } finally {
            db.close();
        }
    }

    /**
     * Compare SQLite PRAGMA behavior on the disposable QA database only.
     * Some SQLite/FTS versions distinguish a read-only connection when checking
     * virtual tables. This method executes SELECT/PRAGMA only, never writes.
     * The real private index can NEVER be opened this way by diagnostics.
     */
    synchronized IndexHealth syntheticHealthOnReadWriteConnection() {
        requireSyntheticQaDatabase();
        final SQLiteDatabase db = SQLiteDatabase.openDatabase(databaseFile.getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READWRITE);
        try {
            return new IndexHealth(db, null);
        } finally {
            db.close();
        }
    }

    private void requireSyntheticQaDatabase() {
        final File parent = databaseFile.getParentFile();
        if (!syntheticDatabase || parent == null
                || !parent.getName().startsWith("dpks-device-qa-")
                || !"qa-index.sqlite".equals(databaseFile.getName())) {
            throw new IllegalStateException("Read/write QA check requires synthetic database");
        }
    }

    /**
     * FTS4's own inverted-index consistency probe, only on the disposable
     * synthetic QA database. SQL uses a fixed control command, not user data.
     * Failure is reported without exposing SQLite's exception text.
     */
    synchronized boolean syntheticFtsIntegrityCheck() {
        requireSyntheticQaDatabase();
        final SQLiteDatabase db = SQLiteDatabase.openDatabase(databaseFile.getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READWRITE);
        try {
            db.execSQL("INSERT INTO documents_fts(documents_fts) VALUES('integrity-check')");
            return true;
        } catch (SQLiteException failed) {
            return false;
        } finally {
            db.close();
        }
    }

    /** Read-only test for the same-vault baseline before issuing change alerts. */
    public synchronized boolean hasCommittedScanFor(final File root) throws IOException {
        if (!databaseFile.isFile()) {
            return false;
        }
        final SQLiteDatabase db = SQLiteDatabase.openDatabase(databaseFile.getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READONLY);
        try {
            return root.getCanonicalPath().equals(getMeta(db, "root"))
                    && parseLong(getMeta(db, "last_scan_ms")) > 0
                    && !"1".equals(getMeta(db, "last_scan_incomplete"));
        } finally {
            db.close();
        }
    }

    /**
     * Explicitly user-authorized repair of an entirely disposable projection.
     * This file is beneath noBackupFilesDir, never a Markdown source or journal.
     */
    public synchronized void resetDerivedIndex() throws IOException {
        if (databaseFile.isFile() && !SQLiteDatabase.deleteDatabase(databaseFile)) {
            throw new IOException("Could not remove damaged derived index");
        }
    }

    /** Only possible backlinks: paths and wiki aliases can be ambiguous. */
    public synchronized List<String> possibleBacklinks(final String relativePath, final int limit) {
        final String full = KnowledgeMarkdownMetadata.linkKey(relativePath);
        final String shortName = KnowledgeMarkdownMetadata.linkKey(
                KnowledgeMarkdownMetadata.filenameTitle(relativePath));
        final List<String> sources = new ArrayList<>();
        final SQLiteDatabase db = open();
        try (Cursor c = db.rawQuery("SELECT DISTINCT l.source_path FROM links l "
                        + "JOIN notes n ON n.path=l.source_path "
                        + "WHERE (l.target_key=? OR l.target_key=?) "
                        + "AND n.generation=(SELECT value FROM meta "
                        + "WHERE key='last_scan_generation') "
                        + "ORDER BY l.source_path LIMIT ?",
                new String[]{full, shortName, Integer.toString(limit)})) {
            while (c.moveToNext()) {
                sources.add(c.getString(0));
            }
        } finally {
            db.close();
        }
        return sources;
    }

    /**
     * Editor-only backlink inspection: never create, migrate or write the
     * private derived index. Refuse a different vault or incomplete scan.
     * Results remain *possible* links, never verified semantic relations.
     */
    public synchronized List<String> verifiedPossibleBacklinksReadOnly(
            final File root, final String relativePath, final int limit) throws IOException {
        if (!databaseFile.isFile()) {
            return Collections.emptyList();
        }
        if (root == null || relativePath == null || relativePath.isEmpty()
                || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid backlink request");
        }
        final SQLiteDatabase db = SQLiteDatabase.openDatabase(databaseFile.getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READONLY);
        try {
            if (!root.getCanonicalPath().equals(getMeta(db, "root"))
                    || parseLong(getMeta(db, "last_scan_ms")) <= 0
                    || "1".equals(getMeta(db, "last_scan_incomplete"))) {
                return Collections.emptyList();
            }
            final String full = KnowledgeMarkdownMetadata.linkKey(relativePath);
            final String shortName = KnowledgeMarkdownMetadata.linkKey(
                    KnowledgeMarkdownMetadata.filenameTitle(relativePath));
            final List<String> sources = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT DISTINCT l.source_path FROM links l "
                            + "JOIN notes n ON n.path=l.source_path "
                            + "WHERE (l.target_key=? OR l.target_key=?) "
                            + "AND n.generation=(SELECT value FROM meta "
                            + "WHERE key='last_scan_generation') "
                            + "ORDER BY l.source_path LIMIT ?",
                    new String[]{full, shortName, Integer.toString(limit)})) {
                while (c.moveToNext()) {
                    sources.add(c.getString(0));
                }
            }
            return sources;
        } finally {
            db.close();
        }
    }

    private static boolean matchesStoredBody(final SQLiteDatabase db, final long rowId,
                                             final String currentText) {
        try (Cursor c = db.rawQuery("SELECT body FROM documents_fts WHERE docid=? LIMIT 1",
                new String[]{Long.toString(rowId)})) {
            return c.moveToFirst()
                    && KnowledgeLlmEvidence.matchesIndexedText(c.getString(0), currentText);
        }
    }

    /** A disappearing or externally edited file cannot confirm a stale snapshot. */
    private static void checkNoteUnchanged(final KnowledgeVaultScanner.Note note)
            throws IOException {
        // The scanner stores canonical files, not their original aliases.
        // Recheck identity as well as size/mtime: a replacement symlink may
        // point to an external or hidden file with identical metadata.
        if (!note.file.getPath().equals(note.file.getCanonicalPath())
                || !note.file.isFile() || note.file.length() != note.sizeBytes
                || note.file.lastModified() != note.modifiedAtMillis) {
            throw new IOException("Source changed during indexing; retry scan");
        }
    }

    private SQLiteDatabase open() {
        final SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(databaseFile, null);
        final int version;
        try (Cursor c = db.rawQuery("PRAGMA user_version", null)) {
            c.moveToFirst();
            version = c.getInt(0);
            if (version > SCHEMA_VERSION) {
                db.close();
                throw new IllegalStateException("Newer knowledge index schema is not supported");
            }
            if (version < 1) {
                db.execSQL("DROP TABLE IF EXISTS links");
                db.execSQL("DROP TABLE IF EXISTS documents_fts");
                db.execSQL("DROP TABLE IF EXISTS notes");
                db.execSQL("DROP TABLE IF EXISTS meta");
            }
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "path TEXT NOT NULL UNIQUE, modified INTEGER NOT NULL, size INTEGER NOT NULL,"
                + "title TEXT NOT NULL, oversized INTEGER NOT NULL, generation TEXT NOT NULL)");
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS documents_fts "
                + "USING fts4(path, title, body, tokenize=unicode61)");
        db.execSQL("CREATE TABLE IF NOT EXISTS links (source_path TEXT NOT NULL,"
                + "target_key TEXT NOT NULL, PRIMARY KEY(source_path, target_key))");
        db.execSQL("CREATE INDEX IF NOT EXISTS links_by_target ON links(target_key)");
        db.execSQL("CREATE TABLE IF NOT EXISTS embedding_notes (path TEXT PRIMARY KEY,"
                + "model_key TEXT NOT NULL, modified INTEGER NOT NULL, size INTEGER NOT NULL,"
                + "dimension INTEGER NOT NULL, chunks INTEGER NOT NULL,"
                + "completed INTEGER NOT NULL, truncated INTEGER NOT NULL,"
                + "chunker_version INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS embedding_chunks (path TEXT NOT NULL,"
                + "chunk INTEGER NOT NULL, offset INTEGER NOT NULL, length INTEGER NOT NULL,"
                + "vector BLOB NOT NULL,"
                + "PRIMARY KEY(path, chunk))");
        db.execSQL("CREATE INDEX IF NOT EXISTS embedding_model ON embedding_notes(model_key)");
        db.execSQL("CREATE TABLE IF NOT EXISTS embedding_lsh (bucket INTEGER NOT NULL,"
                + "path TEXT NOT NULL, chunk INTEGER NOT NULL,"
                + "PRIMARY KEY(bucket, path, chunk))");
        db.execSQL("CREATE INDEX IF NOT EXISTS embedding_lsh_path ON embedding_lsh(path)");
        if (version == 2) {
            // Preserve already generated (potentially costly) v2 embeddings and
            // progressively replace old 3-slice notes only after fresh consent.
            db.beginTransaction();
            try {
                db.execSQL("ALTER TABLE embedding_notes "
                        + "ADD COLUMN completed INTEGER NOT NULL DEFAULT 0");
                db.execSQL("ALTER TABLE embedding_notes "
                        + "ADD COLUMN truncated INTEGER NOT NULL DEFAULT 0");
                db.execSQL("ALTER TABLE embedding_notes "
                        + "ADD COLUMN chunker_version INTEGER NOT NULL DEFAULT 1");
                db.execSQL("UPDATE embedding_notes SET completed=chunks");
                db.execSQL("ALTER TABLE embedding_chunks "
                        + "ADD COLUMN length INTEGER NOT NULL DEFAULT 850");
                try (Cursor old = db.rawQuery(
                        "SELECT path, chunk, vector FROM embedding_chunks", null)) {
                    while (old.moveToNext()) {
                        try {
                            final int[] buckets = KnowledgeEmbeddingLsh.buckets(
                                    KnowledgeEmbeddingVectors.decode(old.getBlob(2)));
                            for (final int bucket : buckets) {
                                db.execSQL("INSERT OR IGNORE INTO embedding_lsh "
                                                + "(bucket,path,chunk) VALUES(?,?,?)",
                                        new Object[]{bucket, old.getString(0), old.getInt(1)});
                            }
                        } catch (IllegalArgumentException invalid) {
                            // A corrupt derived vector is ignored, never proof of a match.
                        }
                    }
                }
                db.execSQL("PRAGMA user_version=3");
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        if (version < 4) {
            // All v1-v3 source rows remain intact. Null seals require a
            // verified backfill during sync before AI evidence is permitted.
            db.beginTransaction();
            try {
                db.execSQL("ALTER TABLE notes ADD COLUMN raw_sha256 BLOB");
                db.execSQL("PRAGMA user_version=4");
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        if (version < 5) {
            // Legacy vectors cannot prove which exact bytes were embedded.
            // Keep their rows for inspection, but exclude them from retrieval
            // until the user explicitly approves rebuilding the embeddings.
            db.beginTransaction();
            try {
                db.execSQL("ALTER TABLE embedding_notes ADD COLUMN source_sha256 BLOB");
                db.execSQL("PRAGMA user_version=" + SCHEMA_VERSION);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        return db;
    }

    private static String getMeta(final SQLiteDatabase db, final String key) {
        try (Cursor c = db.rawQuery("SELECT value FROM meta WHERE key=?", new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    private static int count(final SQLiteDatabase db, final String sql) {
        try (Cursor c = db.rawQuery(sql, null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private static long parseLong(final String text) {
        if (text == null) {
            return 0;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static void setMeta(final SQLiteDatabase db, final String key, final String value) {
        db.execSQL("INSERT OR REPLACE INTO meta(key, value) VALUES(?,?)",
                new Object[]{key, value});
    }

    private static void checkCancelled(final KnowledgeVaultScanner.Cancellation cancellation)
            throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()
                || (cancellation != null && cancellation.isCancelled())) {
            throw new InterruptedIOException("Index update cancelled");
        }
    }
}
