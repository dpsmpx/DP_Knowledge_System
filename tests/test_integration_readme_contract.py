"""Public integration status must not imply a completed device release."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class IntegrationReadmeContract(unittest.TestCase):
    def test_status_identifies_current_candidate_and_device_gate(self):
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("Draft PR #299", readme)
        self.assertIn("integration/stack-candidate-20261129", readme)
        self.assertIn("не означает завершение проверки на физическом Android-устройстве", readme)
        self.assertNotIn("Состояние разработки и дальнейшие планы (18.11.2026)", readme)

    def test_upstream_attribution_and_independent_package_identity(self):
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        build = (ROOT / "third_party/markor/app/build.gradle").read_text(encoding="utf-8")
        prerelease = (ROOT / ".github/workflows/knowledge-signed-prerelease.yml").read_text(encoding="utf-8")
        self.assertTrue((ROOT / "LICENSE").is_file())
        self.assertTrue((ROOT / "third_party/markor/LICENSE.txt").is_file())
        self.assertTrue((ROOT / "third_party/markor/CONTRIBUTORS.md").is_file())
        self.assertIn("Gregor Santner", readme)
        self.assertIn("Apache License, Version 2.0", readme)
        self.assertIn('applicationId "com.dpsmpx.dpks"', build)
        self.assertIn("Verified signed Android preview", prerelease)
        self.assertIn("signed_package", prerelease)


if __name__ == "__main__":
    unittest.main()
