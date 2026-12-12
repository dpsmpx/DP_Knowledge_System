"""Native diagnostic cancellation is scoped to private SQLite copies."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class SqliteDiagnosticCancellationTests(unittest.TestCase):
    def test_native_query_signal_and_access_wiring(self):
        for name in ("KnowledgePortableDatabaseOffline", "KnowledgePortableDatabaseSchema",
                     "KnowledgePortableWalRecovery"):
            code = (JAVA / (name + ".java")).read_text()
            self.assertIn("scope.signal()", code)
            self.assertIn("scope.check()", code)
            self.assertIn("catch (OperationCanceledException cancelled)", code)
            self.assertNotIn("rawQuery(\"PRAGMA integrity_check(1)\", null)", code)
        report = (JAVA / "KnowledgePortableDatabaseReport.java").read_text()
        self.assertIn("integrityAndSchemaOk(copy, live)", report)
        self.assertIn("recoverNative(copy, expected, live)", report)
        scope = (JAVA / "KnowledgeSqliteDiagnosticCancellation.java").read_text()
        for fragment in ("owner.isInterrupted()", "System.nanoTime()", "access.allowed()",
                         "signal.cancel()", "watchdog.shutdownNow()", "scheduleWithFixedDelay"):
            self.assertIn(fragment, scope)
        self.assertNotIn("SQLiteDatabase", scope)
        self.assertNotIn(".delete(", scope)
