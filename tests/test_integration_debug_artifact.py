"""The unpromoted debug candidate is only exported after safety gates."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class IntegrationDebugArtifactContract(unittest.TestCase):
    def test_artifact_is_after_package_privacy_and_runtime_gates(self):
        workflow = (ROOT / ".github/workflows/android-knowledge-ci.yml").read_text(encoding="utf-8")
        names = (
            "Confirm standalone DP Knowledge package ID",
            "Reject user data, secret keys and downloaded models in debug APK",
            "Verify embedded Python runtime payload",
            "Package verified integration debug APK for device QA",
            "Upload verified debug QA candidate (not a release)",
        )
        positions = [workflow.index(item) for item in names]
        self.assertEqual(positions, sorted(positions))
        self.assertIn('test "${#apks[@]}" -eq 1', workflow)
        self.assertIn("sha256sum dpks-integration-debug.apk > SHA256SUMS", workflow)
        self.assertIn('"$(git rev-parse HEAD)" > "$output/SOURCE_COMMIT"', workflow)
        self.assertIn("if-no-files-found: error", workflow)
        self.assertIn("retention-days: 7", workflow)


if __name__ == "__main__":
    unittest.main()
