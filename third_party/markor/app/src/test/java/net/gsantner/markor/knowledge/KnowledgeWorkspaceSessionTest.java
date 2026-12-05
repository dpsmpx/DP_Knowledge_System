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

    @Test public void coordinatedActivationAndOperationCheckSelectionInsideMonitor() throws Exception {
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("root");
        final KnowledgeWorkspaceSession.RootSelection selected = () -> {
            assertTrue(Thread.holdsLock(KnowledgeWorkspaceOperations.LOCK));
            return root;
        };
        final KnowledgeWorkspaceSession session =
                KnowledgeWorkspaceSession.openSelected(base, root, KnowledgeWorkspaceOperations.selectionEpoch(), selected);
        final String result = session.withPath(selected, path -> {
            assertTrue(Thread.holdsLock(KnowledgeWorkspaceOperations.LOCK));
            assertFalse(new File(path).exists());
            return path;
        });
        assertEquals(session.requirePath(root), result);
        assertEquals(0, base.list().length);
    }

    @Test public void queuedSelectionChangeNeverInvokesOperation() throws Exception {
        final File base = temp.newFolder("private");
        final File a = temp.newFolder("a");
        final File b = temp.newFolder("b");
        final java.util.concurrent.atomic.AtomicReference<File> selected =
                new java.util.concurrent.atomic.AtomicReference<>(a);
        final KnowledgeWorkspaceSession session =
                KnowledgeWorkspaceSession.openSelected(base, a, KnowledgeWorkspaceOperations.selectionEpoch(), selected::get);
        final java.util.concurrent.ExecutorService worker =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            final java.util.concurrent.Future<Boolean> result;
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                result = worker.submit(() -> {
                    try {
                        session.withPath(selected::get, path -> {
                            fail("Stale operation must never execute");
                            return path;
                        });
                        return false;
                    } catch (IOException expected) {
                        return true;
                    }
                });
                selected.set(b);
            }
            assertTrue(result.get(5, java.util.concurrent.TimeUnit.SECONDS));
            refuses(() -> KnowledgeWorkspaceSession.openSelected(base, a, KnowledgeWorkspaceOperations.selectionEpoch(), selected::get));
            assertEquals(0, base.list().length);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void changedAuthorityBlocksCoordinatedOperation() throws Exception {
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("root");
        final KnowledgeWorkspaceSession session =
                KnowledgeWorkspaceSession.openSelected(base, root, KnowledgeWorkspaceOperations.selectionEpoch(), () -> root);
        final File namespaces = new File(base, KnowledgeWorkspaceRoute.NAMESPACES);
        assertTrue(namespaces.mkdir());
        final File pending = new File(namespaces, KnowledgeWorkspaceRoute.rootKey(root)
                + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        assertTrue(pending.createNewFile());
        refuses(() -> session.withPath(() -> root, path -> {
            fail("Pending restore must never grant normal workspace access");
            return path;
        }));
        assertTrue(pending.isFile());
    }

    @Test public void operationFailurePropagatesAndReleasesMonitor() throws Exception {
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("root");
        final KnowledgeWorkspaceSession session =
                KnowledgeWorkspaceSession.openSelected(base, root, KnowledgeWorkspaceOperations.selectionEpoch(), () -> root);
        final IllegalStateException failure = new IllegalStateException("synthetic");
        try {
            session.withPath(() -> root, path -> { throw failure; });
            fail("Operation failure must propagate");
        } catch (IllegalStateException actual) {
            assertSame(failure, actual);
        }
        assertFalse(Thread.holdsLock(KnowledgeWorkspaceOperations.LOCK));
        assertEquals(session.requirePath(root), session.withPath(() -> root, path -> path));
    }

    @Test public void transitionalLegacySessionRetainsJournalAndRejectsChangedRoot() throws Exception {
        final File base = temp.newFolder("private");
        final File a = temp.newFolder("a");
        final File b = temp.newFolder("b");
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        final File journal = new File(legacy, "journal");
        Files.write(journal.toPath(), new byte[]{7});
        final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.captureLegacy(base, a);
        assertEquals(legacy.getAbsolutePath(), session.withPath(() -> a, path -> path));
        refuses(() -> session.withPath(() -> b, path -> {
            fail("Changed root must not reach legacy journal");
            return path;
        }));
        assertArrayEquals(new byte[]{7}, Files.readAllBytes(journal.toPath()));
        assertEquals(1, base.list().length);
    }

    @Test public void transitionalLegacySessionCannotBypassNewAuthority() throws Exception {
        for (String name : new String[]{KnowledgeWorkspaceRoute.OWNER,
                KnowledgeWorkspaceRoute.NAMESPACES}) {
            final File base = temp.newFolder();
            final File root = temp.newFolder();
            final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.captureLegacy(base, root);
            assertFalse(new File(base, KnowledgeWorkspaceRoute.LEGACY).exists());
            assertTrue(new File(base, name).createNewFile());
            refuses(() -> session.withPath(() -> root, path -> {
                fail("New authority must not reach legacy journal");
                return path;
            }));
            assertFalse(new File(base, KnowledgeWorkspaceRoute.LEGACY).exists());
        }
    }

    @Test public void transitionalLegacySessionRejectsMissingIdentityAndInvalidPath() throws Exception {
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("root");
        final KnowledgeWorkspaceSession missing = KnowledgeWorkspaceSession.captureLegacy(base, null);
        refuses(() -> missing.withPath(() -> root, path -> path));
        assertTrue(new File(base, KnowledgeWorkspaceRoute.LEGACY).createNewFile());
        final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.captureLegacy(base, root);
        refuses(() -> session.withPath(() -> root, path -> path));
    }

    @Test public void deferredSelectedSessionRejectsUnboundAndPinsConfirmedRoute() throws Exception {
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("root");
        final File other = temp.newFolder("other");
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        Files.write(new File(legacy, "journal").toPath(), new byte[]{7});
        final KnowledgeWorkspaceSession session = KnowledgeWorkspaceSession.captureSelected(
                base, root, KnowledgeWorkspaceOperations.selectionEpoch());
        refuses(() -> session.withPath(() -> root, path -> {
            fail("Unbound journal must not be used"); return path;
        }));
        Files.write(new File(base, KnowledgeWorkspaceRoute.OWNER).toPath(),
                KnowledgeWorkspaceRoute.rootKey(root).getBytes(StandardCharsets.US_ASCII));
        assertEquals(legacy.getAbsolutePath(), session.withPath(() -> root, path -> path));
        final KnowledgeWorkspaceSession isolated = KnowledgeWorkspaceSession.captureSelected(
                base, other, KnowledgeWorkspaceOperations.selectionEpoch());
        final String path = isolated.withPath(() -> other, value -> value);
        assertNotEquals(legacy.getAbsolutePath(), path);
        assertFalse(new File(path).exists());
        assertTrue(new File(base, KnowledgeWorkspaceRoute.OWNER).delete());
        refuses(() -> session.withPath(() -> root, value -> value));
        refuses(() -> isolated.withPath(() -> other, value -> value));
        assertArrayEquals(new byte[]{7}, Files.readAllBytes(new File(legacy, "journal").toPath()));
    }

}
