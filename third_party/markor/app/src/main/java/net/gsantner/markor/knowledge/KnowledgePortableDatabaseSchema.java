/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.os.OperationCanceledException;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/** Diagnostic metadata only. An exact DDL fingerprint is deliberately
 * conservative and is not proof of data compatibility or snapshot provenance. */
final class KnowledgePortableDatabaseSchema {
    static final int MAX_OBJECTS = 4096;
    static final int MAX_SCHEMA_BYTES = 2 * 1024 * 1024;
    enum InstallPolicy { REBUILD_DERIVED, DEFER_UNREGISTERED }

    static final class Fingerprint {
        final long applicationId, userVersion;
        final int objects;
        final String sha256;
        Fingerprint(long applicationId, long userVersion, int objects, String sha256) {
            this.applicationId = applicationId;
            this.userVersion = userVersion;
            this.objects = objects;
            this.sha256 = sha256;
        }

        boolean exactMatch(Fingerprint expected) {
            return expected != null && applicationId == expected.applicationId
                    && userVersion == expected.userVersion && objects == expected.objects
                    && sha256.equals(expected.sha256);
        }
    }

    private KnowledgePortableDatabaseSchema() { }

    /** No persistent SQLite contract has been registered. A matching digest
     * from an archive is not an authoritative application schema. */
    static InstallPolicy installPolicy(String path) {
        if ("nobackup/knowledge_index_v1.sqlite".equals(path)
                || "nobackup/knowledge_index_v1.sqlite-wal".equals(path)
                || "nobackup/knowledge_index_v1.sqlite-shm".equals(path)
                || "nobackup/knowledge_index_v1.sqlite-journal".equals(path)) {
            return InstallPolicy.REBUILD_DERIVED;
        }
        return InstallPolicy.DEFER_UNREGISTERED;
    }

    /** Call only on a verified disposable, standalone diagnostic copy. */
    static Fingerprint inspect(File copy, KnowledgeSqliteDiagnosticCancellation scope) throws IOException {
        scope.check();
        if (copy == null || !copy.isFile() || !copy.equals(copy.getCanonicalFile())
                || !"snapshot.sqlite".equals(copy.getName())
                || copy.length() > KnowledgePortableDatabaseOffline.MAX_BYTES
                || KnowledgePortableDatabasePlan.header(copy, copy.length())
                    != KnowledgePortableDatabasePlan.Header.ROLLBACK_MODE) {
            throw new IOException("Standalone diagnostic copy required");
        }
        final File dir = copy.getParentFile();
        final String[] names = dir.list();
        if (!KnowledgePortableDatabaseOffline.isScratchDirectory(dir)
                || names == null || names.length != 1 || !"snapshot.sqlite".equals(names[0])) {
            throw new IOException("Isolated diagnostic directory required");
        }
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(copy.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, corrupt -> {})) {
            final long appId = scalar(db, "PRAGMA application_id", scope);
            final long version = scalar(db, "PRAGMA user_version", scope);
            final Accumulator acc = new Accumulator(appId, version);
            // No SQL from the archive is executed. Do not query user tables,
            // sqlite_sequence or schema-defined views/triggers.
            try (Cursor cursor = db.rawQuery("SELECT type,name,tbl_name,sql FROM sqlite_master "
                    + "ORDER BY type COLLATE BINARY,name COLLATE BINARY,tbl_name COLLATE BINARY,sql COLLATE BINARY", null, scope.signal())) {
                while (cursor.moveToNext()) {
                    scope.check();
                    acc.add(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                            cursor.isNull(3) ? null : cursor.getString(3));
                }
            }
            scope.check();
            return acc.finish();
        } catch (OperationCanceledException cancelled) {
            throw new IOException("Schema diagnostic cancelled");
        } catch (SQLiteException failure) {
            // Do not leak archived schema text or raw SQLite error messages.
            throw new IOException("Schema diagnostic failed");
        }
    }

    private static long scalar(SQLiteDatabase db, String sql, KnowledgeSqliteDiagnosticCancellation scope) throws IOException {
        try (Cursor c = db.rawQuery(sql, null, scope.signal())) {
            if (!c.moveToFirst() || c.isNull(0)) throw new IOException("Missing schema metadata");
            final long value = c.getLong(0);
            if (c.moveToNext()) throw new IOException("Unexpected schema metadata");
            scope.check();
            return value;
        }
    }

    static final class Accumulator {
        private final MessageDigest digest;
        private final long appId, version;
        private int count, bytes;
        private boolean finished;
        Accumulator(long appId, long version) throws IOException {
            this.appId = appId;
            this.version = version;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException impossible) { throw new IOException("SHA-256 unavailable"); }
            digest.update("dpks.sqlite.schema.v1".getBytes(StandardCharsets.US_ASCII));
            digest.update(ByteBuffer.allocate(16).putLong(appId).putLong(version).array());
        }

        void add(String type, String name, String table, String sql) throws IOException {
            if (finished || count >= MAX_OBJECTS || name == null || table == null
                    || !("table".equals(type) || "index".equals(type)
                        || "view".equals(type) || "trigger".equals(type))) {
                throw new IOException("Unsupported schema object or diagnostic limit");
            }
            for (String value : new String[]{type, name, table, sql}) {
                if (value == null) {
                    digest.update(ByteBuffer.allocate(4).putInt(-1).array());
                    continue;
                }
                if (value.length() > MAX_SCHEMA_BYTES - bytes) throw new IOException("Schema diagnostic size limit");
                final byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
                if (utf8.length > MAX_SCHEMA_BYTES - bytes) throw new IOException("Schema diagnostic size limit");
                bytes += utf8.length;
                digest.update(ByteBuffer.allocate(4).putInt(utf8.length).array());
                digest.update(utf8);
            }
            count++;
        }

        Fingerprint finish() throws IOException {
            if (finished) throw new IOException("Schema digest already finalized");
            finished = true;
            digest.update(ByteBuffer.allocate(4).putInt(count).array());
            final StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) {
                hex.append(Character.forDigit((b >>> 4) & 15, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return new Fingerprint(appId, version, count, hex.toString());
        }
    }
}
