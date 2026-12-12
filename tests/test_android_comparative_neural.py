from pathlib import Path
import unittest

ROOT=Path(__file__).resolve().parents[1]/"third_party/markor/app/src"
PKG="java/net/gsantner/markor/knowledge"

class ComparativeNeuralTest(unittest.TestCase):
    def test_numeric_only_worker_route(self):
        client=(ROOT/"main"/PKG/"KnowledgeLocalGenerationClient.java").read_text()
        worker=(ROOT/"flavorAtest"/PKG/"KnowledgeLocalGenerationService.java").read_text()
        contract=(ROOT/"main"/PKG/"KnowledgeComparativeNeural.java").read_text()
        self.assertIn("data.putIntArray(KnowledgeLocalGenerationContract.PAIR_IDS, comparativeIds)",client)
        self.assertIn("KnowledgeComparativeNeural.validate(",worker)
        self.assertIn("KnowledgeComparativeNeural.prompts(ids)",worker)
        self.assertIn("KnowledgeComparativeNeural.decode(result, ids.length)",worker)
        self.assertIn("MAX_PAIRS = 168",contract)
        self.assertIn("WATCHDOG_MS = 900_000L",contract)
        self.assertIn("KnowledgeComparativeRetrieval.document(d)",contract)
        self.assertNotIn("getStringArray",worker)

    def test_matched_actual_fts_and_no_activation(self):
        runner=(ROOT/"main"/PKG/"KnowledgeComparativeRetrievalRunner.java").read_text()
        block=runner.split("static NeuralReport runNeural(",1)[1].split(
            "private static KnowledgePersonalizationModel.Model trainPersonal(",1)[0]
        for marker in ('"dpks-m7-neural-"',"index.evidenceSearch(question,12)",
                       "index.matchesIndexedEvidenceSource","trainPersonal(sandbox,access,started)",
                       "KnowledgeComparativeNeural.selection(base)","scorer.score(ids)",
                       "KnowledgeComparativeRetrieval.paired(base,m6,f,p)",
                       "KnowledgeComparativeRetrieval.paired(base,m5.rows,f,n)"):
            self.assertIn(marker,block)
        self.assertNotIn("KnowledgePersonalizationStore",block)
        self.assertNotIn("KnowledgePythonBridge",block)
