"""WAL recovery is isolated from live databases and activation."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableWalRecoveryTests(unittest.TestCase):
    def test_native_checkpoint_and_closed_standalone_readback(self):
        code = (JAVA / "KnowledgePortableWalRecovery.java").read_text()
        for fragment in ("KnowledgePortableWalPlan.inspect(verified, family, access)",
                         "preview.recheck(", "KnowledgePortableRestoreFiles.requireMarker(",
                         'new File(scratch, "snapshot.sqlite")', 'new File(scratch, "snapshot.sqlite-wal")',
                         "SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING", "PRAGMA wal_checkpoint(FULL)",
                         "cursor.getLong(1) != expected.frames", "cursor.getLong(2) != expected.frames",
                         "PRAGMA journal_mode=DELETE", "KnowledgePortableDatabaseOffline.integrityAndSchemaOk(copy, scope)",
                         "copy.length() != expected.committedPages * expected.pageSize",
                         "KnowledgePortableDatabasePlan.Header.ROLLBACK_MODE"):
            self.assertIn(fragment, code)
        for forbidden in ('new File(scratch, "snapshot.sqlite-shm")', "CREATE_IF_NECESSARY",
                          "portableRestoreCoordinatedFinish(", ".target", "renameTo("):
            self.assertNotIn(forbidden, code)
        self.assertNotIn("KnowledgePortableWalRecovery.inspect(",
                         (JAVA / "KnowledgeMigrationActivity.java").read_text())
