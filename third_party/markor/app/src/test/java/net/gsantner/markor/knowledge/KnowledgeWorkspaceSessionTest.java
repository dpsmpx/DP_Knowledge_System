/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class KnowledgeWorkspaceSessionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    interface Checked { void run() throws Exception; }

    private static void refuses(final Checked action) throws Exception {
        try {
            action.run();
            fail("Expected refusal");
        } catch (IOException expected) { }
    }

    @Test public void sessionKeepsOriginalRootAndRouteWithoutCreatingDirectory() throws Exception {
        final File base = temp.newFolder("private");
        final File a = temp.newFolder("a");
        final File b = temp.newFolder("b");
        final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.open(base, a);
        final String path = session.requirePath(a);
        assertEquals(path, session.requirePath(new File(a, ".")));
        assertFalse(new File(path).exists());
        refuses(() -> session.requirePath(b));
        assertEquals(0, base.list().length);
    }

    @Test public void scopedRouteNeverSwitchesToNewLegacyAuthority() throws Exception {
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("a");
        final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.open(base, root);
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        Files.write(new File(legacy, "journal").toPath(), new byte[]{1});
        refuses(() -> session.requirePath(root));
        refuses(() -> KnowledgeWorkspaceSession.open(base, root));
        Files.write(new File(base, KnowledgeWorkspaceRoute.OWNER).toPath(),
                KnowledgeWorkspaceRoute.rootKey(root).getBytes(StandardCharsets.US_ASCII));
        refuses(() -> session.requirePath(root));
        assertEquals(legacy.getAbsolutePath(),
                KnowledgeWorkspaceSession.open(base, root).requirePath(root));
    }

    @Test public void missingLegacyMarkerInvalidatesBoundSession() throws Exception {
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("a");
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        final File marker = new File(base, KnowledgeWorkspaceRoute.OWNER);
        Files.write(marker.toPath(), KnowledgeWorkspaceRoute.rootKey(root)
                .getBytes(StandardCharsets.US_ASCII));
        final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.open(base, root);
        assertEquals(legacy.getAbsolutePath(), session.requirePath(root));
        assertTrue(marker.delete());
        refuses(() -> session.requirePath(root));
    }

    @Test public void oldLayoutAndOrdinaryNoteNamesRemainSupported() throws Exception {
        final File base = temp.newFolder("private");
        assertTrue(new File(base, KnowledgeWorkspaceRoute.LEGACY).mkdir());
        KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(base);
        for (String path : new String[]{"nobackup/knowledge_workspace_v1/data/formal/journal.jsonl",
                "notebook/knowledge_workspaces_v2/example.md",
                "nobackup/knowledge_workspaces_v2-other/example",
                "files/knowledge_workspace_v1.owner"}) {
            KnowledgeWorkspaceMigrationGuard.requirePortablePath(path);
        }
    }

    @Test public void newIdentityEntriesAreNotPortable() throws Exception {
        for (String path : new String[]{"nobackup/knowledge_workspace_v1.owner",
                "nobackup/knowledge_workspace_v1.owner/child",
                "nobackup/knowledge_workspaces_v2",
                "nobackup/knowledge_workspaces_v2/hash/data/journal",
                "nobackup/workspace-owner-123.tmp",
                "nobackup/workspace-owner-123.tmp/child",
                "nobackup/workspace-journal-123.tmp",
                "nobackup/workspace-journal-123.tmp/child"}) {
            refuses(() -> KnowledgeWorkspaceMigrationGuard.requirePortablePath(path));
        }
    }

    @Test public void existingOwnerOrNamespaceBlocksUnmappedMigration() throws Exception {
        for (String name : new String[]{KnowledgeWorkspaceRoute.OWNER,
                KnowledgeWorkspaceRoute.NAMESPACES}) {
            final File base = temp.newFolder();
            final File entry = new File(base, name);
            assertTrue(entry.mkdir());
            refuses(() -> KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(base));
            assertTrue(entry.isDirectory());
        }
    }
}
