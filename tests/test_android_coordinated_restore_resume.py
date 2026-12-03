"""Restart resume reconstructs a read-only pending preview, never activates."""
import unittest
from pathlib import Path
JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class CoordinatedRestoreResumeTests(unittest.TestCase):
    def test_pending_plan_and_confirmed_resume_are_separate_from_fresh_prepare(self):
        plan = (JAVA / "KnowledgePortableWorkspacePlan.java").read_text()
        self.assertIn("KnowledgeWorkspaceRoute.pendingRecoveryPath(", plan)
        self.assertIn("KnowledgePortableRestoreFiles.requireMarker(marker, hash, packageSha)", plan)
        self.assertIn("Installed pending journal missing or changed", plan)
        preview = (JAVA / "KnowledgePortableRestorePreview.java").read_text()
        self.assertIn("KnowledgePortableWorkspacePlan.inspectPending(", preview)
        self.assertIn("!packageSha.equals(current.packageSha)", preview)
        resume = (JAVA / "KnowledgePortableRestoreResume.java").read_text()
        self.assertIn("!preview.pending", resume)
        self.assertLess(resume.index("preview.recheck("), resume.index("KnowledgePortableRestoreFiles.install("))
        self.assertNotIn("portableRestorePendingFinish(", resume)
        self.assertNotIn("portableJournalPrepareCoordinated(", resume)
        prepare = (JAVA / "KnowledgePortableRestorePrepare.java").read_text()
        self.assertIn("|| preview.pending ||", prepare)
        self.assertNotIn("KnowledgePortableRestoreResume.resume(", (JAVA / "KnowledgeMigrationActivity.java").read_text())
