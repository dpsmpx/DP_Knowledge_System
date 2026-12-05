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

public class KnowledgePortableRestorePreviewTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    interface Checked { void run() throws Exception; }

    private static void refuses(final Checked action) throws Exception {
        try {
            action.run();
            fail("Expected refusal");
        } catch (IOException expected) { }
    }

    @Test public void exactPrimaryRootAndCanonicalAliasAreAccepted() throws Exception {
        final File primary = temp.newFolder("primary");
        final File root = new File(primary, "Notes/Заметки");
        assertTrue(root.mkdirs());
        assertEquals(root.getCanonicalFile(), KnowledgePortableSafRoot.resolvePrimary(
                primary, "primary:Notes/Заметки", new File(root, ".")));
    }

    @Test public void unknownVolumeTraversalAndDifferentNotebookAreRejected() throws Exception {
        final File primary = temp.newFolder("primary");
        final File root = new File(primary, "notes");
        assertTrue(root.mkdir());
        final File other = new File(primary, "other");
        assertTrue(other.mkdir());
        for (String id : new String[]{"primary:", "0123-4567:notes", "primary:../notes",
                "primary:/notes", "primary:notes/", "primary:./notes", "primary:notes//a",
                "primary:notes:other", "primary:notes" + (char) 92 + "other"}) {
            refuses(() -> KnowledgePortableSafRoot.resolvePrimary(primary, id, root));
        }
        refuses(() -> KnowledgePortableSafRoot.resolvePrimary(primary, "primary:other", root));
        refuses(() -> KnowledgePortableSafRoot.resolvePrimary(primary, "primary:missing", root));
    }

    @Test public void symlinkDestinationIsRejectedEvenIfItPointsToSelectedRoot() throws Exception {
        final File primary = temp.newFolder("primary");
        final File root = new File(primary, "notes");
        assertTrue(root.mkdir());
        try {
            Files.createSymbolicLink(new File(primary, "alias").toPath(), root.toPath());
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            org.junit.Assume.assumeNoException(unavailable);
        }
        refuses(() -> KnowledgePortableSafRoot.resolvePrimary(primary, "primary:alias", root));
    }

    private static String sha(final byte[] raw) throws Exception {
        final StringBuilder hash = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(raw)) {
            hash.append(Character.forDigit((b >>> 4) & 15, 16));
            hash.append(Character.forDigit(b & 15, 16));
        }
        return hash.toString();
    }

    @Test public void exactUtf8SnapshotAndChangedHash() throws Exception {
        final File journal = temp.newFile("journal.jsonl");
        final byte[] raw = "Искусственный журнал\n".getBytes(StandardCharsets.UTF_8);
        Files.write(journal.toPath(), raw);
        final String hash = sha(raw);
        assertEquals(new String(raw, StandardCharsets.UTF_8),
                KnowledgePortableJournalText.readSnapshot(journal, raw.length, hash));
        refuses(() -> KnowledgePortableJournalText.readSnapshot(journal, raw.length, sha(new byte[]{0})));
        refuses(() -> KnowledgePortableJournalText.readSnapshot(journal, raw.length - 1, hash));
    }

    @Test public void invalidUtf8IsRejectedDespiteMatchingAuthenticatedHash() throws Exception {
        final File journal = temp.newFile("invalid.jsonl");
        final byte[] invalid = new byte[]{(byte) 0xc3, (byte) 0x28};
        Files.write(journal.toPath(), invalid);
        refuses(() -> KnowledgePortableJournalText.readSnapshot(journal, invalid.length, sha(invalid)));
    }
}
