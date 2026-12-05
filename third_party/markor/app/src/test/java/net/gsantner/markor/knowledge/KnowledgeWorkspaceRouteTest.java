/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNoException;
import static net.gsantner.markor.knowledge.KnowledgeWorkspaceRoute.Status.*;

public class KnowledgeWorkspaceRouteTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void freshRootsGetDistinctStableNamespacesWithoutCreatingFiles() throws Exception {
        final File base = temporary.newFolder("private");
        final File a = temporary.newFolder("vault");
        final File b = temporary.newFolder("vault-other");
        final KnowledgeWorkspaceRoute.Selection first = KnowledgeWorkspaceRoute.inspect(base, a);
        final KnowledgeWorkspaceRoute.Selection second = KnowledgeWorkspaceRoute.inspect(base, b);
        assertEquals(SCOPED, first.status);
        assertEquals(SCOPED, second.status);
        assertNotEquals(first.workspace, second.workspace);
        assertEquals(first.workspace, KnowledgeWorkspaceRoute.inspect(base, new File(a, ".")).workspace);
        assertEquals(new File(base, KnowledgeWorkspaceRoute.NAMESPACES), first.workspace.getParentFile());
        assertTrue(first.workspace.getName().matches("[0-9a-f]{64}"));
        assertEquals(0, base.list().length);
    }

    @Test public void existingLegacyDataCannotBeSilentlyClaimed() throws Exception {
        final File base = temporary.newFolder("private");
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        final File journal = new File(legacy, "existing");
        Files.write(journal.toPath(), new byte[]{1, 2, 3});
        final File a = temporary.newFolder("vault");
        final File b = temporary.newFolder("other");
        for (File root : new File[]{a, b}) {
            final KnowledgeWorkspaceRoute.Selection result = KnowledgeWorkspaceRoute.inspect(base, root);
            assertEquals(LEGACY_UNBOUND, result.status);
            assertNull(result.workspace);
        }
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(journal.toPath()));
        assertFalse(new File(base, KnowledgeWorkspaceRoute.OWNER).exists());
        assertFalse(new File(base, KnowledgeWorkspaceRoute.NAMESPACES).exists());
    }

    @Test public void explicitBindingRoutesOnlyExactOwnerAndNeverMovesLegacyData() throws Exception {
        final File base = temporary.newFolder("private");
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        final File a = temporary.newFolder("vault");
        final File b = temporary.newFolder("other");
        final File marker = new File(base, KnowledgeWorkspaceRoute.OWNER);
        Files.write(marker.toPath(), KnowledgeWorkspaceRoute.rootKey(a).getBytes(StandardCharsets.US_ASCII));
        assertEquals(LEGACY_BOUND, KnowledgeWorkspaceRoute.inspect(base, a).status);
        assertEquals(legacy, KnowledgeWorkspaceRoute.inspect(base, a).workspace);
        assertEquals(SCOPED, KnowledgeWorkspaceRoute.inspect(base, b).status);
        assertTrue(legacy.isDirectory());
        final File competing = new File(new File(base, KnowledgeWorkspaceRoute.NAMESPACES),
                KnowledgeWorkspaceRoute.rootKey(a));
        assertTrue(competing.mkdirs());
        assertEquals(UNAVAILABLE, KnowledgeWorkspaceRoute.inspect(base, a).status);
    }

    @Test public void malformedBindingAndOverlappingRootsFailClosed() throws Exception {
        final File base = temporary.newFolder("private");
        final File root = temporary.newFolder("vault");
        final File marker = new File(base, KnowledgeWorkspaceRoute.OWNER);
        Files.write(marker.toPath(), "invalid".getBytes(StandardCharsets.US_ASCII));
        assertEquals(UNAVAILABLE, KnowledgeWorkspaceRoute.inspect(base, root).status);
        assertTrue(marker.delete());
        assertEquals(UNAVAILABLE, KnowledgeWorkspaceRoute.inspect(base, temporary.getRoot()).status);
        assertEquals(UNAVAILABLE, KnowledgeWorkspaceRoute.inspect(base, base).status);
        assertEquals(UNAVAILABLE, KnowledgeWorkspaceRoute.inspect(base, null).status);
    }

    @Test public void pendingRestoreBlocksOnlyItsRootEvenBeforeWorkspaceExists() throws Exception {
        final File base = temporary.newFolder("private");
        final File a = temporary.newFolder("vault");
        final File b = temporary.newFolder("other");
        final File workspace = KnowledgeWorkspaceRoute.inspect(base, a).workspace;
        assertTrue(workspace.getParentFile().mkdir());
        final File pending = new File(workspace.getParentFile(),
                workspace.getName() + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        assertTrue(pending.createNewFile());
        assertEquals(RESTORE_PENDING, KnowledgeWorkspaceRoute.inspect(base, a).status);
        assertNull(KnowledgeWorkspaceRoute.inspect(base, a).workspace);
        assertFalse(workspace.exists());
        assertEquals(SCOPED, KnowledgeWorkspaceRoute.inspect(base, b).status);
        assertTrue(workspace.mkdir());
        assertEquals(RESTORE_PENDING, KnowledgeWorkspaceRoute.inspect(base, a).status);
        assertTrue(pending.delete());
        assertEquals(SCOPED, KnowledgeWorkspaceRoute.inspect(base, a).status);
    }

    @Test public void recoveryPathCannotBypassLegacyConflict() throws Exception {
        final File base = temporary.newFolder("private");
        final File root = temporary.newFolder("vault");
        final File workspace = KnowledgeWorkspaceRoute.inspect(base, root).workspace;
        assertTrue(workspace.getParentFile().mkdir());
        final File pending = new File(workspace.getParentFile(),
                workspace.getName() + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        assertTrue(pending.createNewFile());
        assertEquals(workspace, KnowledgeWorkspaceRoute.pendingRecoveryPath(base, root));
        assertNull(KnowledgeWorkspaceRoute.inspect(base, root).workspace);
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        Files.write(new File(legacy, "existing").toPath(), new byte[]{1});
        try {
            KnowledgeWorkspaceRoute.pendingRecoveryPath(base, root);
            fail("unbound legacy authority must block recovery");
        } catch (java.io.IOException expected) { }
        assertTrue(pending.isFile());
    }

    @Test public void redirectedWorkspaceDirectoryFailsClosed() throws Exception {
        final File base = temporary.newFolder("private");
        final File root = temporary.newFolder("vault");
        final File outside = temporary.newFolder("outside");
        try {
            Files.createSymbolicLink(new File(base, KnowledgeWorkspaceRoute.NAMESPACES).toPath(), outside.toPath());
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException unavailable) {
            assumeNoException(unavailable);
        }
        assertEquals(UNAVAILABLE, KnowledgeWorkspaceRoute.inspect(base, root).status);
        assertEquals(0, outside.list().length);
    }
}
