"""M7 synthetic M6 uses disjoint training and matched FTS12 candidates."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]/"third_party/markor/app/src/main"
JAVA=ROOT/"java/net/gsantner/markor/knowledge"

class ComparativePersonalizationTest(unittest.TestCase):
    def test_disjoint_actual_training_and_matched_test(self):
        runner=(JAVA/"KnowledgeComparativeRetrievalRunner.java").read_text()
        fixture=(JAVA/"KnowledgeComparativePersonalization.java").read_text()
        train=runner.split("private static KnowledgePersonalizationModel.Model trainPersonal(",1)[1].split(
            "private static List<String> top(",1)[0]
        for marker in ('new File(sandbox,"training.sqlite")',"ensureDisjoint()","index.evidenceSearch(",
                       "index.matchesIndexedEvidenceSource","KnowledgePersonalizationModel.split(labels)",
                       "split.train.size()!=16||split.validation.size()!=8","KnowledgePersonalizationModel.train(split,access)"):
            self.assertIn(marker,train)
        self.assertNotIn("KnowledgeComparativeRetrieval.grade(",train)
        for marker in ("KnowledgePersonalizationModel.features","KnowledgePersonalizationModel.preview",
                       "KnowledgeLlmEvidence.excerpt","M6 changed candidate set","corpusSha256()"):
            self.assertIn(marker,fixture)
        self.assertIn("KnowledgeComparativePersonalization.rank(personal,question,shortlist,access)",runner)
        self.assertIn("KnowledgeComparativeRetrieval.paired(matchedFull,rerankedFull",runner)
        self.assertNotIn("KnowledgePersonalizationStore",runner+fixture)

    def test_metrics_and_report(self):
        source=(JAVA/"KnowledgeComparativeRetrieval.java").read_text()
        hub=(JAVA/"KnowledgeHubActivity.java").read_text()
        for marker in ("candidateRecall","wins,ties,losses","Changed candidate set",
                       "model.ndcg5+1e-12<base.ndcg5"):
            self.assertIn(marker,source)
        self.assertIn('comparativeMetrics("FTS4 / 12", report.fts12)',hub)
        self.assertIn('comparativeMetrics("M6 / FTS4 / 12", report.personalized)',hub)
        self.assertIn("report.trainingSha256",hub)
        for folder in ("values","values-ru"):
            names={e.get("name") for e in ET.parse(ROOT/"res"/folder/"knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_models_comparative_m6","knowledge_models_comparative_m6_regressed",
                             "knowledge_models_comparative_m6_not_regressed"}<=names)
