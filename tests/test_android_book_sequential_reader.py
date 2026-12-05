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
