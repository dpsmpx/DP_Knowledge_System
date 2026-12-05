"""Restart resume reconstructs a read-only pending preview, never activates."""
import unittest
from pathlib import Path
JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class CoordinatedRestoreResumeTests(unittest.TestCase):
    def test_pending_plan_and_confirmed_resume_are_separate_from_fresh_prepare(self):
        plan = (JAVA / "KnowledgePortableWorkspacePlan.java").read_text()
        self.assertIn("KnowledgeWorkspaceRoute.pendingRecoveryPath(", plan)
        self.assertIn("KnowledgePortableRestoreFiles.requireMarker(marker, hash, packageSha)", plan)
        self.assertIn("Installed pending journal changed", plan)
        self.assertIn("requireEarlyLayout(scoped)", plan)
        self.assertIn("missingJournal != current.missingJournal", plan)
        preview = (JAVA / "KnowledgePortableRestorePreview.java").read_text()
        self.assertIn("KnowledgePortableWorkspacePlan.inspectMode(", preview)
        self.assertIn("root, confirmedRootKey, expectedEpoch, pending, live)", preview)
        self.assertIn("inspectLocked(context, verified, destination, confirmedRootKey, expectedEpoch, true, () -> true)", preview)
        self.assertIn("inspectLocked(context, verified, destination, confirmedRootKey, expectedEpoch, false, () -> true)", preview)
        self.assertIn("inspectMode(verified, privateDirectory, selectedRoot, confirmedRootKey, expectedEpoch, true, () -> true)", plan)
        self.assertIn("!packageSha.equals(current.packageSha)", preview)
        resume = (JAVA / "KnowledgePortableRestoreResume.java").read_text()
        self.assertIn("!preview.pending", resume)
        self.assertLess(resume.index("preview.recheck("), resume.index("KnowledgePortableRestoreFiles.install("))
        self.assertNotIn("portableRestorePendingFinish(", resume)
        self.assertNotIn("portableJournalPrepareCoordinated(", resume)
        prepare = (JAVA / "KnowledgePortableRestorePrepare.java").read_text()
        self.assertIn("|| preview.pending ||", prepare)
        self.assertIn("KnowledgePortableRestoreResume.resume(", (JAVA / "KnowledgeMigrationActivity.java").read_text())

    def test_early_repair_is_explicit_and_precedes_verified_file_install(self):
        resume = (JAVA / "KnowledgePortableRestoreResume.java").read_text()
        self.assertLess(resume.index("preview.recheck("), resume.index("portableJournalRepairCoordinated("))
        self.assertLess(resume.index("preview.notebook.conflicts"), resume.index("portableJournalRepairCoordinated("))
        self.assertLess(resume.index("portableJournalRepairCoordinated("), resume.index("preview.requireAfterRepair(ready)"))
        self.assertLess(resume.index("preview.requireAfterRepair(ready)"), resume.index("KnowledgePortableRestoreFiles.install("))
        preview = (JAVA / "KnowledgePortableRestorePreview.java").read_text()
        self.assertIn("expectedMissing != current.missingJournal", preview)
        self.assertIn("requireSame(current, false)", preview)
        bridge = (JAVA / "KnowledgePythonBridge.java").read_text()
        self.assertIn('"portable_journal_repair_coordinated".equals(method)', bridge)
        self.assertIn('"portable_journal_prepare_coordinated".equals(method)', bridge)
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        self.assertNotIn("portableJournalRepairCoordinated(", ui)
