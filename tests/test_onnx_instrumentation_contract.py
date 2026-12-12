"""Synthetic Android emulator QA wiring; not a replacement for running the emulator."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "third_party/markor/app"


class IsolatedOnnxInstrumentationContract(unittest.TestCase):
    def test_ci_runs_only_dpks_synthetic_android_instrumentation(self):
        action = (ROOT / ".github/workflows/android-onnx-isolated-emulator.yml").read_text()
        self.assertIn("workflow_dispatch:", action)
        self.assertNotIn("  pull_request:", action)
        self.assertIn("cancel-in-progress: true", action)
        self.assertIn("reactivecircus/android-emulator-runner@v2", action)
        self.assertIn("api: 35", action)
        self.assertIn("cache: gradle", action)
        self.assertIn('sdkmanager "platforms;android-35" "build-tools;35.0.0"', action)
        self.assertIn("api: 28", action)
        self.assertIn("api: 27", action)
        self.assertNotIn("api: 24", action)
        self.assertIn("runner: ubuntu-latest", action)
        self.assertIn("runner: ubuntu-22.04", action)
        self.assertIn("runs-on: ${{ matrix.runner }}", action)
        self.assertIn("timeout-minutes: 23", action)
        self.assertIn("max-parallel: 1", action)
        self.assertIn("api-level: ${{ matrix.api }}", action)
        self.assertIn("target: ${{ matrix.target }}", action)
        self.assertIn("target: google_apis", action)
        self.assertIn("target: default", action)
        self.assertIn("name: onnx-emulator-api${{ matrix.api }}-instrumented-results", action)
        self.assertIn("arch: x86_64", action)
        self.assertIn("bash scripts/ci-onnx-emulator-gradle.sh", action)
        self.assertIn("ref: ${{ github.sha }}", action)
        self.assertIn("if: always()", action)
        self.assertIn("dpks-instrumentation-evidence.json", action)
        self.assertIn('"${{ matrix.api }}" x86_64', action)
        gradle_runner = (ROOT / "scripts/ci-onnx-emulator-gradle.sh").read_text()
        self.assertIn("connectedFlavorAtestDebugAndroidTest", gradle_runner)
        self.assertIn("Received status code 429", gradle_runner)
        self.assertIn("set -euo pipefail", gradle_runner)
        self.assertIn("attempt", gradle_runner)
        self.assertNotIn("connectedFlavorDefaultDebugAndroidTest", action)
        self.assertNotIn("connectedFlavorDefaultDebugAndroidTest", gradle_runner)

    def test_app_runner_is_only_test_dependency(self):
        gradle = (APP / "build.gradle").read_text()
        self.assertIn('testInstrumentationRunner "androidx.test.runner.AndroidJUnitRunner"',
                      gradle)
        self.assertIn("androidTestImplementation 'androidx.test:runner:1.7.0'", gradle)
        self.assertIn("androidTestImplementation 'androidx.test.ext:junit:1.3.0'", gradle)

    def test_api24_direct_boot_probe_is_bounded_and_does_not_unlock_screen(self):
        probe = (ROOT / ".github/workflows/android-onnx-api24-direct-boot.yml").read_text()
        self.assertIn("workflow_dispatch:", probe)
        self.assertNotIn("pull_request:", probe)
        self.assertIn("api24-aosp-direct-boot:", probe)
        self.assertIn("timeout-minutes: 16", probe)
        self.assertIn("system-images;android-24;default;x86_64", probe)
        self.assertIn("sys.boot_completed", probe)
        self.assertIn("pm path android", probe)
        self.assertIn("timeout --signal=TERM --kill-after=25s 8m", probe)
        self.assertIn("API24 boot attempt", probe)
        self.assertIn("bash scripts/ci-onnx-emulator-gradle.sh 24 x86_64", probe)
        self.assertIn("dpks-instrumentation-evidence.json", probe)
        self.assertNotIn("input keyevent", probe)

    def test_synthetic_lifecycle_cases_do_not_open_imported_models(self):
        suite = (APP / "src/androidTest/java/net/gsantner/markor/knowledge/"
                 "KnowledgeOnnxIsolatedLifecycleInstrumentedTest.java").read_text()
        for case in ("manifestWorkerIsPrivateAndIsolated",
                     "identityAnd384E5SmokesCanRunTwiceAcrossWorkerLifecycle",
                     "syntheticFdSessionUsesWorkerAndVerifiesOneInputOutput",
                     "cancellingPendingBindSilencesCallbacks",
                     "debugStallWatchdogKillsOnlyWorker",
                     "cancellingDebugStallKillsWorkerBeforeWatchdog",
                     "fdSessionRejectsWrongShaBeforeNativeOpen",
                     "fdSessionRejectsTruncatedAndTrailingBytes",
                     "cancellingBlockedFdReadKillsOnlyWorker"):
            self.assertIn(case, suite)
        self.assertIn("KnowledgeOnnxSmoke.identityModel()", suite)
        self.assertNotIn("readForCpuSession", suite)
        self.assertNotIn("modelPackages", suite)

    def test_synthetic_stall_is_debug_only_and_binder_observed(self):
        service = (APP / "src/flavorAtest/java/net/gsantner/markor/knowledge/"
                   "KnowledgeOnnxIsolatedService.java").read_text()
        suite = (APP / "src/androidTest/java/net/gsantner/markor/knowledge/"
                 "KnowledgeOnnxIsolatedLifecycleInstrumentedTest.java").read_text()
        self.assertIn("if (!BuildConfig.DEBUG || message.replyTo == null", service)
        self.assertIn("DEBUG_WATCHDOG_MILLIS", service)
        self.assertIn("new CountDownLatch(1).await()", service)
        self.assertIn("binder.linkToDeath", suite)
        self.assertIn("KnowledgeOnnxIsolatedProtocol.CANCEL_AND_EXIT", suite)

    def test_fd_failure_cases_use_generated_bytes_not_imported_files(self):
        suite = (APP / "src/androidTest/java/net/gsantner/markor/knowledge/"
                 "KnowledgeOnnxIsolatedLifecycleInstrumentedTest.java").read_text()
        self.assertIn("ParcelFileDescriptor.createPipe()", suite)
        self.assertIn("KnowledgeOnnxSessionPipe.sha256Hex(graph)", suite)
        self.assertIn("KnowledgeOnnxIsolatedProtocol.RESULT_SESSION_FAILED", suite)
        self.assertIn("connection.died.await(5, TimeUnit.SECONDS)", suite)
        self.assertNotIn("KnowledgeModelPackageStore", suite)

    def test_older_android_process_identity_fallback_remains(self):
        identity = (APP / "src/main/java/net/gsantner/markor/knowledge/"
                    "KnowledgeOnnxProcessIdentity.java").read_text()
        self.assertIn("Build.VERSION.SDK_INT >= 28", identity)
        self.assertIn("Build.VERSION.SDK_INT >= 34", identity)
        self.assertIn("Process.isIsolated()", identity)
        self.assertIn("Process.isIsolatedUid(Process.myUid())", identity)
        self.assertIn('new FileInputStream("/proc/self/cmdline")', identity)


if __name__ == "__main__":
    unittest.main()
