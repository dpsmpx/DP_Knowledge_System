"""Mixed restore integration fixture must exercise the production copy loop."""
from pathlib import Path
import unittest

APP = Path(__file__).resolve().parents[1] / "third_party/markor/app/src"
JAVA = APP / "main/java/net/gsantner/markor/knowledge"
TEST = APP / "test/java/net/gsantner/markor/knowledge"


class MixedRecoveryTests(unittest.TestCase):
    def test_production_and_fixture_share_guarded_copy_loop(self):
        code = (JAVA / "KnowledgePortableRestoreFiles.java").read_text()
        self.assertIn("final Result copied = installPlanned(", code)
        self.assertIn("!KnowledgeWorkspaceOperations.isHeldByCurrentThread()", code)
        self.assertIn("if (item.databaseDeferred) continue;", code)
        self.assertIn("KnowledgePortableFileInstall.install(", code)
        fixture = (TEST / "KnowledgePortableMixedRecoveryTest.java").read_text()
        for fragment in ("writePortableWorkspace(", "stageAndVerify(", "installPlanned(",
                         'stage("stage-two")', "StandardOpenOption.CREATE_NEW",
                         "requireComplete(", "assertEquals(0, repeated.written)",
                         'assertFalse(roots.get("databases").exists())'):
            self.assertIn(fragment, fixture)
