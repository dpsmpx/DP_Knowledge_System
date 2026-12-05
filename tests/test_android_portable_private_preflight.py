"""V2 private payload and preference preflight never installs data."""
import unittest
from pathlib import Path

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class PortablePrivatePreflightTests(unittest.TestCase):
    def test_preflight_has_no_writes_and_no_volume_fallback(self):
        plan = (JAVA / "KnowledgePortablePrivatePlan.java").read_text()
        for forbidden in ("mkdir(", "mkdirs(", "FileOutputStream", "renameTo(", ".delete(", "getExternalFilesDir(null)"):
            self.assertNotIn(forbidden, plan)
        self.assertIn("KnowledgeWorkspaceMigrationGuard.requirePortablePath(entry.path)", plan)
        self.assertIn("verified.settingsGroups < 0", plan)
        preview = (JAVA / "KnowledgePortableRestorePreview.java").read_text()
        self.assertIn("privateData.requireUnchanged(current.privateData)", preview)
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("result.privateData.databaseFiles", ui)
        self.assertNotIn("portableJournalInstall(", ui)

    def test_settings_are_authenticated_and_validated_before_return(self):
        package = (JAVA / "KnowledgeMigrationPackage.java").read_text()
        self.assertIn("KnowledgeMigrationPreferences.validatePortable(clear)", package)
        self.assertIn("Arrays.fill(clear, (byte) 0)", package)
        self.assertIn("Arrays.fill(envelope, (byte) 0)", package)
        prefs = (JAVA / "KnowledgeMigrationPreferences.java").read_text()
        self.assertIn("if (strict) requireExactType(typed)", prefs)
