"""Fail closed if core Android integration dependencies drift without review."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class IntegrationThirdPartyAudit(unittest.TestCase):
    def test_pinned_integration_components_have_attribution(self):
        gradle = (ROOT / "third_party/markor/app/build.gradle").read_text(encoding="utf-8")
        root_gradle = (ROOT / "third_party/markor/build.gradle").read_text(encoding="utf-8")
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        notice = (ROOT / "third_party/markor/app/thirdparty/LICENSE.onnxruntime.txt").read_text(encoding="utf-8")
        self.assertIn("com.chaquo.python:gradle:17.2.0", root_gradle)
        self.assertIn("com.microsoft.onnxruntime:onnxruntime-android:1.31.1", gradle)
        self.assertIn("com.tom-roush:pdfbox-android:2.0.27.0", gradle)
        self.assertIn("onnxruntime-android:1.31.1", notice)
        self.assertIn("MIT License", notice)
        self.assertIn("Chaquopy", readme)
        self.assertIn("Apache License, Version 2.0", readme)
        self.assertTrue((ROOT / "third_party/markor/LICENSE.txt").is_file())
        self.assertTrue((ROOT / "third_party/markor/CONTRIBUTORS.md").is_file())

    def test_audit_explicitly_does_not_claim_complete_license_coverage(self):
        audit = (ROOT / "docs/THIRD_PARTY_INTEGRATION_AUDIT.md").read_text(encoding="utf-8")
        for item in ("Markor", "Chaquopy 17.2.0", "ONNX Runtime Android 1.31.1", "PDFBox Android 2.0.27.0", "транзитивные зависимости"):
            self.assertIn(item, audit)
        self.assertIn("не заключение о соблюдении всех лицензий", audit)


if __name__ == "__main__":
    unittest.main()
