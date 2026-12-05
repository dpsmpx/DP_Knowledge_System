"""Portable migration UI must keep approval and SAF lifecycle explicit."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class PortableExportWiringTests(unittest.TestCase):
    def test_preview_precedes_saf_and_writer(self):
        ui = (JAVA / "KnowledgeMigrationActivity.java").read_text(encoding="utf-8")
        self.assertIn("KnowledgePortableMigrationExport.preview(this, root, epoch,", ui)
        self.assertIn("preview.root.getAbsolutePath(), preview.count, preview.fileCount", ui)
        self.assertIn("launchPortableExport(preview, key)", ui)
        self.assertIn("if (!ownerForeground || pendingPortableExportUri == null) return;", ui)
        self.assertIn("KnowledgePortableMigrationExport.write(this, preview,", ui)
        self.assertIn("portableExportActive = false;", ui)
        export = (JAVA / "KnowledgePortableMigrationExport.java").read_text(encoding="utf-8")
        self.assertIn("new ArrayList<>(preview.inventory)", export)
        self.assertIn("source, source.length(), preview.sha", export)
        self.assertIn("KnowledgePortableExportDestination.writeAndVerify", export)
        self.assertLess(export.index("requireAccess(context, preview.root"), export.index("KnowledgePortableExportDestination.writeAndVerify"))

    def test_export_warning_both_languages(self):
        for folder in ("values", "values-ru"):
            xml = (ROOT / "third_party/markor/app/src/main/res" / folder / "knowledge_strings.xml").read_text(encoding="utf-8")
            self.assertIn('name="knowledge_portable_export_confirm"', xml)
            self.assertIn('name="knowledge_portable_export_done"', xml)
