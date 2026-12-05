"""Static boundary checks for local daily backup integration."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class DailyBackupScheduleTests(unittest.TestCase):
    def test_scoped_consent_and_revocation(self):
        schedule = (JAVA / "KnowledgeDailyBackup.java").read_text()
        worker = (JAVA / "KnowledgeDailyBackupWorker.java").read_text()
        key = (JAVA / "KnowledgeDailyBackupKey.java").read_text()
        files = (JAVA / "KnowledgeDailyBackupFiles.java").read_text()
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        self.assertIn("KnowledgeBackupScope.confirm(", schedule)
        self.assertIn("!AppLockManager.isEnabled(context)", schedule)
        self.assertIn("putString(GRANT, grant).putString(SECRET, sealed).commit()", schedule)
        self.assertIn("24, TimeUnit.HOURS", schedule)
        self.assertIn("setRequiresCharging(periodic)", schedule)
        stop = schedule.split("static void stop(", 1)[1].split("static void now(", 1)[0]
        self.assertLess(stop.index("clear().commit()"), stop.index("cancelUniqueWork("))
        self.assertNotIn("KnowledgeWorkspaceOperations.LOCK", stop)
        self.assertEqual(2, key.count("cipher.updateAAD(grant.getBytes("))
        self.assertIn("scope.require(", worker)
        self.assertIn("KnowledgeScopedBackupSnapshot.prepare(", worker)
        self.assertIn("KnowledgeDailyBackupFiles.copyVerified(", worker)
        self.assertLess(worker.index("KnowledgeDailyBackup.publish("), worker.index("KnowledgeDailyBackupFiles.retain("))
        self.assertIn("Os.link(", files)
        self.assertIn("MessageDigest.isEqual(expected.digest(), actual.digest())", files)
        self.assertIn("promptDailyBackupPassword()", hub)
        self.assertIn("knowledge_daily_backup_consent", hub)
        self.assertIn("activeDailyBackupDialog.dismiss()", hub)

    def test_device_local_state_excluded_from_transfer(self):
        prefs = (JAVA / "KnowledgeMigrationPreferences.java").read_text()
        inventory = (JAVA / "KnowledgeMigrationInventory.java").read_text()
        guard = (JAVA / "KnowledgeWorkspaceMigrationGuard.java").read_text()
        self.assertIn("if (!KnowledgeDailyBackup.PREF.equals(base)) names.add(base);", prefs)
        self.assertIn("KnowledgeDailyBackup.PREF", prefs)
        self.assertIn("derived.add(KnowledgeDailyBackupFiles.DIRECTORY)", inventory)
        self.assertIn("inTree(relative, KnowledgeDailyBackupFiles.DIRECTORY)", guard)
        rules = ET.parse(ROOT / "res/xml/full_backup_rules.xml").getroot()
        self.assertTrue(any(x.get("domain") == "sharedpref" and
                            x.get("path") == "dpks_scoped_daily_backup_v1.xml" for x in rules.findall("exclude")))
        for locale in ("values", "values-ru"):
            names = {x.get("name") for x in ET.parse(ROOT / "res" / locale / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_daily_backup_title", "knowledge_daily_backup_consent",
                             "knowledge_daily_backup_state_other", "knowledge_daily_backup_lock"} <= names)
