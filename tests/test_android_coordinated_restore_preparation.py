"""Mixed v2 preparation never activates a workspace; UI uses confirmed coordinator."""
import unittest
from pathlib import Path
JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class CoordinatedRestorePreparationTests(unittest.TestCase):
    def test_prepare_rechecks_and_retains_pending_route(self):
        code = (JAVA / "KnowledgePortableRestorePrepare.java").read_text()
        self.assertIn("synchronized (KnowledgeWorkspaceOperations.LOCK)", code)
        self.assertIn("confirmedPackageSha.equals(KnowledgePortablePackageBinding.digest(verified, access))", code)
        self.assertLess(code.index("preview.recheck("), code.index("portableJournalPrepareCoordinated("))
        self.assertIn("KnowledgeWorkspaceRoute.pendingRecoveryPath(", code)
        self.assertNotIn("portableRestorePendingFinish(", code)
        self.assertNotIn("KnowledgePendingRestore.finish(", code)
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("KnowledgePortableRestorePrepare.prepare(", ui)
        self.assertNotIn("portableJournalPrepareCoordinated(", ui)
