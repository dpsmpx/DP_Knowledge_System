"""Offline SQLite validation cannot publish a live database or activate a workspace."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableDatabaseOfflineTests(unittest.TestCase):
    def test_isolated_bounded_read_only_diagnostic(self):
        code = (JAVA / "KnowledgePortableDatabaseOffline.java").read_text()
        for fragment in ("OFFLINE_CHECK_REQUIRED", "main.bytes > MAX_BYTES",
                         "SQLiteDatabase.OPEN_READONLY", "corrupt -> {}",
                         "PRAGMA integrity_check(1)", "preview.recheck(",
                         "KnowledgePortableRestoreFiles.requireMarker(",
                         "new File(scratch, \"snapshot.sqlite\")",
                         "KnowledgePortableNotebookPlan.matches(copy, main, access)",
                         "try (Scratch ignored", "KnowledgePortableDatabasePlan.Header.ROLLBACK_MODE"):
            self.assertIn(fragment, code)
        for forbidden in ("OPEN_READWRITE", "CREATE_IF_NECESSARY", "execSQL(",
                          "portableRestoreCoordinatedFinish(", ".target", "renameTo("):
            self.assertNotIn(forbidden, code)
        self.assertNotIn("KnowledgePortableDatabaseOffline.inspect(",
                         (JAVA / "KnowledgeMigrationActivity.java").read_text())

    def test_normal_and_stale_cleanup_share_strict_validation(self):
        code = (JAVA / "KnowledgePortableDatabaseOffline.java").read_text()
        self.assertIn("final File[] children = validatedChildren(dir)", code)
        self.assertIn("final File[] children = validatedChildren(directory)", code)
        self.assertIn("child.isFile() && child.equals(child.getCanonicalFile())", code)
        self.assertIn("if (!isScratchFile(child)) throw new IOException", code)
        self.assertIn("if (!isScratchDirectory(directory) || !isScratchFile(child) || !child.delete())", code)
        self.assertIn("if (!oldEnough(child, now))", code)
