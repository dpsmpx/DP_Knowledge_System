/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import static org.junit.Assert.*;

public class KnowledgeBookReadingNavigationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private KnowledgeBookStore.Book importBook(KnowledgeBookStore store) throws IOException {
        return store.importBook(new ByteArrayInputStream(
                "# A\nFirst.\nRepeated.\n# B\nRepeated.\nLast.\n".getBytes(StandardCharsets.UTF_8)), "book.md");
    }

    @Test public void importedBookCanBeReadAcrossSectionsAndCitedExactly() throws Exception {
        KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        KnowledgeBookStore.Book book = importBook(store);
        store.verify(book);
        KnowledgeBookText.Result text = KnowledgeBookText.extract(book.file, book.extension);
        assertEquals(4, text.passages.size());
        KnowledgeBookReadingNavigation.Step second = KnowledgeBookReadingNavigation.move(store, book, text, 0, 1);
        KnowledgeBookReadingNavigation.Step third = KnowledgeBookReadingNavigation.move(store, book, text, second.index, 1);
        assertEquals(2, third.index);
        assertEquals("B", third.passage.section);
        assertEquals(second.passage.text, third.passage.text);
        String sha = book.file.getName().substring(0, 64);
        String quote = KnowledgeBookCitation.markdown(book.title, sha, third.passage, third.index);
        KnowledgeBookNoteLink.Reference ref = KnowledgeBookNoteLink.findGeneratedCitation(quote);
        assertNotNull(ref);
        assertEquals(2, ref.passageIndex);
        KnowledgeBookText.Result reopened = KnowledgeBookText.extract(book.file, book.extension);
        assertSame(reopened.passages.get(2), KnowledgeBookNoteLink.findVerifiedPassage(reopened, ref));
        assertEquals(1, KnowledgeBookReadingNavigation.move(store, book, text, third.index, -1).index);
        assertEquals(3, KnowledgeBookReadingNavigation.move(store, book, text, third.index, 1).index);
        assertEquals(sha, book.file.getName().substring(0, 64));
        store.verify(book);
    }

    @Test public void boundariesInvalidMovesAndModifiedOriginalRefuse() throws Exception {
        KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        KnowledgeBookStore.Book book = importBook(store);
        KnowledgeBookText.Result text = KnowledgeBookText.extract(book.file, book.extension);
        refuses(() -> KnowledgeBookReadingNavigation.move(store, book, text, 0, -1));
        refuses(() -> KnowledgeBookReadingNavigation.move(store, book, text, 3, 1));
        refuses(() -> KnowledgeBookReadingNavigation.move(store, book, text, 1, 0));
        refuses(() -> KnowledgeBookReadingNavigation.move(store, book, text, -1, 1));
        KnowledgeBookText.Result longFragment = new KnowledgeBookText.Result(Arrays.asList(
                text.passages.get(0), new KnowledgeBookText.Passage("A", 2, "x".repeat(20_001))));
        refuses(() -> KnowledgeBookReadingNavigation.move(store, book, longFragment, 0, 1));
        Files.write(book.file.toPath(), new byte[]{42}, StandardOpenOption.APPEND);
        refuses(() -> KnowledgeBookReadingNavigation.move(store, book, text, 0, 1));
    }

    private interface Checked { void run() throws Exception; }
    private static void refuses(Checked work) throws Exception {
        try { work.run(); fail("Expected navigation refusal"); } catch (IOException expected) { }
    }
}
