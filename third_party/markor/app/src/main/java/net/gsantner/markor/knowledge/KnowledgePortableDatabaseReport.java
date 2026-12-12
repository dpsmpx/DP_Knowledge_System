/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONException;

/** Count-only, bounded diagnostic. Passing is never an install authorization. */
final class KnowledgePortableDatabaseReport {
    static final int MAX_FAMILIES = 4;
    interface Diagnostic {
        boolean check(KnowledgePortableDatabasePlan.Family family) throws IOException;
    }
    final int passed, failed, unsupported, budget, derived;
    final int start, next, total;
    private KnowledgePortableDatabaseReport(int p, int f, int u, int b, int d,
            int start, int next, int total) {
        passed = p; failed = f; unsupported = u; budget = b; derived = d;
        this.start = start; this.next = next; this.total = total;
    }

    boolean hasMore() { return next < total; }

    /** Aggregate only contiguous pages from the same foreground diagnostic chain. */
    KnowledgePortableDatabaseReport append(KnowledgePortableDatabaseReport page) throws IOException {
        if (page == null || start != 0 || !hasMore() || page.start != next
                || page.total != total || page.next <= page.start || page.next > total)
            throw new IOException("Noncontiguous diagnostic page");
        return new KnowledgePortableDatabaseReport(passed + page.passed, failed + page.failed,
                unsupported + page.unsupported, budget + page.budget, derived + page.derived,
                0, page.next, total);
    }

    static KnowledgePortableDatabaseReport inspect(Context context, KnowledgeMigrationPackage.Verified verified,
            Uri destination, KnowledgePortableRestorePreview preview, int start, KnowledgeWorkspaceOperations.Access access)
            throws IOException, JSONException {
        if (preview == null || !preview.pending || preview.missingJournal
                || !preview.packageSha.equals(KnowledgePortablePackageBinding.digest(verified)))
            throw new IOException("Completed pending restore required");
        final KnowledgeWorkspaceOperations.Access live = () -> access != null && access.allowed()
                && KnowledgeWorkspaceOperations.isSelectionCurrent(preview.selectionEpoch)
                && !net.gsantner.markor.activity.AppLockManager.needsAuthentication(context);
        return outsideWorkspaceLock(
                () -> verifyPending(context, verified, destination, preview, live),
                () -> {
                    final File cache = context.getCacheDir().getCanonicalFile();
                    return summarize(verified, preview.privateData.databasePlan.families,
                            start, live, family -> {
                                synchronized (KnowledgeWorkspaceOperations.LOCK) {
                                    requirePending(context, destination, preview, live);
                                }
                                // Only authenticated staging and disposable private
                                // scratch copies are touched outside the monitor.
                                if (family.status == KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED) {
                                    return KnowledgePortableDatabaseOffline.check(verified, family, cache, live,
                                            copy -> KnowledgePortableDatabaseOffline.integrityAndSchemaOk(copy, live), null);
                                }
                                return KnowledgePortableWalRecovery.check(verified, family, cache, live,
                                        (copy, expected) -> KnowledgePortableWalRecovery.recoverNative(copy, expected, live), null);
                            });
                },
                () -> verifyPending(context, verified, destination, preview, live));
    }

    private static void verifyPending(Context context, KnowledgeMigrationPackage.Verified verified,
            Uri destination, KnowledgePortableRestorePreview preview, KnowledgeWorkspaceOperations.Access live)
            throws IOException, JSONException {
        requirePending(context, destination, preview, live);
        KnowledgePortableRestoreFinish.requireComplete(preview.notebook, preview.privateData, true);
        preview.recheck(context, verified, destination, live);
        requirePending(context, destination, preview, live);
    }

    private static void requirePending(Context context, Uri destination,
            KnowledgePortableRestorePreview preview, KnowledgeWorkspaceOperations.Access live) throws IOException {
        guard(live);
        final File root = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, live);
        final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(context.getNoBackupFilesDir(), root);
        if (!preview.workspace.equals(workspace.getAbsolutePath())) throw new IOException("Restore route changed");
        final File marker = new File(workspace.getParentFile(), workspace.getName()
                + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, preview.packageSha);
        guard(live);
    }

    interface Boundary { void check() throws IOException, JSONException; }
    interface IsolatedWork<T> { T run() throws IOException, JSONException; }

    /** A result is publishable only after the second locked validation. */
    static <T> T outsideWorkspaceLock(Boundary before, IsolatedWork<T> work, Boundary after)
            throws IOException, JSONException {
        if (KnowledgeWorkspaceOperations.isHeldByCurrentThread())
            throw new IOException("Diagnostic must not inherit workspace monitor");
        synchronized (KnowledgeWorkspaceOperations.LOCK) { before.check(); }
        final T result = work.run();
        synchronized (KnowledgeWorkspaceOperations.LOCK) { after.check(); }
        return result;
    }

    static KnowledgePortableDatabaseReport summarize(KnowledgeMigrationPackage.Verified verified,
            java.util.List<KnowledgePortableDatabasePlan.Family> families,
            int start, KnowledgeWorkspaceOperations.Access access, Diagnostic diagnostic) throws IOException {
        guard(access);
        if (verified == null || families == null || diagnostic == null
                || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format))
            throw new IOException("Authenticated database diagnostic required");
        if (start < 0 || start > families.size()) throw new IOException("Invalid diagnostic cursor");
        final Map<String, Long> sizes = new HashMap<>();
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            guard(access);
            if (entry.bytes < 0 || sizes.put(entry.path, entry.bytes) != null)
                throw new IOException("Invalid database payload inventory");
        }
        int p = 0, f = 0, u = 0, b = 0, d = 0, attempts = 0;
        long remaining = KnowledgePortableDatabaseOffline.MAX_BYTES;
        int next = start;
        for (; next < families.size(); next++) {
            guard(access);
            final KnowledgePortableDatabasePlan.Family family = families.get(next);
            if (family.status == KnowledgePortableDatabasePlan.Status.DERIVED
                    || KnowledgePortableDatabaseSchema.installPolicy(family.base)
                        == KnowledgePortableDatabaseSchema.InstallPolicy.REBUILD_DERIVED) {
                d++; continue;
            }
            final boolean standalone = family.status == KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED;
            final boolean wal = family.status == KnowledgePortableDatabasePlan.Status.RECOVERY_REQUIRED
                    && family.paths.contains(family.base) && family.paths.contains(family.base + "-wal")
                    && !family.paths.contains(family.base + "-journal");
            if (!standalone && !wal) { u++; continue; }
            long bytes = 0;
            boolean over = false;
            for (String path : family.paths) {
                final Long size = sizes.get(path);
                if (size == null) throw new IOException("Database family inventory changed");
                if (size > KnowledgePortableDatabaseOffline.MAX_BYTES - bytes) { over = true; break; }
                bytes += size;
            }
            // Oversized families can never fit in an empty page. Consume them
            // as terminal skips, but leave a temporarily over-budget family
            // at the cursor so the next page can actually attempt it.
            if (over) { b++; continue; }
            if (bytes > remaining || attempts >= MAX_FAMILIES) break;
            remaining -= bytes;
            attempts++;
            try {
                if (diagnostic.check(family)) p++; else f++;
            } catch (IOException refused) {
                // Never expose SQLite exceptions or archived paths. Cancellation
                // is not a family verdict; abort the entire report.
                guard(access);
                f++;
            }
            guard(access);
        }
        guard(access);
        if (next < families.size() && next == start) throw new IOException("Diagnostic cursor did not advance");
        return new KnowledgePortableDatabaseReport(p, f, u, b, d, start, next, families.size());
    }

    private static void guard(KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed())
            throw new IOException("Database diagnostics cancelled");
    }
}
