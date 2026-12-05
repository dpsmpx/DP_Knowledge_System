"""The portable notebook preview must not activate or write a workspace."""
import unittest
from pathlib import Path

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableNotebookPreflightTests(unittest.TestCase):
    def test_notebook_plan_is_read_only_and_rechecked(self):
        plan = (JAVA / "KnowledgePortableNotebookPlan.java").read_text(encoding="utf-8")
        for forbidden in ("mkdir(", "mkdirs(", "FileOutputStream", "renameTo(", ".delete("):
            self.assertNotIn(forbidden, plan)
        self.assertIn("verified.stagedFile(entry)", plan)
        self.assertIn("Status.IDENTICAL : Status.CONFLICT", plan)
        self.assertIn("Duplicate portable notebook destination", plan)
        preview = (JAVA / "KnowledgePortableRestorePreview.java").read_text(encoding="utf-8")
        self.assertIn("KnowledgePortableNotebookPlan.inspect(", preview)
        self.assertIn("notebook.requireUnchanged(current.notebook)", preview)
        self.assertNotIn("portableJournalInstall", preview)

    def test_ui_reports_conflicts_without_install(self):
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text(encoding="utf-8")
        self.assertIn("result.notebook.missing, result.notebook.identical, result.notebook.conflicts", ui)
        self.assertNotIn("portableJournalInstall(", ui)
