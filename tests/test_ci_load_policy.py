"""Keep PR checks current without duplicating expensive Android/ONNX jobs."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1] / ".github/workflows"


class CiLoadPolicyTests(unittest.TestCase):
    def test_python_matrix_does_not_duplicate_push_and_pr_checks(self):
        workflow = (ROOT / "ci.yml").read_text(encoding="utf-8")
        self.assertIn("      - main", workflow)
        self.assertIn("  pull_request:", workflow)
        self.assertIn("  workflow_dispatch:", workflow)
        self.assertIn('fromJSON(github.event_name == \'pull_request\' && \'["3.11"]\'', workflow)
        self.assertIn('"3.11","3.12","3.13"', workflow)
        self.assertIn("cancel-in-progress: ${{ github.event_name == 'pull_request' }}", workflow)
        self.assertIn("actions/checkout@v7", workflow)
        self.assertIn("actions/setup-python@v7", workflow)

    def test_android_build_only_runs_for_relevant_pr_paths(self):
        workflow = (ROOT / "android-knowledge-ci.yml").read_text(encoding="utf-8")
        for expected in ("'third_party/markor/**'", "'ksys/**'", "'schemas/**'",
                         "'scripts/ci_verify_apk_privacy.py'", "'.github/workflows/android-knowledge-ci.yml'",
                         "actions/checkout@v7", "actions/setup-java@v6",
                         "actions/setup-python@v7", "actions/upload-artifact@v7",
                         "problem-matcher: true", "cancel-in-progress:"):
            self.assertIn(expected, workflow)
        self.assertNotIn("  python-core:", workflow)
        self.assertIn("Reject user data, secret keys", workflow)

    def test_android_gradle_dependency_cache_keeps_verification_and_bounded_retry(self):
        workflow = (ROOT / "android-knowledge-ci.yml").read_text(encoding="utf-8")
        java_setup = workflow.split("uses: actions/setup-java@v6", 1)[1].split(
            "uses: actions/setup-python@v7", 1)[0]
        for expected in ("cache: gradle", "cache-dependency-path:",
                         "third_party/markor/**/*.gradle",
                         "third_party/markor/**/*.gradle.kts",
                         "third_party/markor/**/gradle.properties",
                         "third_party/markor/gradle/wrapper/gradle-wrapper.properties",
                         "third_party/markor/**/libs.versions.toml",
                         "third_party/markor/**/gradle.lockfile"):
            self.assertIn(expected, java_setup)
        for expected in (":app:testFlavorDefaultDebugUnitTest",
                         ":app:testFlavorAtestDebugUnitTest",
                         ":app:assembleFlavorDefaultDebug",
                         ":app:assembleFlavorAtestDebug",
                         "Received status code 429 from server", "sleep 30", "exit 1",
                         "Confirm exact source commit", "Reject user data, secret keys",
                         "Verify compressed APK size", "Verify embedded Python runtime"):
            self.assertIn(expected, workflow)
        self.assertNotIn("continue-on-error:", workflow)

    def test_onnx_matrix_is_manual_exact_ref_gate_without_pr_queue(self):
        workflow = (ROOT / "android-onnx-isolated-emulator.yml").read_text(encoding="utf-8")
        for expected in ("api: 35", "api: 28", "api: 27", "max-parallel: 1",
                         "workflow_dispatch:", "cancel-in-progress: true", "problem-matcher: true",
                         "actions/checkout@v7", "actions/setup-python@v7"):
            self.assertIn(expected, workflow)
        self.assertNotIn("  pull_request:", workflow)
        self.assertNotIn("  push:", workflow)
        self.assertIn("github.ref", workflow)
        self.assertIn("bash scripts/ci-onnx-emulator-gradle.sh", workflow)


if __name__ == "__main__":
    unittest.main()
