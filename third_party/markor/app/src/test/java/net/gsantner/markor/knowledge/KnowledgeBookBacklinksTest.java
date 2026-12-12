/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class KnowledgeBookBacklinksTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String TARGET = "a".repeat(64);
    private static final String OTHER = "b".repeat(64);

    private String link(final String sha) throws Exception {
        return KnowledgeBookNoteLink.create(sha,
                new KnowledgeBookText.Passage("Раздел", 1, "Точная цитата"));
    }

    @Test public void privateSearchOnlyReturnsValidMatchingLinksEvenAfterUnrelatedLinks()
            throws Exception {
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        notes.put("01.md", ("Чужая ссылка " + link(OTHER) + "\nСсылка на книгу "
                + link(TARGET)).getBytes(StandardCharsets.UTF_8));
        notes.put("02.md", ("Неверная ссылка dpksbook://source/" + TARGET
                + "?id=" + "z".repeat(64)).getBytes(StandardCharsets.UTF_8));
        notes.put("03.md", "Совсем без ссылки".getBytes(StandardCharsets.UTF_8));
        final KnowledgeBookBacklinks.Summary summary =
                KnowledgeBookBacklinks.privateNotes(notes, TARGET);
        assertEquals(3, summary.scannedNotes);
        assertEquals(List.of("01.md"), summary.names);
        assertEquals(1, KnowledgeBookBacklinks.pageCount(summary));
    }

    @Test public void indexedLinksCountAsBacklinksButMalformedPositionDoesNot()
            throws Exception {
        final String indexed = KnowledgeBookNoteLink.create(TARGET,
                new KnowledgeBookText.Passage("Раздел", 1, "Точная цитата"), 7);
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        notes.put("valid.md", ("[Читать](" + indexed + ")")
                .getBytes(StandardCharsets.UTF_8));
        notes.put("invalid.md", ("[Подмена](" + indexed + "-more)")
                .getBytes(StandardCharsets.UTF_8));
        notes.put("other.md", ("[Читать](" + link(OTHER) + ")")
                .getBytes(StandardCharsets.UTF_8));
        final KnowledgeBookBacklinks.Summary results =
                KnowledgeBookBacklinks.privateNotes(notes, TARGET);
        assertEquals(3, results.scannedNotes);
        assertEquals(List.of("valid.md"), results.names);
    }

    @Test public void sharedNotebookScansNestedMarkdownAndRechecksSelectedLink()
            throws Exception {
        final File root = temp.newFolder("notes");
        final File section = new File(root, "Book notes");
        assertTrue(section.mkdir());
        final File first = write(section, "annotation.md", "Моё мнение\n" + link(TARGET));
        write(root, "unrelated.md", link(OTHER));
        write(root, "image.png", link(TARGET)); // Non-note files cannot create backlinks.
        final KnowledgeBookBacklinks.Summary summary =
                KnowledgeBookBacklinks.sharedNotebook(root, TARGET);
        assertEquals(2, summary.scannedNotes);
        assertEquals(List.of("Book notes/annotation.md"), summary.names);
        assertEquals(first.getCanonicalFile(), KnowledgeBookBacklinks.verifiedSharedNote(
                root, "Book notes/annotation.md", TARGET));
        try {
            KnowledgeBookBacklinks.verifiedSharedNote(root, "Book notes/annotation.md", OTHER);
            fail("Unrelated book accepted");
        } catch (IOException expected) { /* Wrong book cannot open the note as its backlink. */ }
        try {
            KnowledgeBookBacklinks.verifiedSharedNote(root, "../escape.md", TARGET);
            fail("Path traversal accepted");
        } catch (IOException expected) { /* Never leave the selected notebook. */ }
        write(section, "annotation.md", "Ссылка удалена");
        try {
            KnowledgeBookBacklinks.verifiedSharedNote(root, "Book notes/annotation.md", TARGET);
            fail("Stale backlink accepted");
        } catch (IOException expected) { /* Must recheck before opening. */ }
    }

    @Test public void largeOrMalformedNotesFailWithoutPartialResults() throws Exception {
        final File root = temp.newFolder("oversized");
        write(root, "first.md", link(TARGET));
        write(root, "huge.md", "Q".repeat(KnowledgeNotesArchive.MAX_NOTE_BYTES + 1));
        try {
            KnowledgeBookBacklinks.sharedNotebook(root, TARGET);
            fail("Incomplete oversized shared scan accepted");
        } catch (IOException expected) { /* Fail closed, do not show a partial listing. */ }
        final Map<String, byte[]> invalid = new LinkedHashMap<>();
        invalid.put("bad.md", new byte[]{(byte) 0xff});
        try {
            KnowledgeBookBacklinks.privateNotes(invalid, TARGET);
            fail("Invalid UTF-8 accepted");
        } catch (IOException expected) { /* No lossy replacement of note text. */ }
    }

    @Test public void exactFragmentBacklinksDistinguishDuplicatePassagesAndLegacyLinks() throws Exception {
        final KnowledgeBookText.Passage passage = new KnowledgeBookText.Passage("Раздел", 1, "Точная цитата");
        final String first = KnowledgeBookNoteLink.create(TARGET, passage, 1);
        final String second = KnowledgeBookNoteLink.create(TARGET, passage, 2);
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        notes.put("first.md", first.getBytes(StandardCharsets.UTF_8));
        notes.put("second.md", second.getBytes(StandardCharsets.UTF_8));
        notes.put("legacy.md", link(TARGET).getBytes(StandardCharsets.UTF_8));
        notes.put("malformed.md", (first + "x").getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("first.md"), KnowledgeBookBacklinks.privateNotes(notes, TARGET, first).names);
        assertEquals(List.of("second.md"), KnowledgeBookBacklinks.privateNotes(notes, TARGET, second).names);
        assertTrue(KnowledgeBookBacklinks.matchesPassage(notes.get("first.md"), TARGET, first));
        assertFalse(KnowledgeBookBacklinks.matchesPassage(notes.get("second.md"), TARGET, first));
        assertFalse(KnowledgeBookBacklinks.validPassage(TARGET, link(TARGET)));
        assertFalse(KnowledgeBookBacklinks.validPassage(OTHER, first));
        for (String invalid : List.of(link(TARGET), first + "x", link(OTHER))) {
            try {
                KnowledgeBookBacklinks.privateNotes(notes, TARGET, invalid);
                fail("Invalid scope fell back to entire book");
            } catch (IOException expected) { }
        }
        final File root = temp.newFolder("exact");
        final File file = write(root, "first.md", first);
        write(root, "second.md", second);
        write(root, "legacy.md", link(TARGET));
        assertEquals(List.of("first.md"), KnowledgeBookBacklinks.sharedNotebook(root, TARGET, first).names);
        assertEquals(file.getCanonicalFile(), KnowledgeBookBacklinks.verifiedSharedNote(root, "first.md", TARGET, first));
        write(root, "first.md", second);
        try {
            KnowledgeBookBacklinks.verifiedSharedNote(root, "first.md", TARGET, first);
            fail("Changed exact link accepted");
        } catch (IOException expected) { }
    }

    @Test public void paginationPreservesEveryMatchingPrivateNote() throws Exception {
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        for (int i = 0; i < 86; i++) {
            notes.put(String.format("%03d.md", i), link(TARGET).getBytes(StandardCharsets.UTF_8));
        }
        final KnowledgeBookBacklinks.Summary all =
                KnowledgeBookBacklinks.privateNotes(notes, TARGET);
        assertEquals(86, all.names.size());
        assertEquals(3, KnowledgeBookBacklinks.pageCount(all));
        assertEquals(40, KnowledgeBookBacklinks.page(all, 0).size());
        assertEquals(40, KnowledgeBookBacklinks.page(all, 1).size());
        assertEquals(6, KnowledgeBookBacklinks.page(all, 2).size());
        assertEquals("085.md", KnowledgeBookBacklinks.page(all, 2).get(5));
        assertTrue(KnowledgeBookBacklinks.page(all, 3).isEmpty());
        assertFalse(KnowledgeBookBacklinks.validSha("../evil"));
    }

    private static File write(final File folder, final String name, final String body)
            throws Exception {
        final File file = new File(folder, name);
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(body.getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }
}
