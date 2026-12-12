"""Coordinated activation is distinct from installation and legacy recovery."""
import unittest
from pathlib import Path
JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class CoordinatedRestoreFinishTests(unittest.TestCase):
    def test_finish_requires_complete_confirmed_preview_and_live_recheck(self):
        code = (JAVA / "KnowledgePortableRestoreFinish.java").read_text()
        self.assertIn("!confirmed || preview == null || !preview.pending || preview.missingJournal", code)
        self.assertIn("KnowledgePortablePackageBinding.digest(verified, access)", code)
        self.assertIn("synchronized (KnowledgeWorkspaceOperations.LOCK)", code)
        self.assertLess(code.index("requireComplete(preview.notebook"), code.index("preview.recheck("))
        self.assertLess(code.index("preview.recheck("), code.index("portableRestoreCoordinatedFinish("))
        self.assertIn("requireMarker(marker, preview.journalSha256, confirmedPackageSha)", code)
        self.assertIn("privateData.settingsEntries != 0", code)
        self.assertIn("&& !confirmedDeferred", code)
        self.assertIn("route.status != KnowledgeWorkspaceRoute.Status.SCOPED", code)
        bridge = (JAVA / "KnowledgePythonBridge.java").read_text()
        self.assertIn('"portable_restore_coordinated_finish".equals(method)', bridge)
        for name in ("KnowledgeMigrationActivity.java", "KnowledgePortableRestoreFiles.java",
                     "KnowledgePortableRestoreResume.java", "KnowledgePortableRestorePrepare.java"):
            caller = (JAVA / name).read_text()
            self.assertNotIn("portableRestoreCoordinatedFinish(", caller)
            if name == "KnowledgeMigrationActivity.java":
                self.assertIn("KnowledgePortableRestoreFinish.finish(", caller)
            else:
                self.assertNotIn("KnowledgePortableRestoreFinish.finish(", caller)
