"""Portable settings preview does not apply preferences or activate journals."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableSettingsPlanTests(unittest.TestCase):
    def test_authenticated_read_only_plan(self):
        code = (JAVA / "KnowledgePortableSettingsPlan.java").read_text()
        for required in ("KnowledgePortableRestoreFinish.requireComplete(",
                         "preview.recheck(context, verified, destination)",
                         "KnowledgePortableRestoreFiles.requireMarker(",
                         "KnowledgeNotesCrypto.decrypt(envelope, password)",
                         "KnowledgeMigrationPreferences.validatePortable(clear)",
                         "KnowledgeMigrationPreferences.portableValues(settings)",
                         "KnowledgePortablePackageBinding.digest(verified)",
                         "Arrays.fill(clear, (byte) 0)",
                         "requireUnchanged("):
            self.assertIn(required, code)
        for forbidden in (".edit()", ".commit()", ".apply()", "portableRestoreCoordinatedFinish("):
            self.assertNotIn(forbidden, code)
        self.assertNotIn("KnowledgePortableSettingsPlan.inspect(",
                         (JAVA / "KnowledgeMigrationActivity.java").read_text())
