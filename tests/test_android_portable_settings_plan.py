"""Portable settings preview does not apply preferences or activate journals."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableSettingsPlanTests(unittest.TestCase):
    def test_authenticated_read_only_plan(self):
        code = (JAVA / "KnowledgePortableSettingsPlan.java").read_text()
        for required in ("KnowledgePortableRestoreFinish.requireComplete(",
                         "preview.recheck(context, verified, destination)",
                         "KnowledgePortableRestoreFiles.requireMarker(",
                         "KnowledgeNotesCrypto.decrypt(envelope, password)",
                         "KnowledgeMigrationPreferences.validatePortable(clear)",
                         "KnowledgeMigrationPreferences.portableValues(settings)",
                         "KnowledgePortablePackageBinding.digest(verified)",
                         "Arrays.fill(clear, (byte) 0)",
                         "requireUnchanged("):
            self.assertIn(required, code)
        for forbidden in (".edit()", ".commit()", ".apply()", "portableRestoreCoordinatedFinish("):
            self.assertNotIn(forbidden, code)
        self.assertIn("KnowledgePortableSettingsPlan.inspect(",
                      (JAVA / "KnowledgeMigrationActivity.java").read_text())

    def test_ui_read_only_password_lifecycle_and_separate_activation(self):
        code = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        preview = code.split("private void requestPortableSettingsPreview(", 1)[1].split("private void finishPortable(", 1)[0]
        self.assertIn("ownerDialog = requestPassword(false", preview)
        self.assertIn("portableSettingsKey.getAndSet(null)", preview)
        self.assertIn("Arrays.fill(workerKey,", preview)
        self.assertIn("() -> ownerCurrent(request, epoch)", preview)
        self.assertIn("showPortableFinish(stage, destination, completed, request)", preview)
        self.assertNotIn("KnowledgePortableSettingsApply.apply(", code)
        self.assertNotIn("KnowledgePortableRestoreFinish.finish(", preview)
        for start, end in (("protected void onPause()", "private boolean ownerCurrent"),
                           ("private void releaseStage()", "private void clearExportKey()"),
                           ("protected void onDestroy()", None)):
            section = code.split(start, 1)[1]
            if end:
                section = section.split(end, 1)[0]
            self.assertIn("clearPortableSettingsKey();", section)
