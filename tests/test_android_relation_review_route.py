"""Source review navigation is not automatic relation approval."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class RelationReviewRouteTests(unittest.TestCase):
    def test_filtered_batch_and_source_bound_review(self):
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        presentation = (JAVA / "KnowledgeRelationPresentation.java").read_text()
        self.assertIn("showCandidateQueue(offset, search)", hub)
        self.assertIn("showCandidateQueue(offset + names.length, search)", hub)
        self.assertIn("this, workspace, offset, search", hub)
        source = hub.split("private void showRelationSourceActions(", 1)[1].split(
            "private void showEvidenceGroups(", 1)[0]
        self.assertIn("KnowledgeRelationPresentation.reviewableSourcePair(relation)", source)
        self.assertIn('relation.optString("source_review_sha256")', source)
        self.assertIn('relation.optString("other_review_sha256")', source)
        self.assertIn("previewFragment(", source)
        self.assertNotIn("KnowledgePythonBridge.", source)
        self.assertIn('!relation.optBoolean("live_source_pair")', presentation)
        for key in ("_verification", "_excerpt_available", "_fragment", "_review_sha256"):
            self.assertIn(key, presentation)
        self.assertIn("expectedSourceHash.equals(", hub)
        for folder in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / "res" / folder / "knowledge_strings.xml").getroot()}
            for name in ("knowledge_queue_filter_limit", "knowledge_queue_filter_empty",
                         "knowledge_queue_filter_count", "knowledge_relation_source_actions",
                         "knowledge_relation_review_inspected", "knowledge_relation_review_other"):
                self.assertIn(name, names)
