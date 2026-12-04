"""Foreground cancellation reaches full restore preview without skipping checks."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableReadCancellationTests(unittest.TestCase):
    def test_live_access_propagates_through_recheck(self):
        report = (JAVA / "KnowledgePortableDatabaseReport.java").read_text()
        self.assertIn("preview.recheck(context, verified, destination, live)", report)
        preview = (JAVA / "KnowledgePortableRestorePreview.java").read_text()
        for fragment in ("plan.journalSha256, live)", "manifest(verified, live)",
                         "verified, root, live)", "context, verified, root, live)",
                         "plan.recheck(verified, context.getNoBackupFilesDir(), current, live)",
                         "KnowledgeWorkspaceOperations.requireReadAccess(live)"):
            self.assertIn(fragment, preview)
        plan = (JAVA / "KnowledgePortableWorkspacePlan.java").read_text()
        self.assertIn("digest(verified, access)", plan)
        self.assertIn("checkHash(source, journal.bytes, access)", plan)
        for name in ("KnowledgePortablePackageBinding", "KnowledgePortableJournalText",
                     "KnowledgePortableWorkspacePlan", "KnowledgePortableSourceReport"):
            self.assertIn("KnowledgeWorkspaceOperations.requireReadAccess(access)",
                          (JAVA / (name + ".java")).read_text())
