package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgeBookRecallTest {
    private static final String SHA = "a".repeat(64);
    private static final String FILE = SHA + ".md";
    private static final KnowledgeBookText.Passage FIRST =
            new KnowledgeBookText.Passage("Chapter", 1, "Secret source answer");
    private static final KnowledgeBookText.Passage SECOND =
            new KnowledgeBookText.Passage("Chapter", 1, "Secret source answer");
    private static final KnowledgeBookText.Passage THIRD =
            new KnowledgeBookText.Passage("Chapter", 2, "Third answer");

    private final KnowledgeBookText.Result text = new KnowledgeBookText.Result(
            Arrays.asList(FIRST, SECOND, THIRD));

    private List<KnowledgeBookRecall.Card> cards() throws Exception {
        final HashSet<String> refs = new HashSet<>();
        for (int i = 0; i < text.passages.size(); i++)
            refs.add(KnowledgeBookNoteLink.create(SHA, text.passages.get(i), i));
        refs.add("invalid");
        return KnowledgeBookRecall.candidates(FILE, text,
                KnowledgeBookBookmarks.resolve(FILE, text, refs));
    }

    @Test public void exactPositionsAndTemporarySelfAssessment() throws Exception {
        final List<KnowledgeBookRecall.Card> cards = cards();
        assertEquals(3, cards.size());
        assertNotEquals(cards.get(0).reference, cards.get(1).reference);
        assertFalse(cards.get(0).reference.contains(FIRST.text));
        assertSame(SECOND, cards.get(1).resolve(FILE, text));
        final KnowledgeBookRecall initial = KnowledgeBookRecall.start(cards, Arrays.asList(1, 0, 2));
        assertEquals(1, initial.current().index);
        final KnowledgeBookRecall finished = initial.assess(true).skip().assess(false);
        assertTrue(finished.finished());
        assertEquals(1, finished.recalled());
        assertEquals(1, finished.reviewAgain());
        assertEquals(1, finished.skipped());
        assertEquals(0, initial.completed());
        try {
            finished.skip();
            fail("Completed session advanced");
        } catch (IllegalStateException expected) { }
    }

    @Test public void wrongOrChangedSourceAndInvalidSelectionRefused() throws Exception {
        final List<KnowledgeBookRecall.Card> cards = cards();
        final KnowledgeBookText.Result changed = new KnowledgeBookText.Result(Arrays.asList(
                FIRST, THIRD, SECOND));
        try {
            cards.get(1).resolve(FILE, changed);
            fail("Stale locator accepted");
        } catch (IOException expected) { }
        try {
            cards.get(1).resolve("b".repeat(64) + ".md", text);
            fail("Foreign book accepted");
        } catch (IOException expected) { }
        for (final List<Integer> invalid : Arrays.asList(Collections.<Integer>emptyList(),
                Arrays.asList(1, 1), Arrays.asList(3), Collections.nCopies(9, 0))) {
            try {
                KnowledgeBookRecall.start(cards, invalid);
                fail("Invalid selection accepted");
            } catch (IOException expected) { }
        }
    }
}
