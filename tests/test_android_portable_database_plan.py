"""Database family diagnostics cannot activate or install SQLite."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableDatabasePlanTests(unittest.TestCase):
    def test_header_and_family_report_are_diagnostic_only(self):
        code = (JAVA / "KnowledgePortableDatabasePlan.java").read_text()
        for name in ("ORPHAN_SIDECARS", "RECOVERY_REQUIRED", "UNKNOWN_FORMAT", "OFFLINE_CHECK_REQUIRED", "DERIVED"):
            self.assertIn(name, code)
        for forbidden in ("SQLiteDatabase", "FileOutputStream", "renameTo(", ".delete(", "execSQL("):
            self.assertNotIn(forbidden, code)
        plan = (JAVA / "KnowledgePortablePrivatePlan.java").read_text()
        self.assertIn("KnowledgePortableDatabasePlan.header(verified.stagedFile(entry), entry.bytes)", plan)
        self.assertIn("sidecarBases.contains(entry.path)", plan)
        self.assertIn("databasePlan.requireUnchanged(current.databasePlan)", plan)
        self.assertIn("if (item.databaseDeferred) continue;", (JAVA / "KnowledgePortableRestoreFiles.java").read_text())
        self.assertIn("result.privateData.databasePlan.offlineCheck", (JAVA / "KnowledgeMigrationActivity.java").read_text())
