"""AndroidX default persistence is coordinated before resource inflation."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/opoc"


class PreferenceDataStoreTests(unittest.TestCase):
    def test_adapter_installed_before_inflation_and_original_file_preserved(self):
        fragment = (JAVA / "frontend/base/GsPreferenceFragmentBase.java").read_text()
        create = fragment.split("void onCreatePreferences(", 1)[1].split("private void tintPreferenceIcons", 1)[0]
        self.assertLess(create.index("setPreferenceDataStore("), create.index("addPreferencesFromResource("))
        self.assertIn("getSharedPreferencesName(), Context.MODE_PRIVATE", create)
        self.assertIn("registerPreferenceChangedListener(preferences, this)", fragment)
        code = (JAVA / "model/GsCoordinatedPreferenceDataStore.java").read_text()
        self.assertIn("GsPreferenceWriteBarrier.editor(preferences.edit())", code)
        for kind in ("String", "StringSet", "Int", "Long", "Float", "Boolean"):
            self.assertIn("editor().put" + kind + "(", code)
            self.assertIn("preferences.get" + kind + "(", code)
        self.assertNotIn("KnowledgeWorkspaceOperations", code)
