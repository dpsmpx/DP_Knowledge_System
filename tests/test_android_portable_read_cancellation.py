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

    def test_only_immutable_metadata_cached_and_journal_still_hashed(self):
        package = (JAVA / "KnowledgeMigrationPackage.java").read_text()
        self.assertIn("entries = Collections.unmodifiableList(new ArrayList<>(checked))", package)
        self.assertIn("private volatile String portableBinding;", package)
        self.assertIn("KnowledgePortablePackageBinding.compute(this, access)", package)
        binding = (JAVA / "KnowledgePortablePackageBinding.java").read_text()
        self.assertIn("return verified.portableBinding(access)", binding)
        journal = (JAVA / "KnowledgePortableJournalText.java").read_text()
        self.assertIn("final byte[] bytes = new byte[(int) expectedBytes]", journal)
        self.assertIn("digest.update(bytes, offset, count)", journal)
        self.assertIn("if (input.read() != -1)", journal)
        self.assertIn("!expectedHash.equals(hash.toString())", journal)
        self.assertIn("ByteBuffer.wrap(bytes)", journal)
        self.assertNotIn("new ByteArrayOutputStream", journal)
        for name in ("KnowledgePortableNotebookPlan", "KnowledgePortablePrivatePlan"):
            self.assertIn("matches(verified.stagedFile(entry), entry, access)", (JAVA / (name + ".java")).read_text())

    def test_foreground_restore_routes_propagate_cancellation(self):
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        for route in ("KnowledgePortableRestoreResume", "KnowledgePortableRestorePreview"):
            self.assertIn(route + ".inspect(this, stage, destination, rootKey, expectedEpoch,\n                                () -> ownerCurrent(request, expectedEpoch))", ui)
        self.assertIn("KnowledgePortableRestoreResume.inspect(this, stage, destination, preview.rootKey, epoch, access)", ui)
        for name in ("KnowledgePortableRestorePrepare", "KnowledgePortableRestoreResume",
                     "KnowledgePortableSettingsPlan", "KnowledgePortableDatabaseOffline", "KnowledgePortableWalRecovery"):
            code = (JAVA / (name + ".java")).read_text()
            self.assertIn("preview.recheck(context, verified, destination, access)", code)
        finish = (JAVA / "KnowledgePortableRestoreFinish.java").read_text()
        self.assertIn("preview.recheck(context, verified, destination, live)", finish)
        preview = (JAVA / "KnowledgePortableRestorePreview.java").read_text()
        for mode in ("true", "false"):
            self.assertIn("inspectLocked(context, verified, destination, confirmedRootKey, expectedEpoch, " + mode + ", access)", preview)
        resume = (JAVA / "KnowledgePortableRestoreResume.java").read_text()
        self.assertIn("preview.rootKey, preview.selectionEpoch, access)", resume)
        for name in ("KnowledgePortableRestorePrepare", "KnowledgePortableRestoreResume"):
            self.assertIn("KnowledgePortableJournalText.read(verified, preview.journalSha256, access)",
                          (JAVA / (name + ".java")).read_text())
        settings = (JAVA / "KnowledgePortableSettingsPlan.java").read_text()
        self.assertIn("read(verified, password, access)", settings)
        self.assertIn("finally { Arrays.fill(clear, (byte) 0); }", settings)
        self.assertIn("finally { Arrays.fill(envelope, (byte) 0); }", settings)
