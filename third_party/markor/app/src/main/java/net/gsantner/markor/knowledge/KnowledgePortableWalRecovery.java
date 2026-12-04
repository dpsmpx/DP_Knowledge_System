/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.net.Uri;
import android.os.OperationCanceledException;
import java.io.File;
import java.io.IOException;
import java.util.UUID;
import org.json.JSONException;

/** Worker-only WAL recovery diagnostic. Writes only disposable private cache
 * copies; no output is installed or retained as an approved database.
 * A successful checkpoint does not establish original export consistency. */
final class KnowledgePortableWalRecovery {
    interface Recoverer {
        boolean recover(File copy, KnowledgePortableWalPlan.Result expected) throws IOException;
    }
    private KnowledgePortableWalRecovery() { }

    static boolean inspect(Context context, KnowledgeMigrationPackage.Verified verified,
            Uri destination, KnowledgePortableRestorePreview preview, String familyBase,
            KnowledgeWorkspaceOperations.Access access) throws IOException, JSONException {
        if (preview == null || !preview.pending || preview.missingJournal
                || !preview.packageSha.equals(KnowledgePortablePackageBinding.digest(verified))) {
            throw new IOException("Completed pending restore required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            KnowledgePortableRestoreFinish.requireComplete(preview.notebook, preview.privateData, true);
            preview.recheck(context, verified, destination);
            final File root = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(context.getNoBackupFilesDir(), root);
            if (!preview.workspace.equals(workspace.getAbsolutePath())) throw new IOException("Restore route changed");
            final File marker = new File(workspace.getParentFile(), workspace.getName()
                    + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
            KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, preview.packageSha);
            KnowledgePortableDatabasePlan.Family chosen = null;
            for (KnowledgePortableDatabasePlan.Family family : preview.privateData.databasePlan.families) {
                if (family.base.equals(familyBase)) chosen = family;
            }
            final boolean ok = check(verified, chosen, context.getCacheDir().getCanonicalFile(), access,
                    (copy, expected) -> recoverNative(copy, expected, access), null);
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, preview.packageSha);
            return ok;
        }
    }

    static boolean check(KnowledgeMigrationPackage.Verified verified,
            KnowledgePortableDatabasePlan.Family family, File cache,
            KnowledgeWorkspaceOperations.Access access, Recoverer recoverer,
            KnowledgePortableFileInstall.ExclusiveWriter writer) throws IOException {
        guard(access);
        final KnowledgePortableWalPlan.Result expected = KnowledgePortableWalPlan.inspect(verified, family, access);
        if (recoverer == null || cache == null || !cache.isDirectory()
                || !cache.equals(cache.getCanonicalFile())) throw new IOException("Private diagnostic cache required");
        final File stage = verified.staging.getCanonicalFile();
        if (cache.equals(stage) || cache.getPath().startsWith(stage.getPath() + File.separator))
            throw new IOException("Diagnostic cache must be outside archive staging");
        KnowledgeMigrationPackage.Entry main = null, wal = null;
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            guard(access);
            if (family.base.equals(entry.path)) main = entry;
            if ((family.base + "-wal").equals(entry.path)) wal = entry;
        }
        if (main == null || wal == null) throw new IOException("WAL family unavailable");
        guard(access);
        // The WAL plan bounds all frame page numbers, not only the final
        // commit size. Allow for scratch growth and additional SQLite files.
        KnowledgePortableDatabaseOffline.requireCapacity(cache.getUsableSpace(), main.bytes + wal.bytes,
                KnowledgePortableDatabaseOffline.WAL_EXTRA_BYTES);
        final File scratch = new File(cache, "dpks-db-check-" + UUID.randomUUID());
        guard(access);
        if (!scratch.mkdir()) throw new IOException("Could not create WAL diagnostic directory");
        try (KnowledgePortableDatabaseOffline.Scratch ignored = new KnowledgePortableDatabaseOffline.Scratch(scratch)) {
            if (!scratch.equals(scratch.getCanonicalFile())) throw new IOException("Redirected diagnostic directory");
            final File copy = new File(scratch, "snapshot.sqlite");
            final File log = new File(scratch, "snapshot.sqlite-wal");
            install(verified.stagedFile(main), copy, main, access, writer);
            install(verified.stagedFile(wal), log, wal, access, writer);
            // Never copy archive SHM: SQLite rebuilds its own WAL index.
            guard(access);
            final KnowledgePortableWalPlan.Result copied = KnowledgePortableWalPlan.scan(
                    log, wal.bytes, expected.pageSize, access);
            if (copied.frames != expected.frames || copied.committedPages != expected.committedPages)
                throw new IOException("Copied WAL differs");
            guard(access);
            KnowledgePortableDatabaseOffline.requireCapacity(cache.getUsableSpace(), 0,
                    KnowledgePortableDatabaseOffline.WAL_EXTRA_BYTES);
            final boolean ok = recoverer.recover(copy, expected);
            guard(access);
            final KnowledgePortableWalPlan.Result current = KnowledgePortableWalPlan.inspect(verified, family, access);
            if (current.frames != expected.frames || current.committedPages != expected.committedPages
                    || current.pageSize != expected.pageSize) throw new IOException("WAL family changed");
            if (!ok) return false;
            final String[] names = scratch.list();
            if (names == null || names.length != 1 || !"snapshot.sqlite".equals(names[0])
                    || !copy.isFile() || !copy.equals(copy.getCanonicalFile())
                    || copy.length() != expected.committedPages * expected.pageSize
                    || KnowledgePortableDatabasePlan.header(copy, copy.length())
                        != KnowledgePortableDatabasePlan.Header.ROLLBACK_MODE)
                throw new IOException("Recovered SQLite snapshot not standalone");
            guard(access);
            return true;
        }
    }

    private static void install(File source, File target, KnowledgeMigrationPackage.Entry entry,
            KnowledgeWorkspaceOperations.Access access, KnowledgePortableFileInstall.ExclusiveWriter writer)
            throws IOException {
        final boolean created = writer == null
                ? KnowledgePortableFileInstall.install(source, target, entry, access)
                : KnowledgePortableFileInstall.install(source, target, entry, access, writer);
        if (!created) throw new IOException("WAL diagnostic copy already exists");
    }

    static boolean recoverNative(File copy, KnowledgePortableWalPlan.Result expected,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        try (KnowledgeSqliteDiagnosticCancellation scope = new KnowledgeSqliteDiagnosticCancellation(access)) {
            final boolean ok = recoverNative(copy, expected, scope);
            scope.check();
            return ok;
        }
    }

    private static boolean recoverNative(File copy, KnowledgePortableWalPlan.Result expected,
            KnowledgeSqliteDiagnosticCancellation scope) throws IOException {
        scope.check();
        // Explicit WAL mode, no automatic corruption deletion. If Android has
        // checkpointed or ignored frames before our query, fail closed.
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(copy.getPath(), null,
                SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS
                        | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING, corrupt -> {})) {
            try (Cursor cursor = db.rawQuery("PRAGMA journal_mode", null, scope.signal())) {
                if (!cursor.moveToFirst() || !"wal".equalsIgnoreCase(cursor.getString(0))
                        || cursor.moveToNext()) return false;
            }
            try (Cursor cursor = db.rawQuery("PRAGMA wal_checkpoint(FULL)", null, scope.signal())) {
                if (!cursor.moveToFirst() || cursor.getColumnCount() != 3 || cursor.getInt(0) != 0
                        || cursor.getLong(1) != expected.frames || cursor.getLong(2) != expected.frames
                        || cursor.moveToNext()) return false;
            }
            try (Cursor cursor = db.rawQuery("PRAGMA page_count", null, scope.signal())) {
                if (!cursor.moveToFirst() || cursor.getLong(0) != expected.committedPages
                        || cursor.moveToNext()) return false;
            }
            scope.check();
            db.disableWriteAheadLogging();
            try (Cursor cursor = db.rawQuery("PRAGMA journal_mode=DELETE", null, scope.signal())) {
                if (!cursor.moveToFirst() || !"delete".equalsIgnoreCase(cursor.getString(0))
                        || cursor.moveToNext()) return false;
            }
        } catch (OperationCanceledException cancelled) {
            throw new IOException("WAL diagnostic cancelled");
        } catch (SQLiteException | IllegalStateException failure) {
            scope.check();
            return false;
        }
        // Reopen the closed standalone copy read-only. No schema or row data escapes.
        return KnowledgePortableDatabaseOffline.integrityAndSchemaOk(copy, scope);
    }

    private static void guard(KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed())
            throw new IOException("WAL recovery diagnostic cancelled");
    }
}
