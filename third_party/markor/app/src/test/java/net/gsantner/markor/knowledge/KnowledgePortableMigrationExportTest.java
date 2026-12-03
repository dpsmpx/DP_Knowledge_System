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
import static org.junit.Assert.*;

public class KnowledgePortableMigrationExportTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static String sha(final byte[] bytes) throws Exception {
        final StringBuilder result = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        }
        return result.toString();
    }

    @Test public void stagedBytesAreExactAndIndependentOfLiveJournal() throws Exception {
        final File workspace = temp.newFolder("workspace");
        final File journal = new File(workspace, "data/formal/journal.jsonl");
        assertTrue(journal.getParentFile().mkdirs());
        final byte[] bytes = "{\"text\":\"решение\"}\r\n".getBytes(StandardCharsets.UTF_8);
        Files.write(journal.toPath(), bytes);
        final File stage = temp.newFile("snapshot");
        assertEquals(journal, KnowledgePortableMigrationExport.journalFile(workspace));
        final String text = KnowledgePortableJournalText.readSnapshot(journal, bytes.length, sha(bytes));
        KnowledgePortableMigrationExport.stageJournal(stage, text, sha(bytes));
        Files.write(journal.toPath(), new byte[]{1});
        assertArrayEquals(bytes, Files.readAllBytes(stage.toPath()));
    }

    @Test public void mismatchedSnapshotFailsClosed() throws Exception {
        final File stage = temp.newFile();
        try {
            KnowledgePortableMigrationExport.stageJournal(stage, "changed", sha(new byte[]{1}));
            fail("Expected digest rejection");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("changed"));
        }
    }

    @Test public void missingAndEmptyJournalAreRejected() throws Exception {
        final File workspace = temp.newFolder();
        final File journal = new File(workspace, "data/formal/journal.jsonl");
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                KnowledgePortableMigrationExport.journalFile(workspace);
                fail("Expected journal rejection");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("journal"));
            }
            if (attempt == 0) {
                assertTrue(journal.getParentFile().mkdirs());
                assertTrue(journal.createNewFile());
            }
        }
    }
}
