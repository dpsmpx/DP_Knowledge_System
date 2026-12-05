"""Sequential reader uses existing citation actions and explicit progress."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class SequentialReaderTests(unittest.TestCase):
    def test_exact_navigation_and_lifecycle(self):
        ui = (JAVA / "KnowledgeBooksActivity.java").read_text()
        navigation = (JAVA / "KnowledgeBookReadingNavigation.java").read_text()
        for marker in ("moveReading(book, text, passageIndex, -1, session)",
                       "moveReading(book, text, passageIndex, 1, session)",
                       "passageIndex > 0", "passageIndex + 1 < text.passages.size()",
                       "showPassage(book, step.passage, step.index)",
                       "session != readerSession", "extracted != text",
                       "rememberOpenedPassage(book, part)", "chooseNoteType(book, part, index)",
                       "copyReadingQuote(quote, session)", "activeQuoteDialog.dismiss()",
                       "activeQuoteActions.dismiss()", "readerSession++"):
            self.assertIn(marker, ui)
        self.assertIn("import net.gsantner.markor.R;", ui)
        self.assertIn("store.verify(book)", navigation)
        self.assertIn("KnowledgeBookNoteLink.findVerifiedPassage(text, reference)", navigation)
        self.assertNotIn("KnowledgeBookReadThrough", navigation)
        self.assertNotIn("KnowledgePythonBridge", navigation)
        for folder in ("values", "values-ru"):
            names = {node.get("name") for node in ET.parse(
                ROOT / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_book_read_position", "knowledge_book_read_previous",
                             "knowledge_book_read_next", "knowledge_book_read_actions"} <= names)

    def test_collection_progress_is_bounded_and_read_only(self):
        ui = (JAVA / "KnowledgeBooksActivity.java").read_text()
        helper = (JAVA / "KnowledgeBookProgressOverview.java").read_text()
        self.assertIn("showProgressPage(false, 0)", ui)
        self.assertIn("KnowledgeBookProgressOverview.PAGE_SIZE", ui)
        self.assertIn("openAfterCheckpoint(row.book, row.checkpoint)", ui)
        self.assertIn("checkpoint.equals(progressCheckpoint(book))", ui)
        self.assertIn("showLibraryQuestionDialog(dialog)", ui)
        self.assertIn("session != readerSession", ui)
        self.assertIn("store.verify(book)", helper)
        self.assertIn("KnowledgeBookReadThrough.resolve", helper)
        self.assertNotIn("KnowledgePythonBridge", helper)
        self.assertNotIn("SharedPreferences", helper)
        for folder in ("values", "values-ru"):
            names = {node.get("name") for node in ET.parse(
                ROOT / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_book_progress_overview", "knowledge_book_progress_continue",
                             "knowledge_book_progress_explanation"} <= names)

    def test_book_recall_is_transient_and_source_verified(self):
        ui = (JAVA / "KnowledgeBooksActivity.java").read_text()
        helper = (JAVA / "KnowledgeBookRecall.java").read_text()
        block = ui.split("private void startBookRecall()", 1)[1].split("private void showBookmarks()", 1)[0]
        for marker in ("KnowledgeBookBookmarks.resolve", "KnowledgeBookReader.extract",
                       "store.verify(book)", "card.resolve", "run.skip()", "run.assess(true)",
                       "run.assess(false)", "session == readerSession", "showLibraryQuestionDialog"):
            self.assertIn(marker, block)
        for forbidden in ("KnowledgePythonBridge", "rememberOpenedPassage", "confirmMarkReadThrough",
                          "getSharedPreferences", "KnowledgeBookQuoteTransfer"):
            self.assertNotIn(forbidden, block)
        self.assertIn("KnowledgeBookNoteLink.findVerifiedPassage", helper)
        self.assertIn("MAX_CARDS = 8", helper)
        self.assertIn("KnowledgeBookRecall.pageCandidates", block)
        self.assertIn("card.requiresBookmark", block)
        self.assertIn("run.canRetry()", block)
        self.assertIn("run.retry()", block)
        self.assertIn("!activePassageQuery.isEmpty()", block)
        self.assertIn("KnowledgeBookRecall.searchCandidates", block)
        self.assertIn("recallPageCurrent", block)
        self.assertIn("run.question()", block)
        self.assertIn("KnowledgeBookQuestionEvidence.find(fresh, query)", helper)
        self.assertIn("fresh.searchPage(query, page, 40)", helper)
        self.assertIn("fresh.passages.get(index) != reranked.get(i)", helper)
        self.assertIn("size > 40", helper)
        self.assertNotIn("Context", helper)
        for folder in ("values", "values-ru"):
            names = {node.get("name") for node in ET.parse(
                ROOT / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_book_recall_title", "knowledge_book_recall_prompt",
                             "knowledge_book_recall_counts", "knowledge_book_recall_page",
                             "knowledge_book_recall_bookmarks", "knowledge_book_recall_page_empty",
                             "knowledge_book_recall_retry", "knowledge_book_recall_question_results",
                             "knowledge_book_recall_search_results", "knowledge_book_recall_results_empty",
                             "knowledge_book_recall_question_prompt"} <= names)

    def test_exact_fragment_backlink_routes(self):
        ui = (JAVA / "KnowledgeBooksActivity.java").read_text()
        private = (JAVA / "KnowledgePrivateNotesActivity.java").read_text()
        helper = (JAVA / "KnowledgeBookBacklinks.java").read_text()
        self.assertIn("showPassageNotes(book, part, index, session)", ui)
        self.assertIn("KnowledgeBookBacklinks.sharedNotebook(notebook, sha, uri)", ui)
        self.assertIn("KnowledgeBookBacklinks.verifiedSharedNote(notebook, names.get(w), sha, uri)", ui)
        self.assertIn("passageNotesCurrent", ui)
        self.assertIn("KnowledgeBookBacklinks.EXTRA_PASSAGE_URI", private)
        self.assertIn("KnowledgeBookBacklinks.privateNotes(snapshot, sha, uri)", private)
        self.assertIn("KnowledgeBookBacklinks.matchesPassage(notes.get(name), sha, uri)", private)
        self.assertIn("uri.equals(candidate.uri)", helper)
        self.assertIn("ref.passageIndex >= 0", helper)
        for folder in ("values", "values-ru"):
            names = {node.get("name") for node in ET.parse(
                ROOT / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_book_passage_notes", "knowledge_book_passage_notes_check",
                             "knowledge_book_passage_notes_count", "knowledge_book_passage_notes_empty",
                             "knowledge_book_passage_notes_stale"} <= names)
