/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class KnowledgeVaultScannerTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void scansMarkdownRecursivelyAndSortsDeterministically() throws Exception {
        final File root = temporaryFolder.newFolder("vault");
        Files.write(new File(root, "Z.md").toPath(), Arrays.asList("# Z"));
        Files.write(new File(root, "a.MARKDOWN").toPath(), Arrays.asList("# A"));
        final File nested = new File(root, "nested");
        assertTrue(nested.mkdir());
        Files.write(new File(nested, "b.md").toPath(), Arrays.asList("# B"));
        Files.write(new File(nested, "skip.txt").toPath(), Arrays.asList("text"));

        final KnowledgeVaultScanner.Snapshot result =
                KnowledgeVaultScanner.scan(root, 100, () -> false);
        assertEquals(Arrays.asList("a.MARKDOWN", "nested/b.md", "Z.md"),
                result.notes.stream().map(note -> note.relativePath).collect(Collectors.toList()));
        assertFalse(result.truncated);
        assertEquals(0, result.unreadableDirectories);
    }

    @Test
    public void emptyAndPartialSnapshotsRetainCanonicalRootIdentity() throws Exception {
        final File root = temporaryFolder.newFolder("vault");
        final File other = temporaryFolder.newFolder("other");
        final File alias = new File(other, "alias");
        Files.createSymbolicLink(alias.toPath(), root.toPath());
        final KnowledgeVaultScanner.Snapshot empty = KnowledgeVaultScanner.scan(alias, 1, null);
        assertTrue(empty.notes.isEmpty());
        assertTrue(empty.belongsToCanonicalRoot(root.getCanonicalPath()));
        assertFalse(empty.belongsToCanonicalRoot(other.getCanonicalPath()));
        Files.write(new File(root, "first.md").toPath(), Arrays.asList("first"));
        Files.write(new File(root, "second.md").toPath(), Arrays.asList("second"));
        final KnowledgeVaultScanner.Snapshot partial = KnowledgeVaultScanner.scan(root, 1, null);
        assertTrue(partial.truncated);
        assertTrue(partial.belongsToCanonicalRoot(alias.getCanonicalPath()));
        assertFalse(partial.belongsToCanonicalRoot(other.getCanonicalPath()));
    }

    @Test
    public void skipsHiddenVaultMetadata() throws Exception {
        final File root = temporaryFolder.newFolder("vault");
        final File hidden = new File(root, ".obsidian");
        assertTrue(hidden.mkdir());
        Files.write(new File(hidden, "private.md").toPath(), Arrays.asList("not indexed"));
        Files.write(new File(root, ".hidden.md").toPath(), Arrays.asList("not indexed"));
        assertTrue(KnowledgeVaultScanner.scan(root, 100, () -> false).notes.isEmpty());
    }

    @Test
    public void visibleAliasesCannotExposeHiddenCanonicalComponents() throws Exception {
        final File root = temporaryFolder.newFolder(".selected-vault");
        final File visible = new File(root, "visible");
        assertTrue(visible.mkdir());
        final File hidden = new File(visible, ".metadata");
        assertTrue(hidden.mkdir());
        final File privateNote = new File(hidden, "private.md");
        final File hiddenNote = new File(visible, ".private.md");
        final File publicNote = new File(visible, "public.note.md");
        Files.write(privateNote.toPath(), Arrays.asList("private fixture"));
        Files.write(hiddenNote.toPath(), Arrays.asList("hidden fixture"));
        Files.write(publicNote.toPath(), Arrays.asList("public fixture"));
        Files.createSymbolicLink(new File(root, "visible-dir").toPath(), hidden.toPath());
        Files.createSymbolicLink(new File(root, "visible-file.md").toPath(), privateNote.toPath());
        Files.createSymbolicLink(new File(root, "hidden-file-alias.md").toPath(), hiddenNote.toPath());
        Files.createSymbolicLink(new File(root, "public-alias.md").toPath(), publicNote.toPath());

        final KnowledgeVaultScanner.Snapshot result = KnowledgeVaultScanner.scan(root, 1, null);
        assertEquals(Arrays.asList("visible/public.note.md"),
                result.notes.stream().map(note -> note.relativePath).collect(Collectors.toList()));
        assertFalse(result.truncated);
        assertEquals(0, result.unreadableDirectories);
        assertEquals(Arrays.asList("private fixture"), Files.readAllLines(privateNote.toPath()));
        assertEquals(Arrays.asList("hidden fixture"), Files.readAllLines(hiddenNote.toPath()));
    }

    @Test
    public void markdownAliasesCannotExposeOtherFileTypesOrConsumeScanLimit() throws Exception {
        final File root = temporaryFolder.newFolder("extension-vault");
        final File plain = new File(root, "plain.txt");
        final File binary = new File(root, "attachment.bin");
        final File note = new File(root, "genuine.MARKDOWN");
        final byte[] original = {0, 1, 2, (byte) 255};
        Files.write(plain.toPath(), Arrays.asList("not a Markdown note"));
        Files.write(binary.toPath(), original);
        Files.write(note.toPath(), Arrays.asList("# Actual note"));
        Files.createSymbolicLink(new File(root, "plain.md").toPath(), plain.toPath());
        Files.createSymbolicLink(new File(root, "binary.MARKDOWN").toPath(), binary.toPath());
        Files.createSymbolicLink(new File(root, "note-alias.md").toPath(), note.toPath());
        Files.createSymbolicLink(new File(root, "note-alias.txt").toPath(), note.toPath());

        final KnowledgeVaultScanner.Snapshot exact = KnowledgeVaultScanner.scan(root, 1, null);
        assertEquals(Arrays.asList("genuine.MARKDOWN"),
                exact.notes.stream().map(n -> n.relativePath).collect(Collectors.toList()));
        assertFalse(exact.truncated);
        assertEquals(0, exact.unreadableDirectories);
        assertArrayEquals(original, Files.readAllBytes(binary.toPath()));
        assertEquals(Arrays.asList("not a Markdown note"), Files.readAllLines(plain.toPath()));
        Files.write(new File(root, "second.md").toPath(), Arrays.asList("another note"));
        assertTrue(KnowledgeVaultScanner.scan(root, 1, null).truncated);
    }

    @Test
    public void neverFollowsSymlinksOutsideVault() throws Exception {
        final File root = temporaryFolder.newFolder("vault");
        final File outside = temporaryFolder.newFolder("outside");
        final File confidential = new File(outside, "outside.md");
        Files.write(confidential.toPath(), Arrays.asList("private fixture"));
        Files.createSymbolicLink(new File(root, "linked.md").toPath(), confidential.toPath());
        Files.createSymbolicLink(new File(root, "linked-dir").toPath(), outside.toPath());
        assertTrue(KnowledgeVaultScanner.scan(root, 100, () -> false).notes.isEmpty());
    }

    @Test
    public void reportsBoundedScanWithoutWritingNotes() throws Exception {
        final File root = temporaryFolder.newFolder("vault");
        final File first = new File(root, "one.md");
        final File second = new File(root, "two.md");
        Files.write(first.toPath(), Arrays.asList("# One"));
        Files.write(second.toPath(), Arrays.asList("# Two"));
        final long firstModified = first.lastModified();
        final KnowledgeVaultScanner.Snapshot result = KnowledgeVaultScanner.scan(root, 1, () -> false);
        assertEquals(1, result.notes.size());
        assertTrue(result.truncated);
        assertEquals(firstModified, first.lastModified());
        assertTrue(second.isFile());
    }

    @Test
    public void exactLimitAndDirectoryAliasesDoNotCauseFalseTruncation() throws Exception {
        final File root = temporaryFolder.newFolder("alias-vault");
        final File group = new File(root, "group");
        assertTrue(group.mkdir());
        final File note = new File(group, "note.md");
        Files.write(note.toPath(), Arrays.asList("synthetic"));
        for (int i = 0; i < 128; i++) {
            Files.createSymbolicLink(new File(root, "alias-" + i).toPath(), group.toPath());
        }
        Files.createSymbolicLink(new File(root, "alias.md").toPath(), note.toPath());
        Files.createSymbolicLink(new File(group, "loop").toPath(), root.toPath());
        final int[] directories = {0};
        final KnowledgeVaultScanner.Snapshot exact = KnowledgeVaultScanner.scan(
                root, 1, null, (count, visited) -> directories[0] = visited);
        assertFalse(exact.truncated);
        assertEquals(0, exact.unreadableDirectories);
        assertEquals(1, exact.notes.size());
        assertEquals("group/note.md", exact.notes.get(0).relativePath);
        assertEquals(2, directories[0]);
        Files.write(new File(group, "second.md").toPath(), Arrays.asList("second"));
        final KnowledgeVaultScanner.Snapshot partial = KnowledgeVaultScanner.scan(root, 1, null);
        assertEquals(1, partial.notes.size());
        assertTrue(partial.truncated);
    }

    @Test(expected = InterruptedIOException.class)
    public void canCancelLongScans() throws Exception {
        KnowledgeVaultScanner.scan(temporaryFolder.newFolder("vault"), 100, () -> true);
    }

    @Test
    public void stressScansTwelveHundredSyntheticNotesWithBoundedCountOnlyProgress()
            throws Exception {
        final File root = temporaryFolder.newFolder("synthetic-vault");
        final int expected = 1200;
        for (int i = 0; i < expected; i++) {
            final File directory = new File(root, "group-" + i / 100);
            assertTrue(directory.isDirectory() || directory.mkdir());
            Files.write(new File(directory, String.format("synthetic-%04d.md", i)).toPath(),
                    Arrays.asList("# Synthetic fixture " + i));
        }
        final List<Integer> progress = new ArrayList<>();
        final KnowledgeVaultScanner.Snapshot result = KnowledgeVaultScanner.scan(
                root, 2000, () -> false, (notes, directories) -> {
                    assertTrue(directories >= 1);
                    progress.add(notes);
                });
        assertEquals(expected, result.notes.size());
        assertFalse(result.truncated);
        assertEquals(0, result.unreadableDirectories);
        assertTrue(progress.contains(512));
        assertTrue(progress.contains(1024));
        assertEquals(Integer.valueOf(expected), progress.get(progress.size() - 1));
        assertEquals("group-0/synthetic-0000.md", result.notes.get(0).relativePath);
        assertTrue(new File(root, "group-11/synthetic-1199.md").isFile());
    }

    @Test
    public void cancelFromProgressDoesNotChangeSyntheticSourceNotes() throws Exception {
        final File root = temporaryFolder.newFolder("cancel-vault");
        for (int i = 0; i < 700; i++) {
            Files.write(new File(root, String.format("item-%04d.md", i)).toPath(),
                    Arrays.asList("# Fake content"));
        }
        final File sentinel = new File(root, "item-0000.md");
        final byte[] before = Files.readAllBytes(sentinel.toPath());
        final AtomicBoolean cancelled = new AtomicBoolean();
        try {
            KnowledgeVaultScanner.scan(root, 1000, cancelled::get,
                    (notes, directories) -> {
                        if (notes >= 512) {
                            cancelled.set(true);
                        }
                    });
            fail("Scan should honor cancellation");
        } catch (InterruptedIOException expected) {
            assertTrue(cancelled.get());
        }
        assertArrayEquals(before, Files.readAllBytes(sentinel.toPath()));
    }
}
