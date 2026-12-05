"""Bounded backward-compatible M6 history and one-shot ranking only."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]/"third_party/markor/app/src/main"
JAVA=ROOT/"java/net/gsantner/markor/knowledge"

class PersonalizationHistoryTest(unittest.TestCase):
    def test_authenticated_atomic_history_and_explicit_restore(self):
        history=(JAVA/"KnowledgePersonalizationHistory.java").read_text()
        store=(JAVA/"KnowledgePersonalizationStore.java").read_text()
        ui=(JAVA/"KnowledgePersonalizationDialog.java").read_text()
        for marker in ("MAX_VERSIONS=3","LEGACY_MAGIC=0x44504d36","Duplicate version",
                       "Trailing history bytes","Version content mismatch","seen.add(old.version)"):
            self.assertIn(marker,history)
        for marker in ("if (hasRecord(file)) old = read(file,rootKey,live)",
                       "KnowledgePersonalizationHistory.prepend(old,checkpoint)",
                       "KnowledgePersonalizationHistory.decode(plain)",
                       "cipher.updateAAD(aad(rootKey))","file.finishWrite(stream)"):
            self.assertIn(marker,store)
        self.assertIn("this::chooseVersion",ui)
        self.assertIn("knowledge_personalization_version_restore_confirm",ui)
        self.assertIn("model=checkpoint.model;evaluatedModel=null",ui)
        for folder in ("values","values-ru"):
            names={e.get("name") for e in ET.parse(ROOT/"res"/folder/"knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_personalization_version_choose",
                             "knowledge_personalization_preview_gate",
                             "knowledge_personalization_preview_row"}<=names)

    def test_evaluated_preview_only_same_fresh_candidates(self):
        ui=(JAVA/"KnowledgePersonalizationDialog.java").read_text()
        model=(JAVA/"KnowledgePersonalizationModel.java").read_text()
        preview=ui.split("private void previewQuery()",1)[1].split("private void deleteCheckpoint()",1)[0]
        self.assertIn("if(model==fitted && !report.regressed) evaluatedModel=fitted",ui)
        for marker in ("evaluatedModel!=fitted","activity.personalizationCandidates(question,session,generation)",
                       "activity.personalizationCurrent(row,session,generation)",
                       "KnowledgePersonalizationModel.preview(fitted,features,this::live)",
                       "activity.personalizationGeneration()!=generation"):
            self.assertIn(marker,preview)
        self.assertNotIn("KnowledgePersonalizationStore",preview)
        self.assertNotIn("KnowledgePythonBridge",preview)
        self.assertIn("features.size()>12",model)
        self.assertIn("Integer.compare(a.index,b.index)",model)
