/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class KnowledgeMigrationRestoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void readOnlyPreflightRecognizesExistingAndMissingPrivateFiles()
            throws IOException {
        final File existing = temp.newFile("already.md");
        assertTrue(KnowledgeMigrationRestore.privateExists(existing));
        assertFalse(KnowledgeMigrationRestore.privateExists(
                new File(temp.getRoot(), "new-folder/new.md")));
        assertFalse("preview must not create folders",
                new File(temp.getRoot(), "new-folder").exists());
    }

    @Test
    public void readOnlyPreflightRejectsFileBlockingDirectory() throws IOException {
        final File blocker = temp.newFile("blocked");
        try {
            KnowledgeMigrationRestore.privateExists(new File(blocker, "child.md"));
            fail("Existing regular file must block destination directory");
        } catch (IOException expected) { /* No writes were attempted. */ }
        assertTrue(blocker.isFile());
    }
}
