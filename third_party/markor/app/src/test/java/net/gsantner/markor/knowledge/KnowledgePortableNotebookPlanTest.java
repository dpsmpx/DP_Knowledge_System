/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgePortableNotebookPlanTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File stage, root;
    private final List<KnowledgeMigrationPackage.Entry> entries = new ArrayList<>();

    private void setup() throws Exception {
        stage = temp.newFolder("stage").getCanonicalFile();
        root = temp.newFolder("notebook").getCanonicalFile();
    }

    private static void write(final File file, final byte[] bytes) throws IOException {
        if (!file.getParentFile().isDirectory() && !file.getParentFile().mkdirs()) {
            throw new IOException("Fixture directory unavailable");
        }
        Files.write(file.toPath(), bytes);
    }

    private void add(final String path, final String text) throws Exception {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        write(new File(stage, path), bytes);
        final StringBuilder hash = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            hash.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        }
        entries.add(new KnowledgeMigrationPackage.Entry(path, "open", bytes.length, hash.toString()));
    }

    private KnowledgePortableNotebookPlan inspect() throws IOException {
        return KnowledgePortableNotebookPlan.inspect(new KnowledgeMigrationPackage.Verified(
                stage, entries, 0, KnowledgeMigrationPackage.WORKSPACE_FORMAT), root, () -> true);
    }

    private interface Checked { void run() throws Exception; }
    private static void rejects(final Checked action) throws Exception {
        try {
            action.run();
            fail("Expected refusal");
        } catch (IOException expected) { }
    }

    @Test public void classifyExactMissingAndDifferentSameLengthFilesWithoutWriting() throws Exception {
        setup();
        add("notebook/nested/same.md", "same");
        add("notebook/new/missing.md", "new");
        add("notebook/conflict.md", "abcd");
        add("standalone/todo.txt", "todo");
        write(new File(root, "nested/same.md"), "same".getBytes(StandardCharsets.UTF_8));
        write(new File(root, "conflict.md"), "wxyz".getBytes(StandardCharsets.UTF_8));
        final KnowledgePortableNotebookPlan plan = inspect();
        assertEquals(2, plan.missing);
        assertEquals(1, plan.identical);
        assertEquals(1, plan.conflicts);
        assertFalse(new File(root, "new").exists());
        assertFalse(new File(root, "DPKS-Migrated").exists());
        assertEquals("wxyz", new String(Files.readAllBytes(new File(root, "conflict.md").toPath()),
                StandardCharsets.UTF_8));
        plan.requireUnchanged(inspect());
    }

    @Test public void changedStagingOrDestinationInvalidatesApproval() throws Exception {
        setup();
        add("notebook/a.md", "original");
        final KnowledgePortableNotebookPlan before = inspect();
        write(new File(root, "a.md"), "original".getBytes(StandardCharsets.UTF_8));
        rejects(() -> before.requireUnchanged(inspect()));
        write(new File(stage, "notebook/a.md"), "modified".getBytes(StandardCharsets.UTF_8));
        rejects(() -> inspect());
    }

    @Test public void standaloneAndNotebookCannotMapToSameDestination() throws Exception {
        setup();
        add("notebook/DPKS-Migrated/todo.md", "one");
        add("standalone/todo.md", "two");
        rejects(() -> inspect());
    }

    @Test public void fileDirectoryMappingCollisionIsRejected() throws Exception {
        setup();
        add("standalone/quicknote.md", "one");
        add("notebook/DPKS-Migrated/quicknote.md/child.md", "two");
        rejects(() -> inspect());
    }

    @Test public void existingFileBlocksDirectoryWithoutBeingOverwritten() throws Exception {
        setup();
        add("notebook/folder/a.md", "one");
        write(new File(root, "folder"), new byte[]{42});
        assertEquals(1, inspect().conflicts);
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(new File(root, "folder").toPath()));
    }

    @Test public void redirectedDestinationIsRejected() throws Exception {
        setup();
        add("notebook/alias/a.md", "one");
        final File other = temp.newFolder("other");
        try {
            Files.createSymbolicLink(new File(root, "alias").toPath(), other.toPath());
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            org.junit.Assume.assumeNoException(unavailable);
        }
        rejects(() -> inspect());
    }

    @Test public void revokedAccessRejectsBeforeReading() throws Exception {
        setup();
        add("notebook/a.md", "one");
        rejects(() -> KnowledgePortableNotebookPlan.inspect(new KnowledgeMigrationPackage.Verified(
                stage, entries, 0, KnowledgeMigrationPackage.WORKSPACE_FORMAT), root, () -> false));
    }
}
