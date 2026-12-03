/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;

/** Immutable route for one selected vault. Never follow a changed route.
 * Worker-only coordinated entry points check the selected root and authority
 * under the same process monitor as the Python bridge and migration. */
final class KnowledgeWorkspaceSession {
    interface RootSelection {
        File current();
    }

    interface Operation<T, E extends Exception> {
        T run(String workspace) throws E;
    }

    private final File base;
    private final File root;
    private final File workspace;
    private final KnowledgeWorkspaceRoute.Status status;
    private final boolean legacyCompatibility;

    private KnowledgeWorkspaceSession(final File base, final File root,
            final KnowledgeWorkspaceRoute.Selection route) {
        this.base = base;
        this.root = root;
        this.workspace = route.workspace;
        this.status = route.status;
        this.legacyCompatibility = false;
    }

    /** Transitional route while the remaining global callers are converted.
     * Captures identity only; no monitor acquisition or writes on the UI thread.
     * Never usable once any new-layout authority is present. */
    static KnowledgeWorkspaceSession captureLegacy(final File privateDirectory,
            final File selectedRoot) {
        return new KnowledgeWorkspaceSession(KnowledgeVaultBinding.capture(privateDirectory),
                KnowledgeVaultBinding.capture(selectedRoot));
    }

    private KnowledgeWorkspaceSession(final File base, final File root) {
        this.base = base;
        this.root = root;
        this.workspace = base == null ? null : new File(base, KnowledgeWorkspaceRoute.LEGACY);
        this.status = null;
        this.legacyCompatibility = true;
    }

    static KnowledgeWorkspaceSession open(final File privateDirectory,
            final File selectedRoot) throws IOException {
        if (privateDirectory == null) throw new IOException("Workspace storage unavailable");
        final File base = privateDirectory.getCanonicalFile();
        final File root = KnowledgeVaultBinding.capture(selectedRoot);
        final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(base, root);
        if (route.workspace == null) throw new IOException("Workspace route unavailable");
        return new KnowledgeWorkspaceSession(base, root, route);
    }

    /** The caller supplies its previously captured canonical root, not a new
     * selection obtained after a queued operation starts. No directory writes. */
    static KnowledgeWorkspaceSession openSelected(final File privateDirectory,
            final File expectedRoot, final RootSelection selection) throws IOException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            if (selection == null || !KnowledgeVaultBinding.matches(expectedRoot, selection.current())) {
                throw new IOException("Selected vault changed before activation");
            }
            return open(privateDirectory, expectedRoot);
        }
    }

    /** Revalidate after waiting for the shared monitor, then keep the monitor
     * through the complete synchronous operation. The callback must not retain
     * the path or enqueue another task. A preference change during the call
     * does not roll back an already committed write to the pinned workspace. */
    <T, E extends Exception> T withPath(final RootSelection selection,
            final Operation<T, E> operation) throws IOException, E {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            if (selection == null || operation == null) {
                throw new IOException("Workspace operation unavailable");
            }
            return operation.run(requirePath(selection.current()));
        }
    }

    String requirePath(final File currentRoot) throws IOException {
        if (!KnowledgeVaultBinding.matches(root, currentRoot)) {
            throw new IOException("Selected vault changed");
        }
        if (legacyCompatibility) {
            KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(base);
            if (workspace == null || !workspace.equals(workspace.getCanonicalFile())
                    || (workspace.exists() && !workspace.isDirectory())) {
                throw new IOException("Legacy workspace unavailable");
            }
            return workspace.getAbsolutePath();
        }
        final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(base, root);
        if (route.status != status || !workspace.equals(route.workspace)) {
            throw new IOException("Workspace route changed");
        }
        return workspace.getAbsolutePath();
    }
}
