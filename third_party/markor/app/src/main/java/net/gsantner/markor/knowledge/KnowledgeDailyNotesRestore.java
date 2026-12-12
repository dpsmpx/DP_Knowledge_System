/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;

/** Authenticated notes-only backup restore, deliberately separate from journal activation. */
final class KnowledgeDailyNotesRestore {
    private KnowledgeDailyNotesRestore() { }

    static final class Preview {
        final File root, workspace;
        final String rootKey, packageSha;
        final long epoch;
        final KnowledgeWorkspaceRoute.Status route;
        final KnowledgePortableNotebookPlan notes;
        private Preview(File root, String rootKey, String packageSha, long epoch,
                KnowledgeWorkspaceRoute.Selection route, KnowledgePortableNotebookPlan notes) {
            this.root = root;
            this.rootKey = rootKey;
            this.packageSha = packageSha;
            this.epoch = epoch;
            this.route = route.status;
            this.workspace = route.workspace;
            this.notes = notes;
        }
    }

    static final class Result {
        final int written, retained;
        Result(int written, int retained) { this.written = written; this.retained = retained; }
    }

    private static KnowledgeWorkspaceRoute.Selection requireRoute(File base, File root, String rootKey,
            long epoch, KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        KnowledgePortableWorkspacePlan.requireEpoch(epoch);
        if (!KnowledgeWorkspaceOperations.isHeldByCurrentThread() || root == null
                || !root.equals(root.getCanonicalFile())
                || !KnowledgeWorkspaceRoute.rootKey(root).equals(rootKey))
            throw new IOException("Notes restore scope changed");
        final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(base, root);
        if ((route.status != KnowledgeWorkspaceRoute.Status.SCOPED
                && route.status != KnowledgeWorkspaceRoute.Status.LEGACY_BOUND) || route.workspace == null)
            throw new IOException("Notes restore requires an available workspace route");
        return route;
    }

    static Preview inspect(KnowledgeMigrationPackage.Verified stage, File base, File root, String rootKey,
            long epoch, KnowledgeWorkspaceOperations.Access access) throws IOException {
        final KnowledgeWorkspaceRoute.Selection route = requireRoute(base, root, rootKey, epoch, access);
        if (stage == null || !stage.dailyBackup || !stage.dailyNotesOnly)
            throw new IOException("Authenticated notes-only backup required");
        for (KnowledgeMigrationPackage.Entry entry : stage.entries) {
            if (!entry.path.startsWith("notebook/") || !"open".equals(entry.kind))
                throw new IOException("Unexpected notes-only payload");
        }
        final String digest = KnowledgePortablePackageBinding.digest(stage, access);
        final KnowledgePortableNotebookPlan notes = KnowledgePortableNotebookPlan.inspect(stage, root, access);
        final Preview preview = new Preview(root, rootKey, digest, epoch, route, notes);
        requirePinned(base, root, preview, access);
        return preview;
    }

    private static void requirePinned(File base, File root, Preview preview,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        final KnowledgeWorkspaceRoute.Selection route = requireRoute(base, root, preview.rootKey, preview.epoch, access);
        if (!root.equals(preview.root) || route.status != preview.route || !route.workspace.equals(preview.workspace))
            throw new IOException("Notes restore destination changed");
    }

    static Result install(KnowledgeMigrationPackage.Verified stage, File base, File root, Preview preview,
            boolean confirmed, KnowledgeWorkspaceOperations.Access access,
            KnowledgePortableFileInstall.ExclusiveWriter writer) throws IOException {
        if (!confirmed || preview == null) throw new IOException("Notes restore confirmation required");
        requirePinned(base, root, preview, access);
        final Preview current = inspect(stage, base, root, preview.rootKey, preview.epoch, access);
        if (!preview.packageSha.equals(current.packageSha) || current.notes.conflicts != 0)
            throw new IOException("Notes restore package changed or conflicts exist");
        preview.notes.requireUnchanged(current.notes);
        final KnowledgeWorkspaceOperations.Access live = () -> {
            try { requirePinned(base, root, preview, access); return true; }
            catch (IOException denied) { return false; }
        };
        int written = 0, retained = 0;
        for (KnowledgePortableNotebookPlan.Item item : current.notes.items) {
            KnowledgeWorkspaceOperations.requireReadAccess(live);
            final File source = stage.stagedFile(item.entry), target = new File(root, item.relative);
            final boolean added = writer == null
                    ? KnowledgePortableFileInstall.install(source, target, item.entry, live)
                    : KnowledgePortableFileInstall.install(source, target, item.entry, live, writer);
            if (added) written++; else retained++;
        }
        final KnowledgePortableNotebookPlan complete = KnowledgePortableNotebookPlan.inspect(stage, root, live);
        current.notes.requireCompatible(complete, true);
        if (complete.missing != 0 || complete.conflicts != 0)
            throw new IOException("Notes restore incomplete");
        requirePinned(base, root, preview, access);
        return new Result(written, retained);
    }
}
