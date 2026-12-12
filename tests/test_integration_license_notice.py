"""Static inventory gate for explicitly added Android dependencies.

This checks declared metadata only; it is not legal advice or a transitive SBOM.
"""

from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "third_party/markor/app"


class IntegrationLicenseNoticeTests(unittest.TestCase):
    def test_explicit_runtime_dependencies_have_user_visible_attribution(self):
        gradle = (APP / "build.gradle").read_text(encoding="utf-8")
        notices = (APP / "src/main/res/raw/licenses_3rd_party.md").read_text(encoding="utf-8")
        requirements = (
            ("com.microsoft.onnxruntime:onnxruntime-android:1.31.1", "MIT", "Microsoft"),
            ("com.tom-roush:pdfbox-android:2.0.27.0", "Apache-2.0", "PdfBox-Android"),
            ("com.github.mertakdut:EpubParser:1.0.95", "Apache-2.0", "EpubParser"),
        )
        for coordinate, license_name, attribution in requirements:
            self.assertIn(coordinate, gradle)
            self.assertIn(coordinate, notices)
            self.assertIn(attribution, notices)
            self.assertIn(license_name, notices)
        self.assertIn("Chaquopy Python SDK", notices)
        self.assertIn("Chaquo Ltd", notices)
        self.assertIn("https://github.com/microsoft/onnxruntime/blob/main/LICENSE", notices)
        self.assertIn("https://github.com/TomRoush/PdfBox-Android/blob/master/LICENSE.txt", notices)
        self.assertIn("https://github.com/mertakdut/EpubParser/blob/master/LICENSE.txt", notices)
        self.assertIn("https://github.com/chaquo/chaquopy/blob/master/LICENSE.txt", notices)

    def test_notices_are_reachable_in_app_and_original_licenses_retained(self):
        more_info = (APP / "src/main/java/net/gsantner/markor/activity/MoreInfoFragment.java").read_text()
        self.assertIn("R.raw.licenses_3rd_party", more_info)
        self.assertTrue((ROOT / "LICENSE").is_file())
        self.assertTrue((ROOT / "third_party/markor/LICENSE.txt").is_file())
        self.assertTrue((ROOT / "third_party/markor/CONTRIBUTORS.md").is_file())
        self.assertTrue((APP / "thirdparty/LICENSE.onnxruntime.txt").is_file())
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        for marker in ("Gregor Santner", "Apache License", "Chaquopy", "PdfBox-Android",
                       "ONNX Runtime", "INTEGRATION_LICENSE_AUDIT.md"):
            self.assertIn(marker, readme)

    def test_dpks_package_id_and_release_signing_gate_are_explicit(self):
        gradle = (APP / "build.gradle").read_text(encoding="utf-8")
        signed = (ROOT / ".github/workflows/knowledge-signed-prerelease.yml").read_text()
        debug = (ROOT / ".github/workflows/android-knowledge-ci.yml").read_text()
        self.assertIn('applicationId "com.dpsmpx.dpks"', gradle)
        self.assertIn("namespace 'net.gsantner.markor'", gradle)
        for marker in ("com.dpsmpx.dpks", "aapt", "apksigner", "sha256sum -c",
                       "ci-android-signed-smoke.sh"):
            self.assertIn(marker, signed)
        self.assertIn("test \"$package_name\" = 'com.dpsmpx.dpks'", debug)
        audit = (ROOT / "docs/INTEGRATION_LICENSE_AUDIT.md").read_text(encoding="utf-8")
        self.assertIn("не release sign-off", audit)
        self.assertIn("транзитивные", audit)
        self.assertIn("стоп до выпуска", audit)


if __name__ == "__main__":
    unittest.main()
