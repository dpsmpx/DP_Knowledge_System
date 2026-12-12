"""Static guardrails for the signed-apk-on-emulator release gate."""
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/knowledge-signed-prerelease.yml"
SCRIPT = ROOT / "scripts/ci-android-signed-smoke.sh"


class SignedApkSmokePolicyTests(unittest.TestCase):
    def test_same_signed_artifact_installed_before_publish(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        sign = workflow.index("- name: Align, sign and independently verify preview APK")
        privacy = workflow.index("- name: Reject private data, keys and downloaded models in signed APK")
        packaging = workflow.index("- name: Verify compressed signed APK size and every supported native ABI")
        smoke = workflow.index("- name: Verify AVD home, install and cold-launch the exact signed APK")
        publish = workflow.index("- name: Publish signed DP Knowledge APK")
        self.assertLess(sign, privacy)
        self.assertLess(privacy, packaging)
        self.assertLess(packaging, smoke)
        self.assertLess(sign, smoke)
        self.assertLess(smoke, publish)
        self.assertIn('bash scripts/ci-android-signed-smoke.sh "$APK_PATH"', workflow)
        self.assertIn('python3.11 scripts/ci_verify_apk_privacy.py "$APK_PATH"', workflow)
        self.assertIn('python3.11 scripts/ci_verify_apk_packaging.py "$APK_PATH"', workflow)
        self.assertIn('printf \'APK_PATH=%s\\n\' "$apk" >> "$GITHUB_ENV"', workflow)

    def test_signed_build_matches_exact_ref_sha(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("- name: Confirm exact source commit for signed QA candidate", workflow)
        self.assertIn("DPKS_SOURCE_SHA: ${{ github.sha }}", workflow)
        self.assertIn('test "$(git rev-parse HEAD)" = "$DPKS_SOURCE_SHA"', workflow)
        self.assertLess(workflow.index("Confirm exact source commit for signed QA candidate"),
                        workflow.index("Build and test isolated Android preview package"))

    def test_integration_preview_requires_exact_branch_and_is_not_stable(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("- integration/stack-candidate-20261129", workflow)
        self.assertIn("github.ref == 'refs/heads/integration/stack-candidate-20261129'", workflow)
        self.assertIn("tag=\"knowledge-integration-${GITHUB_RUN_NUMBER}-${short_sha}\"", workflow)
        self.assertIn("--target \"$GITHUB_SHA\"", workflow)
        self.assertIn("--prerelease", workflow)
        self.assertIn("docs/INTEGRATION_PRERELEASE_QA.md", workflow)
        self.assertNotIn("refs/heads/main' ||", workflow)

    def test_emulator_smoke_is_fail_closed_and_does_not_use_debug_apk(self):
        script = SCRIPT.read_text(encoding="utf-8")
        for required in ("set -euo pipefail", "adb install -r \"$apk_path\"",
                         "sys.boot_completed", "adb shell pidof", "package:$package_name",
                         "::error::", "trap cleanup EXIT", "tail -n 60 \"$emulator_log\"",
                         "kill -0 \"$emulator_pid\"", "adb devices",
                         "export ANDROID_AVD_HOME=", "-list-avds",
                         "Created AVD is not visible to the emulator"):
            self.assertIn(required, script)
        self.assertNotIn("assembleDebug", script)
        syntax = subprocess.run(["bash", "-n", str(SCRIPT)], capture_output=True)
        self.assertEqual(0, syntax.returncode, syntax.stderr.decode())
        with tempfile.TemporaryDirectory() as tmp:
            missing = subprocess.run(["bash", str(SCRIPT), str(Path(tmp) / "missing.apk")],
                                     capture_output=True, text=True)
            self.assertNotEqual(0, missing.returncode)
            self.assertIn("Signed APK missing or empty", missing.stdout)

    def test_completed_signed_smoke_cleanup_cannot_wait_forever_on_qemu(self):
        script = SCRIPT.read_text(encoding="utf-8")
        cleanup = script.split("cleanup() {", 1)[1].split("\ntrap cleanup EXIT", 1)[0]
        self.assertIn("timeout --kill-after=2s 5s adb emu kill", cleanup)
        self.assertIn('kill -KILL "$emulator_pid"', cleanup)
        self.assertNotIn('wait "$emulator_pid"', cleanup)

        # Simulate a QEMU process that ignores SIGTERM, as seen after the
        # signed #36 install/cold-start PASS. Cleanup must finish promptly.
        harness = """set -euo pipefail
timeout() { return 0; }
cleanup() {""" + cleanup + """
smoke_passed=true
emulator_log=/dev/null
bash -c 'trap "" TERM; while :; do sleep 1; done' &
emulator_pid=$!
sleep 0.15
cleanup
echo CLEANUP_DONE
"""
        try:
            run = subprocess.run(["bash", "-c", harness], capture_output=True,
                                 text=True, timeout=5)
        except subprocess.TimeoutExpired as stuck:
            self.fail(f"Signed emulator cleanup blocked past its budget: {stuck}")
        self.assertEqual(0, run.returncode, run.stderr)
        self.assertIn("CLEANUP_DONE", run.stdout)


if __name__ == "__main__":
    unittest.main()
