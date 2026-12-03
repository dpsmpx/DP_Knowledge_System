"""V2 policy classifies candidates without applying any preferences or databases."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class PortableRestorePolicyTests(unittest.TestCase):
    def test_explicit_allowlist_and_database_deferral(self):
        policy = (JAVA / "KnowledgePortableRestorePolicy.java").read_text()
        self.assertIn('!"app".equals(group)', policy)
        self.assertIn('case "pref_key__editor_font_size":', policy)
        self.assertNotIn('case "pref_key__notebook_directory":', policy)
        self.assertNotIn('case "pref_key__is_disallow_screenshots":', policy)
        self.assertIn('lower.startsWith("databases/")', policy)
        self.assertIn('name.endsWith("-wal")', policy)
        self.assertNotIn("SharedPreferences", policy)
        self.assertNotIn("SQLiteDatabase", policy)
        plan = (JAVA / "KnowledgePortablePrivatePlan.java").read_text()
        self.assertIn("KnowledgePortableRestorePolicy.deferredDatabase(entry.path)", plan)
        self.assertIn("portableSettingsEntries != current.portableSettingsEntries", plan)
        self.assertIn("item.databaseDeferred", plan)
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("result.privateData.deferredSettingsEntries", ui)
        self.assertNotIn("portableJournalInstall(", ui)
