package net.gsantner.markor.knowledge;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class KnowledgeBookProgressOverviewTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void exactManualProgressAndChangedOriginal() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("books"));
        final byte[] bytes = "# First\n\nOne paragraph.\n\n# Second\n\nTwo paragraphs.\n"
                .getBytes(StandardCharsets.UTF_8);
        final KnowledgeBookStore.Book book = store.importBook(new ByteArrayInputStream(bytes), "fixture.md");
        final KnowledgeBookText.Result text = KnowledgeBookReader.extract(book.file, book.extension);
        assertTrue(text.passages.size() >= 2);
        final String partial = KnowledgeBookReadThrough.checkpoint(book.file.getName(), text, text.passages.get(0));
        final String complete = KnowledgeBookReadThrough.checkpoint(book.file.getName(), text,
                text.passages.get(text.passages.size() - 1));
        assertEquals(KnowledgeBookProgressOverview.State.UNMARKED,
                KnowledgeBookProgressOverview.inspect(store, book, null).state);
        final KnowledgeBookProgressOverview.Row row = KnowledgeBookProgressOverview.inspect(store, book, partial);
        assertEquals(KnowledgeBookProgressOverview.State.IN_PROGRESS, row.state);
        assertEquals(1, row.ordinal);
        assertEquals(text.passages.size(), row.total);
        assertEquals(1, KnowledgeBookProgressOverview.nextIndex(book.file.getName(), text, partial));
        assertEquals(KnowledgeBookProgressOverview.State.COMPLETE,
                KnowledgeBookProgressOverview.inspect(store, book, complete).state);
        assertEquals(KnowledgeBookProgressOverview.State.STALE,
                KnowledgeBookProgressOverview.inspect(store, book, "invalid").state);
        try {
            KnowledgeBookProgressOverview.nextIndex(book.file.getName(), text, complete);
            fail("Completed checkpoint has no next passage");
        } catch (IOException expected) { }
        assertArrayEquals(bytes, Files.readAllBytes(book.file.toPath()));
        Files.write(book.file.toPath(), "changed".getBytes(StandardCharsets.UTF_8));
        assertEquals(KnowledgeBookProgressOverview.State.UNAVAILABLE,
                KnowledgeBookProgressOverview.inspect(store, book, partial).state);
    }

    @Test public void pageBoundsDoNotWrap() throws Exception {
        assertEquals(0, KnowledgeBookProgressOverview.offset(0, 0));
        assertEquals(8, KnowledgeBookProgressOverview.offset(1, 9));
        try {
            KnowledgeBookProgressOverview.offset(Integer.MAX_VALUE, 9);
            fail("Invalid page accepted");
        } catch (IOException expected) { }
    }
}
