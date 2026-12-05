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

    def test_manual_archive_delete_is_single_scoped_explicit_action(self):
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        export = (JAVA / "KnowledgeDailyBackupExport.java").read_text()
        dialog = hub.split("private void prepareDailyArchiveDeletion(", 1)[1].split("private void clearDailyArchive()", 1)[0]
        self.assertLess(dialog.index("KnowledgeDailyBackupExport.seal("), dialog.index(".setPositiveButton("))
        self.assertLess(dialog.index(".setPositiveButton("), dialog.index("KnowledgeDailyBackupExport.delete("))
        self.assertIn("KnowledgeWorkspaceOperations.LOCK", dialog)
        self.assertIn("dailyExportCurrent(scan, epoch)", dialog)
        self.assertIn("showDailyArchives()", dialog)
        delete = export.split("static void delete(", 1)[1].split("private static byte[] stream(", 1)[0]
        self.assertLess(delete.index("MessageDigest.isEqual(seal.sha"), delete.index("file.delete()"))
        self.assertLess(delete.rindex("check(access)"), delete.index("file.delete()"))
        self.assertEqual(1, delete.count("file.delete()"))
        for lang in ("values", "values-ru"):
            strings = (ROOT / "res" / lang / "knowledge_daily_restore_strings.xml").read_text()
            for name in ("knowledge_daily_archive_delete", "knowledge_daily_archive_delete_confirm", "knowledge_daily_archive_deleted"):
                self.assertIn('name="' + name + '"', strings)

    def test_notes_only_restore_has_separate_confirmation_and_no_journal_writes(self):
        migration = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        notes = (JAVA / "KnowledgeDailyNotesRestore.java").read_text()
        package = (JAVA / "KnowledgeMigrationPackage.java").read_text()
        self.assertIn("if (stage.dailyNotesOnly)", migration)
        self.assertIn("previewDailyNotes(stage, destination, rootKey, expectedEpoch, request)", migration)
        self.assertIn("KnowledgePortableSafRoot.requireSelectedRoot(", migration)
        self.assertIn("if (preview.notes.conflicts == 0)", migration)
        self.assertIn("KnowledgeDailyNotesRestore.install(", migration)
        self.assertIn("dailyNotesOnly = dailyBackup", package)
        self.assertIn("KnowledgePortableFileInstall.install(", notes)
        self.assertIn("preview.notes.requireUnchanged(current.notes)", notes)
        self.assertIn("KnowledgeWorkspaceRoute.Status.SCOPED", notes)
        self.assertNotIn("KnowledgePortableRestorePrepare.prepare", notes)
        self.assertNotIn("KnowledgePortableRestoreFinish", notes)
