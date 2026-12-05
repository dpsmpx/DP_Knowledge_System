/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;

/** Migration v1 copies files, not vault identities. Refuse an unmapped
 * namespaced workspace instead of silently assigning it to another vault. */
final class KnowledgeWorkspaceMigrationGuard {
    private KnowledgeWorkspaceMigrationGuard() { }

    static boolean isOwnerStagingName(final String name) {
        return name.startsWith("workspace-owner-") && name.endsWith(".tmp");
    }

    static boolean isJournalStagingName(final String name) {
        return name.startsWith("workspace-journal-") && name.endsWith(".tmp");
    }

    private static boolean inTree(final String path, final String root) {
        return path.equals(root) || path.startsWith(root + "/");
    }

    static void requirePortablePath(final String path) throws IOException {
        if (KnowledgeMigrationPackage.PORTABLE_JOURNAL.equals(path)) {
            throw new IOException("Portable journal requires explicit restore mapping");
        }
        final String prefix = "nobackup/";
        if (!path.startsWith(prefix)) return;
        final String relative = path.substring(prefix.length());
        final String first = relative.split("/", 2)[0];
        if (inTree(relative, KnowledgeWorkspaceRoute.NAMESPACES)
                || inTree(relative, KnowledgeWorkspaceRoute.OWNER)
                || inTree(relative, KnowledgeDailyBackupFiles.DIRECTORY)
                || inTree(relative, KnowledgeScopedPeerInbox.DIRECTORY)
                || isOwnerStagingName(first) || isJournalStagingName(first)) {
            throw new IOException("Workspace identity requires explicit migration mapping");
        }
    }

    static void requireLegacyLayout(final File base) throws IOException {
        if (base == null) throw new IOException("Workspace storage unavailable");
        final File canonical = base.getCanonicalFile();
        if (!canonical.isDirectory()) throw new IOException("Workspace storage unavailable");
        for (String name : new String[]{KnowledgeWorkspaceRoute.NAMESPACES,
                KnowledgeWorkspaceRoute.OWNER}) {
            final File entry = new File(canonical, name);
            if (!entry.equals(entry.getCanonicalFile()) || entry.exists()) {
                throw new IOException("Workspace identity requires explicit migration mapping");
            }
        }
    }
}
