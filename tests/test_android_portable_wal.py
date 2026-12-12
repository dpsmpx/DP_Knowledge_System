"""WAL structural preflight remains diagnostic only."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableWalTests(unittest.TestCase):
    def test_strict_wal_checks_without_recovery_or_live_writes(self):
        code = (JAVA / "KnowledgePortableWalPlan.java").read_text()
        for fragment in ("3007000", "0x377f0682L", "0x377f0683L", "requireChecksum(frame, 16, sums)",
                         "requireChecksum(header, 24, sums)", "pages == 0", "paths.equals(family.paths)",
                         "KnowledgePortableNotebookPlan.matches(log, wal, access)", "MAX_BYTES"):
            self.assertIn(fragment, code)
        for forbidden in ("SQLiteDatabase", "FileOutputStream", "renameTo(", ".delete(", "execSQL("):
            self.assertNotIn(forbidden, code)
        self.assertIn("KnowledgePortableDatabaseOffline.purgeOldChecks(getCacheDir(),",
                      (JAVA / "KnowledgeMigrationActivity.java").read_text())
