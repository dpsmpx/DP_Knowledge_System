"""Stage 21 codec integration must remain scoped and dormant until opt-in wiring."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class ScopedBackupCaptureTests(unittest.TestCase):
    def test_scoped_capture_and_legacy_codec(self):
        scope = (JAVA / "KnowledgeBackupScope.java").read_text()
        capture = (JAVA / "KnowledgeScopedBackupSnapshot.java").read_text()
        archive = (JAVA / "KnowledgePortableArchive.java").read_text()
        cipher = (JAVA / "KnowledgePortableCipher.java").read_text()
        self.assertIn("KnowledgeWorkspaceRoute.inspect(base, root)", scope)
        self.assertIn("encode().equals(liveGrant.current())", scope)
        self.assertIn("KnowledgeWorkspaceOperations.isSelectionCurrent(epoch)", scope)
        self.assertIn("route.status != status", scope)
        self.assertIn("synchronized (KnowledgeWorkspaceOperations.LOCK)", capture)
        self.assertIn("KnowledgePythonBridge.journalExportInfo(context, workspace.getAbsolutePath())", capture)
        self.assertIn("KnowledgePortableArchive.verifySnapshot(", capture)
        self.assertIn("requireCurrentFile(journal, entry, cancelled)", archive)
        self.assertIn("requireCurrentFile(file, actual.get(", archive)
        self.assertIn("after.equals(files)", archive)
        self.assertIn("DPKSZIP1", archive)
        self.assertIn("'D', 'P', 'K', 'S', 'B', '0', '0', '2'", cipher)
        self.assertNotIn("knowledge_workspace_v1", capture)
        self.assertNotIn("WorkManager", capture)
        self.assertNotIn("renameTo(", capture)
        worker = (JAVA / "KnowledgeDailyBackupWorker.java").read_text()
        self.assertIn("KnowledgeScopedBackupSnapshot.prepare(", worker)
        self.assertIn("KnowledgeDailyBackup.allowed(context, grant)", worker)
        self.assertIn("KnowledgeDailyBackup.publish(", worker)
        self.assertNotIn("knowledge_workspace_v1", worker)
