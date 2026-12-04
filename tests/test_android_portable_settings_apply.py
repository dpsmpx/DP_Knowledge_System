"""The portable settings write gate must remain separate from activation."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableSettingsApplyTests(unittest.TestCase):
    def test_selected_commit_guard_and_readback(self):
        code = (JAVA / "KnowledgePortableSettingsApply.java").read_text()
        for fragment in ("!confirmed", "KnowledgePortableSettingsPlan.inspect(",
                         "approved.requireUnchanged(current)", "selectedValues(approved, selection)",
                         "KnowledgePortableRestorePolicy.portablePreference(",
                         "KnowledgePortableRestorePrepare.requireRoot(",
                         "KnowledgePortableRestoreFiles.requireMarker(",
                         "requireLocal(plan, store.snapshot(), Collections.emptyMap())",
                         "requireLocal(plan, store.snapshot(), values)",
                         "return editor.commit();"):
            self.assertIn(fragment, code)
        for forbidden in ("editor.clear(", "editor.remove(", "editor.apply(", "portableRestoreCoordinatedFinish(",
                          "KnowledgeMigrationPreferences.restore("):
            self.assertNotIn(forbidden, code)
        self.assertNotIn("KnowledgePortableSettingsApply.apply(",
                         (JAVA / "KnowledgeMigrationActivity.java").read_text())
