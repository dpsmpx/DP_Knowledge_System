"""V2 policy classifies candidates without applying any preferences or databases."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class PortableRestorePolicyTests(unittest.TestCase):
    def test_explicit_allowlist_and_database_deferral(self):
        policy = (JAVA / "KnowledgePortableRestorePolicy.java").read_text()
        self.assertIn('!"app".equals(group)', policy)
        self.assertIn('case "pref_key__editor_font_size":', policy)
        self.assertNotIn('case "pref_key__notebook_directory":', policy)
        self.assertNotIn('case "pref_key__is_disallow_screenshots":', policy)
        self.assertIn('lower.startsWith("databases/")', policy)
        self.assertIn('name.endsWith("-wal")', policy)
        self.assertNotIn("SharedPreferences", policy)
        self.assertNotIn("SQLiteDatabase", policy)
        plan = (JAVA / "KnowledgePortablePrivatePlan.java").read_text()
        self.assertIn("KnowledgePortableRestorePolicy.deferredDatabase(entry.path)", plan)
        self.assertIn("portableSettingsEntries != current.portableSettingsEntries", plan)
        self.assertIn("item.databaseDeferred", plan)
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("result.privateData.deferredSettingsEntries", ui)
        self.assertNotIn("portableJournalInstall(", ui)

    def test_numeric_restore_limits_match_androidx_sliders(self):
        import re
        import xml.etree.ElementTree as ET

        android = "{http://schemas.android.com/apk/res/android}"
        app = "{http://schemas.android.com/apk/res-auto}"
        master = ET.parse(JAVA.parents[4] / "res/xml/preferences_master.xml")
        sliders = {e.attrib[android + "key"]: e for e in master.iter("androidx.preference.SeekBarPreference")}
        policy = (JAVA / "KnowledgePortableRestorePolicy.java").read_text()
        limits = re.findall(r'case "(pref_key__\w+)":\s+return boundedInt\(type, value, (-?\d+), (\d+)\);', policy)
        self.assertEqual(4, len(limits))
        for key, low, high in limits:
            with self.subTest(key=key):
                slider = sliders["@string/" + key]
                self.assertEqual(low, slider.attrib[app + "min"])
                self.assertEqual(high, slider.attrib[android + "max"])
                self.assertLessEqual(int(low), int(slider.attrib[android + "defaultValue"]))
                self.assertLessEqual(int(slider.attrib[android + "defaultValue"]), int(high))

    def test_selected_colors_survive_missing_siblings_and_preview_uses_view_fallback(self):
        import re

        settings = (JAVA.parent / "model/AppSettings.java").read_text()
        colors = set(re.findall(r'ensureEditorColor\(R.string.pref_key__basic_color_scheme__(\w+),', settings))
        self.assertEqual({"fg_dark", "bg_dark", "fg_light", "bg_light"}, colors)
        self.assertIn("if (!isPrefSet(key)) setInt(key, rcolor(color));", settings)
        self.assertNotIn("pref_key__basic_color_scheme__bg_light, -999", settings)
        labels = (JAVA / "KnowledgePortableSettingsLabels.java").read_text()
        self.assertIn("size < 2 ? getFontSize() : size", settings)
        self.assertIn('"pref_key__view_font_size".equals(key) && number < 2', labels)
