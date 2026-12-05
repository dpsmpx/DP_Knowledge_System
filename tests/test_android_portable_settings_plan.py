"""Portable settings preview does not apply preferences or activate journals."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableSettingsPlanTests(unittest.TestCase):
    def test_authenticated_read_only_plan(self):
        code = (JAVA / "KnowledgePortableSettingsPlan.java").read_text()
        for required in ("KnowledgePortableRestoreFinish.requireComplete(",
                         "preview.recheck(context, verified, destination, access)",
                         "KnowledgePortableRestoreFiles.requireMarker(",
                         "KnowledgeNotesCrypto.decrypt(envelope, password)",
                         "KnowledgeMigrationPreferences.validatePortable(clear)",
                         "KnowledgeMigrationPreferences.portableValues(settings)",
                         "KnowledgePortablePackageBinding.digest(verified, access)",
                         "Arrays.fill(clear, (byte) 0)",
                         "requireUnchanged("):
            self.assertIn(required, code)
        for forbidden in (".edit()", ".commit()", ".apply()", "portableRestoreCoordinatedFinish("):
            self.assertNotIn(forbidden, code)
        self.assertIn("KnowledgePortableSettingsPlan.inspect(",
                      (JAVA / "KnowledgeMigrationActivity.java").read_text())

    def test_ui_password_lifecycle_and_separate_activation(self):
        code = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        preview = code.split("private void requestPortableSettingsPreview(", 1)[1].split("private void finishPortable(", 1)[0]
        self.assertIn("ownerDialog = requestPassword(false", preview)
        self.assertIn("portableSettingsKey.getAndSet(null)", preview)
        self.assertIn("Arrays.fill(workerKey,", preview)
        self.assertIn("() -> ownerCurrent(request, epoch)", preview)
        self.assertIn("showPortableFinish(stage, destination, completed, request)", preview)
        self.assertIn("KnowledgePortableSettingsApply.apply(", code)
        self.assertNotIn("KnowledgePortableRestoreFinish.finish(", preview)
        for start, end in (("protected void onPause()", "private boolean ownerCurrent"),
                           ("private void releaseStage()", "private void clearExportKey()"),
                           ("protected void onDestroy()", None)):
            section = code.split(start, 1)[1]
            if end:
                section = section.split(end, 1)[0]
            self.assertIn("clearPortableSettingsKey();", section)

    def test_password_cancel_and_back_have_same_navigation(self):
        code = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        password = code.split("final Runnable cancelled)", 1)[1].split("private void export(", 1)[0]
        self.assertIn("setNegativeButton(android.R.string.cancel, (d, w) ->", password)
        self.assertIn("dialog.setOnCancelListener", password)
        self.assertEqual(2, password.count("if (cancelled != null) cancelled.run();"))
        preview = code.split("private void requestPortableSettingsPreview(", 1)[1].split("private void clearPortableSettingsKey()", 1)[0]
        self.assertIn("KnowledgePortableSettingsLabels.label(this, e.getKey())", preview)
        self.assertIn("KnowledgePortableSettingsLabels.value(this, e.getKey(), item.incoming)", preview)
        self.assertNotIn(".append(e.getKey())", preview)

    def test_all_allowlisted_settings_have_localized_labels(self):
        import re
        import xml.etree.ElementTree as ET
        policy = (JAVA / "KnowledgePortableRestorePolicy.java").read_text()
        labels = (JAVA / "KnowledgePortableSettingsLabels.java").read_text()
        keys = set(re.findall(r'case "(pref_key__[^"]+)":', policy))
        pairs = dict(re.findall(r'case "(pref_key__[^"]+)": id = R.string.(knowledge_restore_label_\w+);', labels))
        self.assertEqual(keys, set(pairs))
        resources = JAVA.parents[4] / "res"
        for folder in ("values", "values-ru"):
            root = ET.parse(resources / folder / "knowledge_strings.xml").getroot()
            names = {node.attrib.get("name") for node in root}
            self.assertTrue(set(pairs.values()).issubset(names))
            self.assertTrue({"knowledge_restore_value_on", "knowledge_restore_value_off",
                             "knowledge_restore_value_same_editor", "knowledge_restore_value_percent"}.issubset(names))

    def test_selection_is_opt_in_and_apply_is_separately_confirmed(self):
        code = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        selection = code.split("private void showPortableSettingsPreview(", 1)[1].split("private void confirmPortableSettings(", 1)[0]
        self.assertIn("choice.setChecked(false)", selection)
        self.assertIn("next.setEnabled(false)", selection)
        self.assertIn("next.setEnabled(!selected.isEmpty())", selection)
        self.assertIn("Status.IDENTICAL) continue", selection)
        self.assertIn("new java.util.HashSet<>(selected)", selection)
        self.assertNotIn("KnowledgePortableSettingsApply.apply(", selection)
        confirm = code.split("private void confirmPortableSettings(", 1)[1].split("private void applyPortableSettings(", 1)[0]
        self.assertIn("KnowledgePortableSettingsApply.selectedValues(plan, approved)", confirm)
        self.assertIn("knowledge_portable_settings_apply_confirm", confirm)
        self.assertIn("ownerDialog = requestPassword(false", confirm)
        apply = code.split("private void applyPortableSettings(", 1)[1].split("private void clearPortableSettingsKey()", 1)[0]
        self.assertIn("plan, approved, true, workerKey, () -> ownerCurrent(request, epoch)", apply)
        self.assertIn("Arrays.fill(workerKey,", apply)
        self.assertIn("knowledge_portable_settings_apply_failed", apply)
        self.assertNotIn("KnowledgePortableRestoreFinish.finish(", apply)
