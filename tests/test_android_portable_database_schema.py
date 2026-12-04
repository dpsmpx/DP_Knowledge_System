"""Schema metadata diagnostics never grant installation permissions."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableDatabaseSchemaTests(unittest.TestCase):
    def test_metadata_only_and_fail_closed_install_policy(self):
        code = (JAVA / "KnowledgePortableDatabaseSchema.java").read_text()
        for fragment in ("PRAGMA application_id", "PRAGMA user_version", "FROM sqlite_master",
                         "SQLiteDatabase.OPEN_READONLY", "MAX_OBJECTS", "MAX_SCHEMA_BYTES",
                         "DEFER_UNREGISTERED", "REBUILD_DERIVED", "exactMatch("):
            self.assertIn(fragment, code)
        for forbidden in ("OPEN_READWRITE", "execSQL(", "CREATE_IF_NECESSARY", "portableRestoreCoordinatedFinish("):
            self.assertNotIn(forbidden, code)
        self.assertIn("KnowledgePortableDatabaseSchema.inspect(copy, scope)",
                      (JAVA / "KnowledgePortableDatabaseOffline.java").read_text())
        self.assertIn("KnowledgePortableDatabaseOffline.integrityAndSchemaOk(copy, scope)",
                      (JAVA / "KnowledgePortableWalRecovery.java").read_text())
