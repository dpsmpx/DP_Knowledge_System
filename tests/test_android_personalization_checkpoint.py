"""Explicit device-local encrypted M6 checkpoints are isolated from the journal."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]/"third_party/markor/app/src/main"
JAVA=ROOT/"java/net/gsantner/markor/knowledge"

class PersonalizationCheckpointTest(unittest.TestCase):
    def test_device_local_encryption_and_access(self):
        store=(JAVA/"KnowledgePersonalizationStore.java").read_text()
        for marker in ('AndroidKeyStore','AES/GCM/NoPadding','cipher.updateAAD(aad(rootKey))',
                       'getNoBackupFilesDir()', 'new AtomicFile(file)', 'file.finishWrite(stream)',
                       'file.failWrite(stream)', 'require(live)', 'key(false)', 'MAX_PACKET',
                       'Arrays.fill(plain', 'file.delete()'):
            self.assertIn(marker,store)
        self.assertNotIn("getSharedPreferences(",store)
        self.assertNotIn("KnowledgePythonBridge",store)
        ui=(JAVA/"KnowledgePersonalizationDialog.java").read_text()
        for operation in ("save","load","delete"):
            self.assertIn("KnowledgePersonalizationStore."+operation+"(",ui)
        self.assertEqual(3,ui.count("KnowledgeWorkspaceRoute.rootKey(notebook)"))
        self.assertEqual(3,ui.count("session.runWorkspace(session.workspace(),path->"))
        self.assertIn("checkpoint.model",ui)
        self.assertIn("checkpoint.labels",ui)
        for folder in ("values","values-ru"):
            names={e.get("name") for e in ET.parse(ROOT/"res"/folder/"knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_personalization_checkpoint_save_confirm",
                             "knowledge_personalization_checkpoint_load_confirm",
                             "knowledge_personalization_checkpoint_delete_confirm"}<=names)
    def test_checkpoint_identity_bound_to_exact_dataset(self):
        model=(JAVA/"KnowledgePersonalizationModel.java").read_text()
        for marker in ("CHECKPOINT_SCHEMA = 1","MAX_CHECKPOINT_BYTES = 32_768",
                       "sameRows(expected.train, model.split.train)",
                       "sameRows(expected.validation, model.split.validation)",
                       "validateRows(labels)", "in.read() != -1","Double.isFinite(weights[i])"):
            self.assertIn(marker,model)
