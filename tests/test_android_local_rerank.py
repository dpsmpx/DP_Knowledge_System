"""M5 fixed-pair experiment is opt-in and does not change production retrieval."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src"
PKG = "java/net/gsantner/markor/knowledge"
MAIN = ROOT / "main" / PKG

class LocalRerankExperimentTest(unittest.TestCase):
    def test_native_rerank_distinct_role_and_bounded_fixed_pairs(self):
        client = (MAIN / "KnowledgeLocalGenerationClient.java").read_text()
        worker = (ROOT / "flavorAtest" / PKG / "KnowledgeLocalGenerationService.java").read_text()
        native = (ROOT / "flavorAtest/cpp/llama/generation.cpp").read_text()
        rerank = (MAIN / "KnowledgeLocalRerankBenchmark.java").read_text()
        self.assertIn("KnowledgeLocalRerankBenchmark.approved(entry)", client)
        self.assertIn("files.rerankingWeight(entry)", client)
        self.assertIn("KnowledgeLocalGenerationContract.RUN_RERANK", client)
        self.assertIn("KnowledgeLocalRerankBenchmark.approved(sha, size)", worker)
        self.assertIn("scorePairs(input.getFd(), KnowledgeLocalRerankBenchmark.prompts())", worker)
        self.assertLess(worker.index("verify(input, sha, size)"), worker.index("scorePairs(input.getFd()"))
        block = native.split("KnowledgeLocalGenerationService_scorePairs", 1)[1]
        for marker in ('llama_tokenize(vocab, "yes"', 'llama_tokenize(vocab, "no"',
                       "llama_get_logits_ith(context.get(), -1)", "llama_memory_clear(",
                       "llama_model_load_from_file_ptr", "std::isfinite", "kMaxPairs = 168"):
            self.assertIn(marker, block)
        self.assertNotIn("llama_sampler_sample", block)
        for marker in ("lexicalOrder()", "metrics(baseline, GOLD)", "metrics(reranked, GOLD)",
                       "Double.isFinite", "corpusSha256", "regressed"):
            self.assertIn(marker, rerank)

    def test_ui_never_activates_experiment_as_search_provider(self):
        hub = (MAIN / "KnowledgeHubActivity.java").read_text()
        ui = (MAIN / "KnowledgeModelSettingsDialog.java").read_text()
        block = hub.split("private void runLocalRerankBenchmark(", 1)[1].split(
            "private void runLocalE5RetrievalBenchmark(", 1)[0]
        self.assertIn("KnowledgeLocalGenerationClient.runRerank(this, modelFiles, entry)", block)
        self.assertIn("localGenerationActive = true", block)
        self.assertIn("modelGeneration.get() != operation", block)
        self.assertIn("report.regressed", block)
        self.assertIn("confirmLocalRerank(entry)", ui)
        self.assertIn("KnowledgeLocalGenerationClient.available() && KnowledgeLocalRerankBenchmark.approved(entry)", ui)
        for forbidden in ("KnowledgeLocalIndex", "KnowledgePythonBridge", "getPreferences(", "readSelectedNote", "HttpURLConnection"):
            self.assertNotIn(forbidden, block)
        for folder in ("values", "values-ru"):
            names = {node.get("name") for node in ET.parse(ROOT / "main/res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_models_rerank_experimental", "knowledge_models_rerank_report",
                             "knowledge_models_rerank_regressed"} <= names)
