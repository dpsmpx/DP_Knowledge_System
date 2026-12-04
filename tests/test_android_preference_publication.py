"""Property backend publication and restore share a short separate monitor."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner"


class PreferencePublicationTests(unittest.TestCase):
    def test_backend_writes_and_editor_publication(self):
        code = (JAVA / "opoc/model/GsSharedPreferencesPropertyBackend.java").read_text()
        lines = code.splitlines()
        writes = [i for i, line in enumerate(lines)
                  if ".edit()." in line and (".apply();" in line or ".commit();" in line)]
        self.assertEqual(14, len(writes))
        for i in writes:
            self.assertIn("synchronized (GsPreferenceWriteBarrier.LOCK)", lines[i - 1])
        self.assertIn("return GsPreferenceWriteBarrier.editor(_prefApp.edit());", code)
        barrier = (JAVA / "opoc/model/GsPreferenceWriteBarrier.java").read_text()
        self.assertIn("synchronized (LOCK) { return delegate.commit(); }", barrier)
        self.assertIn("synchronized (LOCK) { delegate.apply(); }", barrier)
        self.assertNotIn("import net.gsantner.markor", barrier)

    def test_restore_guard_and_readback_are_in_short_monitor(self):
        code = (JAVA / "markor/knowledge/KnowledgePortableSettingsApply.java").read_text()
        method = code.split("static int applySelected(", 1)[1].split("static int apply(", 1)[0]
        section = method.split("synchronized (GsPreferenceWriteBarrier.LOCK) {", 1)[1]
        self.assertIn("requireLocal(plan, store.snapshot(), Collections.emptyMap())", section)
        self.assertIn("store.commit(values)", section)
        self.assertIn("requireLocal(plan, store.snapshot(), values)", section)
        self.assertNotIn("KnowledgePortableSettingsPlan.inspect(", section)
        self.assertNotIn("KnowledgeWorkspaceOperations.LOCK", section)
