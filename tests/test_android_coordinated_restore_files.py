"""File phase remains blocked, exclusive, and does not apply deferred payloads."""
import unittest
from pathlib import Path
JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class CoordinatedRestoreFileTests(unittest.TestCase):
    def test_exclusive_create_and_readback(self):
        writer = (JAVA / "KnowledgePortableFileInstall.java").read_text()
        self.assertIn("OsConstants.O_EXCL", writer)
        self.assertIn("OsConstants.O_NOFOLLOW", writer)
        self.assertIn("fd.sync()", writer)
        self.assertIn("KnowledgePortableNotebookPlan.matches(target, entry, access)", writer)
        self.assertNotIn("renameTo(", writer)
        self.assertNotIn(".delete(", writer)

    def test_pending_binding_required_and_no_activation(self):
        code = (JAVA / "KnowledgePortableRestoreFiles.java").read_text()
        self.assertIn("KnowledgeWorkspaceOperations.LOCK", code)
        self.assertIn("KnowledgeWorkspaceRoute.pendingRecoveryPath(", code)
        self.assertIn("requireMarker(marker, preview.journalSha256, packageSha)", code)
        self.assertIn("if (item.databaseDeferred) continue;", code)
        self.assertIn("requireJournal(verified, preview, live)", code)
        self.assertNotIn("portableRestorePendingFinish(", code)
        self.assertNotIn("KnowledgeMigrationPreferences.restore(", code)
        self.assertNotIn("KnowledgePortableRestoreFiles.install(", (JAVA / "KnowledgeMigrationActivity.java").read_text())
