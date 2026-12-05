"""Daily archives reuse existing scoped restore and readback gates."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class DailyBackupTransferTests(unittest.TestCase):
    def test_scoped_export_and_authenticated_restore(self):
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        export = (JAVA / "KnowledgeDailyBackupExport.java").read_text()
        restore = (JAVA / "KnowledgeDailyBackupRestore.java").read_text()
        archive = (JAVA / "KnowledgePortableArchive.java").read_text()
        migration = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        binding = (JAVA / "KnowledgePortablePackageBinding.java").read_text()
        private_plan = (JAVA / "KnowledgePortablePrivatePlan.java").read_text()
        self.assertIn("KnowledgeDailyBackupExport.list(getNoBackupFilesDir(), root", hub)
        self.assertIn("KnowledgeDailyBackupExport.seal(", hub)
        self.assertIn("startDailyExportIfReady()", hub)
        self.assertIn("dailyExportEpoch.incrementAndGet()", hub)
        self.assertIn("item.rootKey.equals(KnowledgeWorkspaceRoute.rootKey(root))", export)
        self.assertIn("KnowledgePortableExportDestination.writeAndVerify(", export)
        self.assertIn("MessageDigest.isEqual(seal.sha", export)
        self.assertNotIn("decryptToVerifiedStaging", export)
        self.assertIn("KnowledgePortableCipher.decryptToVerifiedStaging(", restore)
        self.assertIn("KnowledgePortableArchive.stageDailyRestore(", restore)
        self.assertIn("matchesMinimalSettings(", archive)
        self.assertIn("KnowledgeMigrationPackage.Verified.dailyBackup(", archive)
        self.assertIn("dpks-daily-backup-restore-v1", binding)
        self.assertIn("daily-backup-no-settings", private_plan)
        self.assertIn("KnowledgeDailyBackupRestore.isEncrypted(input)", migration)
        self.assertIn("KnowledgeDailyBackupRestore.stage(input, target, key,", migration)
        self.assertIn("preparePortablePreview(result)", migration)
        self.assertIn("stage.dailyBackup || !portableCurrent(", migration)
        self.assertIn("KnowledgePortableRestoreFinish.requireComplete(", migration)
