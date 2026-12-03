/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;

/** Immutable route for one selected vault. Never follow a changed route.
 * Checks are cooperative, not a lock around bridge execution. Activation and
 * confirmation must still be serialized before production integration. */
final class KnowledgeWorkspaceSession {
    private final File base;
    private final File root;
    private final File workspace;
    private final KnowledgeWorkspaceRoute.Status status;

    private KnowledgeWorkspaceSession(final File base, final File root,
            final KnowledgeWorkspaceRoute.Selection route) {
        this.base = base;
        this.root = root;
        this.workspace = route.workspace;
        this.status = route.status;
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

    String requirePath(final File currentRoot) throws IOException {
        if (!KnowledgeVaultBinding.matches(root, currentRoot)) {
            throw new IOException("Selected vault changed");
        }
        final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(base, root);
        if (route.status != status || !workspace.equals(route.workspace)) {
            throw new IOException("Workspace route changed");
        }
        return workspace.getAbsolutePath();
    }
}
