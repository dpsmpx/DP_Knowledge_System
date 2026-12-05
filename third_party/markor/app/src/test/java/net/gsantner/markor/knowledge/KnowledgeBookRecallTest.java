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

    @Test public void currentPageCandidatesAreExactAndIndependentOfBookmarks() throws Exception {
        final List<KnowledgeBookRecall.Card> page = KnowledgeBookRecall.pageCandidates(FILE, text, text, 1, 40);
        assertEquals(2, page.size());
        assertFalse(page.get(0).requiresBookmark);
        assertTrue(cards().get(0).requiresBookmark);
        assertSame(SECOND, page.get(0).resolve(FILE, text));
        assertEquals(1, page.get(0).index);
        assertEquals(2, page.get(1).index);
        final KnowledgeBookText.Result changed = new KnowledgeBookText.Result(Arrays.asList(FIRST, THIRD, SECOND));
        try {
            KnowledgeBookRecall.pageCandidates(FILE, text, changed, 1, 40);
            fail("Stale page accepted");
        } catch (IOException expected) { }
        for (int[] range : new int[][]{{-1, 1}, {3, 1}, {0, 0}, {0, 41}}) {
            try {
                KnowledgeBookRecall.pageCandidates(FILE, text, text, range[0], range[1]);
                fail("Invalid window accepted");
            } catch (IOException expected) { }
        }
        final KnowledgeBookText.Result longPage = new KnowledgeBookText.Result(Arrays.asList(
                FIRST, new KnowledgeBookText.Passage("Chapter", 2, "x".repeat(20001)), THIRD));
        final List<KnowledgeBookRecall.Card> bounded = KnowledgeBookRecall.pageCandidates(FILE, longPage, longPage, 0, 40);
        assertEquals(2, bounded.size());
        assertEquals(2, bounded.get(1).index);
    }

    @Test public void retryOnlyUnrecalledOrSkippedInOriginalOrder() throws Exception {
        final KnowledgeBookRecall initial = KnowledgeBookRecall.start(cards(), Arrays.asList(2, 0, 1));
        assertFalse(initial.canRetry());
        try { initial.retry(); fail("Unfinished retry accepted"); } catch (IllegalStateException expected) { }
        final KnowledgeBookRecall complete = initial.assess(false).assess(true).skip();
        assertTrue(complete.canRetry());
        final KnowledgeBookRecall retry = complete.retry();
        assertEquals(2, retry.total());
        assertEquals(0, retry.completed());
        assertEquals(2, retry.current().index);
        final KnowledgeBookRecall second = retry.assess(true);
        assertEquals(1, second.current().index);
        final KnowledgeBookRecall third = second.assess(false).retry();
        assertEquals(1, third.total());
        assertEquals(1, third.current().index);
        assertFalse(third.assess(true).canRetry());
        assertEquals(3, complete.completed());
        assertEquals(0, initial.completed());
    }

    @Test public void rankedSearchUsesExactDisplayedPositionsAndRetainsQuestion() throws Exception {
        final KnowledgeBookText.Passage other = new KnowledgeBookText.Passage("Chapter", 3, "Secret third");
        final KnowledgeBookText.Result source = new KnowledgeBookText.Result(Arrays.asList(FIRST, other, SECOND));
        final String question = "What secret answer?";
        final List<KnowledgeBookText.Passage> ranked = Arrays.asList(FIRST, SECOND, other);
        final List<KnowledgeBookRecall.Card> cards = KnowledgeBookRecall.searchCandidates(
                FILE, source, source, ranked, question, 0, true);
        assertEquals(3, cards.size());
        assertEquals(2, cards.get(1).index);
        assertEquals(1, cards.get(2).index);
        assertFalse(cards.get(1).requiresBookmark);
        final KnowledgeBookRecall run = KnowledgeBookRecall.start(cards, Arrays.asList(1));
        assertEquals("", run.question());
        final KnowledgeBookRecall withQuestion = KnowledgeBookRecall.start(cards, Arrays.asList(1), question);
        assertEquals(question, withQuestion.question());
        assertEquals(question, withQuestion.skip().retry().question());
        final List<KnowledgeBookRecall.Card> literal = KnowledgeBookRecall.searchCandidates(
                FILE, source, source, Arrays.asList(FIRST, SECOND), "answer", 0, false);
        assertEquals(2, literal.get(1).index);
        try {
            KnowledgeBookRecall.searchCandidates(FILE, source, source, ranked, question, 1, true);
            fail("Wrong page accepted");
        } catch (IOException expected) { }
        try {
            KnowledgeBookRecall.searchCandidates(FILE, source, source, Arrays.asList(FIRST, other, SECOND),
                    question, 0, true);
            fail("Wrong ranked order accepted");
        } catch (IOException expected) { }
        final KnowledgeBookText.Result changed = new KnowledgeBookText.Result(Arrays.asList(
                FIRST, other, new KnowledgeBookText.Passage("Chapter", 1, "Secret source answer changed")));
        try {
            KnowledgeBookRecall.searchCandidates(FILE, source, changed, ranked, question, 0, true);
            fail("Changed source accepted");
        } catch (IOException expected) { }
        try {
            KnowledgeBookRecall.start(cards, Arrays.asList(0), "what?");
            fail("Invalid question accepted");
        } catch (IOException expected) { }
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
