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
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.json.JSONException;

/** Worker-only diagnostic of a single authenticated, standalone SQLite file.
 * No live database handle, no recovery of sidecars, no installation approval.
 * Integrity checks do not prove export snapshot consistency or app schema compatibility. */
final class KnowledgePortableDatabaseOffline {
    static final long MAX_BYTES = 128L * 1024 * 1024;
    // Headroom is advisory, not a reservation or a hard SQLite temp-file quota.
    static final long FREE_RESERVE = 16L * 1024 * 1024;
    static final long WAL_EXTRA_BYTES = 2L * MAX_BYTES;
    private static final Object SCRATCH_LOCK = new Object();
    private static final Set<File> ACTIVE_CHECKS = new HashSet<>();
    interface Inspector { boolean integrityOk(File copy) throws IOException; }

    static void requireCapacity(long available, long copies, long extra) throws IOException {
        if (copies < 0 || copies > MAX_BYTES || extra < 0 || extra > WAL_EXTRA_BYTES
                || available < FREE_RESERVE + copies + extra)
            throw new IOException("Insufficient private diagnostic storage");
    }
    private KnowledgePortableDatabaseOffline() { }

    static boolean inspect(Context context, KnowledgeMigrationPackage.Verified verified,
            Uri destination, KnowledgePortableRestorePreview preview, String familyBase,
            KnowledgeWorkspaceOperations.Access access) throws IOException, JSONException {
        if (preview == null || !preview.pending || preview.missingJournal
                || !preview.packageSha.equals(KnowledgePortablePackageBinding.digest(verified, access))) {
            throw new IOException("Completed pending restore required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            KnowledgePortableRestoreFinish.requireComplete(preview.notebook, preview.privateData, true);
            preview.recheck(context, verified, destination, access);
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
                    copy -> integrityAndSchemaOk(copy, access), null);
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, preview.packageSha);
            return ok;
        }
    }

    static boolean check(KnowledgeMigrationPackage.Verified verified,
            KnowledgePortableDatabasePlan.Family family, File cache,
            KnowledgeWorkspaceOperations.Access access, Inspector inspector,
            KnowledgePortableFileInstall.ExclusiveWriter writer) throws IOException {
        requireAccess(access);
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)
                || family == null || family.status != KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED
                || family.paths.size() != 1 || !family.base.equals(family.paths.get(0))
                || inspector == null || cache == null || !cache.isDirectory()
                || !cache.equals(cache.getCanonicalFile())
                || !KnowledgeMigrationPackage.validPath(family.base)
                || !(family.base.startsWith("files/") || family.base.startsWith("nobackup/")
                    || family.base.startsWith("databases/") || family.base.startsWith("trained/")
                    || family.base.startsWith("external/"))) {
            throw new IOException("Standalone SQLite diagnostic required");
        }
        KnowledgeMigrationPackage.Entry main = null;
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            requireAccess(access);
            if (family.base.equals(entry.path)) {
                if (main != null) throw new IOException("Duplicate SQLite payload");
                main = entry;
            }
            final String lower = entry.path.toLowerCase(Locale.ROOT);
            final String base = family.base.toLowerCase(Locale.ROOT);
            if (lower.equals(base + "-wal") || lower.equals(base + "-shm") || lower.equals(base + "-journal")) {
                throw new IOException("SQLite sidecars require separate recovery");
            }
        }
        if (main == null || main.bytes < 512 || main.bytes > MAX_BYTES) {
            throw new IOException("SQLite diagnostic size limit or missing payload");
        }
        final File source = verified.stagedFile(main);
        if (!KnowledgePortableNotebookPlan.matches(source, main, access)
                || KnowledgePortableDatabasePlan.header(source, main.bytes)
                    != KnowledgePortableDatabasePlan.Header.ROLLBACK_MODE) {
            throw new IOException("Standalone SQLite payload changed");
        }
        final File stage = verified.staging.getCanonicalFile();
        if (cache.equals(stage) || cache.getPath().startsWith(stage.getPath() + File.separator)) {
            throw new IOException("Diagnostic cache must be outside archive staging");
        }
        requireAccess(access);
        requireCapacity(cache.getUsableSpace(), main.bytes, 0);
        requireAccess(access);
        try (Scratch ignored = Scratch.create(cache)) {
            final File scratch = ignored.directory;
            requireAccess(access);
            if (!scratch.equals(scratch.getCanonicalFile())) throw new IOException("Redirected diagnostic directory");
            final File copy = new File(scratch, "snapshot.sqlite");
            final boolean created = writer == null
                    ? KnowledgePortableFileInstall.install(source, copy, main, access)
                    : KnowledgePortableFileInstall.install(source, copy, main, access, writer);
            if (!created) throw new IOException("SQLite diagnostic copy already exists");
            requireAccess(access);
            requireCapacity(cache.getUsableSpace(), 0, 0);
            final boolean ok = inspector.integrityOk(copy);
            requireAccess(access);
            if (!KnowledgePortableNotebookPlan.matches(copy, main, access)
                    || !KnowledgePortableNotebookPlan.matches(source, main, access)) {
                throw new IOException("SQLite diagnostic bytes changed");
            }
            final String[] names = scratch.list();
            if (names == null || names.length != 1 || !"snapshot.sqlite".equals(names[0])) {
                throw new IOException("Unexpected SQLite diagnostic sidecars");
            }
            return ok;
        }
    }

    static boolean integrityAndSchemaOk(File copy, KnowledgeWorkspaceOperations.Access access) throws IOException {
        try (KnowledgeSqliteDiagnosticCancellation scope = new KnowledgeSqliteDiagnosticCancellation(access)) {
            return integrityAndSchemaOk(copy, scope);
        }
    }

    static boolean integrityAndSchemaOk(File copy, KnowledgeSqliteDiagnosticCancellation scope) throws IOException {
        if (!integrityOk(copy, scope)) return false;
        KnowledgePortableDatabaseSchema.inspect(copy, scope);
        scope.check();
        return true;
    }

    private static boolean integrityOk(File copy, KnowledgeSqliteDiagnosticCancellation scope) throws IOException {
        scope.check();
        // Override Android's default corruption handler, which may delete a DB.
        // Never return or log raw SQLite error rows, schema names or user data.
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(copy.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, corrupt -> {});
             Cursor cursor = db.rawQuery("PRAGMA integrity_check(1)", null, scope.signal())) {
            final boolean ok = cursor.moveToFirst() && "ok".equals(cursor.getString(0)) && !cursor.moveToNext();
            scope.check();
            return ok;
        } catch (OperationCanceledException cancelled) {
            throw new IOException("SQLite diagnostic cancelled");
        } catch (SQLiteException failure) {
            scope.check();
            return false;
        }
    }

    private static void requireAccess(KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed()) {
            throw new IOException("SQLite diagnostic cancelled");
        }
    }

    static boolean isScratchDirectory(File dir) throws IOException {
        return dir != null && dir.getName().matches(
                "dpks-db-check-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                && dir.isDirectory() && dir.equals(dir.getCanonicalFile());
    }

    private static boolean isScratchFile(File child) throws IOException {
        final String name = child.getName();
        return ("snapshot.sqlite".equals(name) || "snapshot.sqlite-wal".equals(name)
                || "snapshot.sqlite-shm".equals(name) || "snapshot.sqlite-journal".equals(name))
                && child.isFile() && child.equals(child.getCanonicalFile());
    }

    /** Validate the whole directory before removing even one entry. */
    private static File[] validatedChildren(File directory) throws IOException {
        if (!isScratchDirectory(directory)) throw new IOException("Unrecognized diagnostic directory");
        final File[] children = directory.listFiles();
        if (children == null) throw new IOException("SQLite diagnostic cleanup unavailable");
        for (File child : children) {
            if (!isScratchFile(child)) throw new IOException("Unrecognized diagnostic file");
        }
        return children;
    }

    private static boolean oldEnough(File file, long now) {
        final long modified = file.lastModified();
        return modified > 0 && now >= modified && now - modified >= 12L * 60 * 60 * 1000;
    }

    /** Worker-only stale scratch cleanup; never waits for native SQLite under
     * the workspace monitor. Active leases are excluded even if the clock jumps. */
    static void purgeOldChecks(File cache, long now) {
        synchronized (SCRATCH_LOCK) {
            try {
                if (cache == null || !cache.equals(cache.getCanonicalFile())) return;
                final File[] dirs = cache.listFiles();
                if (dirs == null) return;
                for (File dir : dirs) {
                    try {
                        if (ACTIVE_CHECKS.contains(dir) || !isScratchDirectory(dir) || !oldEnough(dir, now)) continue;
                        final File[] children = validatedChildren(dir);
                        boolean safe = true;
                        for (File child : children) {
                            if (!oldEnough(child, now)) { safe = false; break; }
                        }
                        if (safe) new Scratch(dir).close();
                    } catch (IOException ignored) {
                        // Preserve unrecognized directories and continue with other candidates.
                    }
                }
            } catch (IOException ignored) { }
        }
    }

    static final class Scratch implements AutoCloseable {
        final File directory;
        private final boolean registered;
        private boolean closed;
        Scratch(File directory) { this(directory, false); }
        private Scratch(File directory, boolean registered) {
            this.directory = directory;
            this.registered = registered;
        }

        static Scratch create(File cache) throws IOException {
            synchronized (SCRATCH_LOCK) {
                if (!ACTIVE_CHECKS.isEmpty()) throw new IOException("SQLite diagnostic already active");
                if (cache == null || !cache.isDirectory() || !cache.equals(cache.getCanonicalFile()))
                    throw new IOException("Private diagnostic cache required");
                final File dir = new File(cache, "dpks-db-check-" + UUID.randomUUID());
                if (!dir.mkdir()) throw new IOException("Could not create SQLite diagnostic directory");
                ACTIVE_CHECKS.add(dir);
                return new Scratch(dir, true);
            }
        }

        @Override public void close() throws IOException {
            synchronized (SCRATCH_LOCK) {
                if (closed) return;
                if (!registered && ACTIVE_CHECKS.contains(directory))
                    throw new IOException("Active diagnostic cleanup refused");
                closed = true;
                try {
                    final File[] children = validatedChildren(directory);
                    for (File child : children) {
                        // Recheck each path; never traverse nested directories or links.
                        if (!isScratchDirectory(directory) || !isScratchFile(child) || !child.delete())
                            throw new IOException("SQLite diagnostic cleanup incomplete");
                    }
                    if (!isScratchDirectory(directory) || !directory.delete())
                        throw new IOException("SQLite diagnostic cleanup incomplete");
                } finally {
                    if (registered) ACTIVE_CHECKS.remove(directory);
                }
            }
        }
    }
}
