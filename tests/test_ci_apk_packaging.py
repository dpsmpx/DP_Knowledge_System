"""Synthetic checks for lossless, four-ABI APK download compression."""

from __future__ import annotations

import contextlib
import io
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from scripts import ci_verify_apk_packaging as gate


ROOT = Path(__file__).resolve().parents[1]


class ApkPackagingGateTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.apk = Path(temporary.name) / "synthetic.apk"

    def build(self, *, omit=None, add=None, uncompressed=None):
        with zipfile.ZipFile(self.apk, "w") as archive:
            for name in sorted(gate.EXPECTED_JNI | ({add} if add else set())):
                if name == omit:
                    continue
                method = zipfile.ZIP_STORED if name == uncompressed else zipfile.ZIP_DEFLATED
                archive.writestr(name, b"synthetic native library" * 32,
                                 compress_type=method)

    def test_lossless_inventory_and_cli_pass(self):
        self.build()
        size, raw, compressed = gate.verify_apk_packaging(self.apk)
        self.assertGreater(raw, compressed)
        self.assertGreater(size, compressed)
        self.assertEqual(len(gate.EXPECTED_JNI), 44)
        self.assertEqual(gate.main(["verify", str(self.apk.parent)]), 0)

    def test_uncompressed_native_file_fails(self):
        self.build(uncompressed="lib/arm64-v8a/libonnxruntime.so")
        with self.assertRaisesRegex(gate.ApkPackagingError, "lossless ZIP"):
            gate.verify_apk_packaging(self.apk)

    def test_missing_abi_library_and_unexpected_native_file_fail(self):
        for missing in ("lib/x86/libpython3.10.so",
                        "lib/armeabi-v7a/libonnxruntime.so"):
            with self.subTest(missing=missing):
                self.build(omit=missing)
                with self.assertRaisesRegex(gate.ApkPackagingError, "inventory changed"):
                    gate.verify_apk_packaging(self.apk)
        self.build(add="lib/arm64-v8a/libunexpected.so")
        with self.assertRaisesRegex(gate.ApkPackagingError, "inventory changed"):
            gate.verify_apk_packaging(self.apk)

    def test_budget_and_invalid_inputs_fail_closed(self):
        self.build()
        with patch.object(gate, "MAX_APK_BYTES", 10):
            with self.assertRaisesRegex(gate.ApkPackagingError, "size budget"):
                gate.verify_apk_packaging(self.apk)
        self.apk.write_bytes(b"not a ZIP")
        with self.assertRaisesRegex(gate.ApkPackagingError, "cannot be inspected"):
            gate.verify_apk_packaging(self.apk)
        with contextlib.redirect_stderr(io.StringIO()) as errors:
            self.assertEqual(gate.main(["verify", str(self.apk)]), 1)
        self.assertNotIn(str(self.apk), errors.getvalue())

    def test_android_ci_and_gradle_preserve_universal_apk(self):
        gradle = (ROOT / "third_party/markor/app/build.gradle").read_text()
        workflow = (ROOT / ".github/workflows/android-knowledge-ci.yml").read_text()
        self.assertIn("abiFilters 'armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64'", gradle)
        self.assertIn("useLegacyPackaging true", gradle)
        self.assertNotIn("splits {", gradle)
        self.assertIn("scripts/ci_verify_apk_packaging.py", workflow)
        self.assertLess(workflow.index("Reject user data, secret keys"),
                        workflow.index("Verify compressed APK size"))
        self.assertLess(workflow.index("Verify compressed APK size"),
                        workflow.index("Upload verified debug QA candidate"))

    def test_device_qa_apk_is_tied_to_exact_checkout_sha(self):
        workflow = (ROOT / ".github/workflows/android-knowledge-ci.yml").read_text()
        source_expr = "${{ github.event.pull_request.head.sha || github.sha }}"
        self.assertIn(f"ref: {source_expr}", workflow)
        self.assertIn(f"DPKS_SOURCE_SHA: {source_expr}", workflow)
        self.assertIn('test "$(git rev-parse HEAD)" = "$DPKS_SOURCE_SHA"', workflow)
        self.assertIn('"$(git rev-parse HEAD)" > "$output/SOURCE_COMMIT"', workflow)
        self.assertIn(f"name: dpks-integration-debug-{source_expr}", workflow)
        self.assertNotIn('"$GITHUB_SHA" > "$output/SOURCE_COMMIT"', workflow)
        self.assertLess(workflow.index("Confirm exact source commit for QA build"),
                        workflow.index("Unit tests and unsigned debug build"))


if __name__ == "__main__":
    unittest.main()
