"""Real-model probe remains explicit, synthetic and separate from weight-free QA."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class E5RetrievalBenchmarkRouteTests(unittest.TestCase):
    def test_explicit_real_weight_route(self):
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        settings = (JAVA / "KnowledgeModelSettingsDialog.java").read_text()
        runner = (JAVA / "KnowledgeE5RetrievalBenchmark.java").read_text()
        block = hub.split("private void runLocalE5RetrievalBenchmark(", 1)[1].split(
            "private void runE5TokenizerGoldenQa(", 1)[0]
        self.assertIn("this::runLocalE5RetrievalBenchmark", hub)
        self.assertIn("confirmE5RetrievalBenchmark(entry)", settings)
        self.assertIn("e5RetrievalBenchmark.run(entry)", settings)
        for marker in ("client.open(modelPackages, entry)", "client.embed(tokens.encode(purpose, text))",
                       "modelGeneration.get() == operation", "client.close()", "installedManifestSha256(entry)"):
            self.assertIn(marker, block)
        for forbidden in ("readSelectedNote", "readSelectedSource", "KnowledgeLocalIndex", "KnowledgeLlmClient",
                          "KnowledgeModelMeasurementStore.save"):
            self.assertNotIn(forbidden, block)
        for marker in ("PASSAGES", "QUERIES", "GOLD", "recall5", "recall10", "mrr10", "precision5", "corpusSha256"):
            self.assertIn(marker, runner)
        for folder in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_models_e5_retrieval", "knowledge_models_e5_retrieval_warning",
                             "knowledge_models_e5_retrieval_report"} <= names)
