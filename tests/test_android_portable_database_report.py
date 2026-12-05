"""Database report is a bounded count-only diagnostic, not installation."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableDatabaseReportTests(unittest.TestCase):
    def test_bounded_report_and_explicit_ui(self):
        code = (JAVA / "KnowledgePortableDatabaseReport.java").read_text()
        for fragment in ("MAX_FAMILIES = 4", "remaining -= bytes", "preview.recheck(",
                         "KnowledgePortableRestoreFiles.requireMarker(", "KnowledgePortableDatabaseOffline.check(",
                         "KnowledgePortableWalRecovery.check(", "guard(access)", "REBUILD_DERIVED", "next < total", "bytes > remaining || attempts >= MAX_FAMILIES"):
            self.assertIn(fragment, code)
        for forbidden in ("portableRestoreCoordinatedFinish(", ".target", "renameTo(", "getMessage()"):
            self.assertNotIn(forbidden, code)
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        section = ui.split("private void confirmPortableDatabaseDiagnostics(", 1)[1].split(
            "private void requestPortableSettingsPreview(", 1)[0]
        self.assertIn("knowledge_portable_database_diagnose_confirm", section)
        self.assertIn("KnowledgePortableDatabaseReport.inspect(", section)
        self.assertIn("() -> ownerCurrent(request, epoch)", section)
        self.assertIn("report.hasMore()", section)
        self.assertIn("request, report)", section)
        self.assertIn("report.next - start, report.next, report.total", section)
        self.assertIn("previous == null ? 0 : previous.next", section)
        self.assertIn("previous == null ? page : previous.append(page)", section)
        self.assertIn("page.start != next", code)
        self.assertIn("page.total != total", code)
        self.assertNotIn("KnowledgePortableRestoreFinish.finish(", section)

    def test_native_work_outside_workspace_monitor(self):
        code = (JAVA / "KnowledgePortableDatabaseReport.java").read_text()
        self.assertIn("return outsideWorkspaceLock(", code)
        self.assertIn("if (KnowledgeWorkspaceOperations.isHeldByCurrentThread())", code)
        self.assertIn("synchronized (KnowledgeWorkspaceOperations.LOCK) { before.check(); }", code)
        self.assertIn("final T result = work.run();", code)
        self.assertIn("synchronized (KnowledgeWorkspaceOperations.LOCK) { after.check(); }", code)
        self.assertEqual(2, code.count("() -> verifyPending(context, verified, destination, preview, live)"))
