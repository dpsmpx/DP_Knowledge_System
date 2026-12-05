"""M7 uses the real Android index only inside a dedicated synthetic sandbox."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]/"third_party/markor/app/src/main"
JAVA=ROOT/"java/net/gsantner/markor/knowledge"

class ComparativeRetrievalTest(unittest.TestCase):
    def test_isolated_actual_index_and_same_corpus(self):
        runner=(JAVA/"KnowledgeComparativeRetrievalRunner.java").read_text()
        for marker in ("context.getCacheDir()", "dpks-m7-comparative-", 'new File(sandbox,"fixture.sqlite")',
                       "index.synchronize(vault,snapshot", "index.beginEmbedding(", "index.appendEmbeddingBatch(",
                       "index.evidenceSearch(question", "index.semanticSearch(KEY,query",
                       "KnowledgeHybridRanking.combine(l,s", "KnowledgeComparativeRetrieval.metrics(lexical,ft)",
                       "KnowledgeComparativeRetrieval.metrics(semantic,st)", "KnowledgeComparativeRetrieval.metrics(hybrid,ht)",
                       "remove(sandbox,sandbox.getCanonicalPath())", "KnowledgeEmbeddingVectors.normalize"):
            self.assertIn(marker,runner)
        for forbidden in ("getNotebookDirectory", "KnowledgePythonBridge","KnowledgeLlmClient","HttpURLConnection"):
            self.assertNotIn(forbidden,runner)
        corpus=(JAVA/"KnowledgeComparativeRetrieval.java").read_text()
        self.assertIn("if(POSITIVE[q].length==0)",corpus)
        self.assertIn("precision+=(double)hits/K",corpus)
        self.assertIn("Duplicate ranked candidate",corpus)
        self.assertIn("corpusSha256()",corpus)

    def test_explicit_real_model_route_and_weight_free_qa(self):
        hub=(JAVA/"KnowledgeHubActivity.java").read_text()
        ui=(JAVA/"KnowledgeModelSettingsDialog.java").read_text()
        qa=(JAVA/"KnowledgeDeviceQaRunner.java").read_text()
        block=hub.split("private void runComparativeE5Benchmark(",1)[1].split(
            "private void runLocalE5RetrievalBenchmark(",1)[0]
        self.assertIn("this::runComparativeE5Benchmark",hub)
        self.assertIn("confirmComparativeBenchmark(entry)",ui)
        self.assertIn("e5ComparativeBenchmark.run(entry)",ui)
        for marker in ("client.open(modelPackages, entry)","client.embed(tokens.encode(purpose, text))",
                       "KnowledgeComparativeRetrievalRunner.run(this", "installedManifestSha256(entry)",
                       "modelGeneration.get() == operation","client.close()"):
            self.assertIn(marker,block)
        self.assertIn("KnowledgeComparativeRetrievalRunner.run(context",qa)
        self.assertIn("artificial vectors only, no weights or model quality measurement",qa)
        for folder in ("values","values-ru"):
            names={e.get("name") for e in ET.parse(ROOT/"res"/folder/"knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_models_comparative","knowledge_models_comparative_metrics",
                             "knowledge_models_comparative_warning"}<=names)
