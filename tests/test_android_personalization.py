"""Session-only M6: manual labels, independently held-out groups, no production writes."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class PersonalizationContractTest(unittest.TestCase):
    def test_explicit_labels_and_verified_sources(self):
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        ui = (JAVA / "KnowledgePersonalizationDialog.java").read_text()
        block = hub.split("static final class PersonalizationCandidate", 1)[1].split(
            "private void prepareLlmEvidence(", 1)[0]
        for marker in ("!KnowledgeNotesMode.isPrivate(this)", "index.evidenceSearch(question, 12)",
                       "matchesIndexedEvidenceSource", "ConsentSeal", "consentEvidenceStillCurrent",
                       "Arrays.fill(source.bytes", "session.isOpen()"):
            self.assertIn(marker, block)
        for marker in ("KnowledgeSpecializedReviewSession.begin", "activity.personalizationCurrent",
                       "knowledge_personalization_relevant", "knowledge_personalization_irrelevant",
                       "knowledge_personalization_skip", "model=null", "labels.clear()",
                       "KnowledgePersonalizationModel.train", "KnowledgePersonalizationModel.compare"):
            self.assertIn(marker, ui)
        for forbidden in ("FileOutputStream", "SharedPreferences", "HttpURLConnection", "KnowledgePythonBridge"):
            self.assertNotIn(forbidden, ui)
        for folder in ("values", "values-ru"):
            names = {node.get("name") for node in ET.parse(ROOT / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_personalization", "knowledge_personalization_train",
                             "knowledge_personalization_compare", "knowledge_personalization_reset"} <= names)

    def test_fit_and_holdout_are_separate(self):
        model = (JAVA / "KnowledgePersonalizationModel.java").read_text()
        for marker in ("sourceDigest.equals", "sourceId.equals", "queryId.equals", "++group % 3",
                       "train.size() < 8", "validation.size() < 4", "EPOCHS = 200"):
            self.assertIn(marker, model)
        fit = model.split("static Model train(", 1)[1].split("static final class Metrics", 1)[0]
        self.assertIn("for (Example row : split.train)", fit)
        self.assertNotIn("split.validation", fit)
        self.assertIn("for (Example row : model.split.validation)", model)
