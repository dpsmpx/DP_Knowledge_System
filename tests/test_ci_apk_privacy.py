"""Synthetic APK fixtures for the distributable privacy inventory gate."""

from __future__ import annotations

import contextlib
import io
import stat
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from scripts import ci_verify_apk_privacy as gate


class ApkPrivacyGateTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.apk = Path(self.directory.name) / "synthetic.apk"

    def build(self, extra=()):
        with zipfile.ZipFile(self.apk, "w", compression=zipfile.ZIP_DEFLATED) as out:
            for name in sorted(gate.REQUIRED):
                out.writestr(name, b"synthetic content")
            for name, data in extra:
                out.writestr(name, data)

    def rejected(self):
        with self.assertRaises(gate.ApkPrivacyError):
            gate.verify_apk(self.apk)

    def test_bounded_synthetic_apk_passes(self):
        self.build((("assets/chaquopy/runtime.zip", b"test"),
                    ("lib/arm64-v8a/libknowledge.so", b"binary")))
        entries, total = gate.verify_apk(self.apk)
        self.assertEqual(entries, 5)
        self.assertGreater(total, 0)
        self.assertEqual(gate.main(["verify", self.directory.name]), 0)

    def test_model_weights_and_private_material_are_rejected(self):
        for forbidden in ("assets/models/model.onnx", "assets/MODEL.GGUF",
                          "assets/training/checkpoint.safetensors",
                          "assets/notes/user.dpksn", "assets/private/secret.jks",
                          "assets/private-vault/notes.md", "assets/dpks-books-v1/book.md",
                          "assets/dpks-trained-models-v1/data", "assets/.obsidian/state",
                          "assets/ks.json", "assets/credentials.json"):
            with self.subTest(forbidden=forbidden):
                self.build(((forbidden, b"synthetic"),))
                self.rejected()

    def test_only_bounded_certificate_bundle_is_permitted(self):
        self.build(((gate.CA_BUNDLE, b"-----BEGIN CERTIFICATE-----\nsynthetic\n"),))
        self.assertEqual(gate.verify_apk(self.apk)[0], 4)
        self.build(((gate.CA_BUNDLE, b"-----BEGIN PRIVATE KEY-----\nsecret"),))
        self.rejected()
        self.build(((gate.CA_BUNDLE, b"-----BEGIN CERTIFICATE-----\n" * 40_000),))
        self.rejected()
        self.build((("assets/other/cacert.pem", b"-----BEGIN CERTIFICATE-----"),))
        self.rejected()

    def test_unsafe_paths_duplicate_entries_and_symlinks_are_rejected(self):
        for name in ("../secret.txt", "/data/user/0/private.txt", "a/../secret",
                     "assets\\secret", "C:/secret", "a//b"):
            with self.subTest(name=name):
                self.build(((name, b"synthetic"),))
                self.rejected()
        with zipfile.ZipFile(self.apk, "w") as out:
            for name in gate.REQUIRED:
                out.writestr(name, b"synthetic")
            with contextlib.redirect_stderr(io.StringIO()):
                out.writestr("classes.dex", b"duplicate")
        self.rejected()
        link = zipfile.ZipInfo("assets/link")
        link.create_system = 3
        link.external_attr = (stat.S_IFLNK | 0o777) << 16
        self.build(((link, b"target"),))
        self.rejected()

    def test_budget_and_missing_structure_fail_closed(self):
        self.build((("assets/big", b"a" * 200),))
        with patch.object(gate, "MAX_UNPACKED_BYTES", 100):
            self.rejected()
        with zipfile.ZipFile(self.apk, "w") as out:
            out.writestr("classes.dex", b"one")
        self.rejected()
        self.apk.write_bytes(b"not a ZIP")
        self.rejected()

    def test_cli_never_prints_private_filename(self):
        self.build((("assets/private-vault/secret-person-name.md", b"private"),))
        output = io.StringIO()
        with contextlib.redirect_stderr(output):
            self.assertEqual(gate.main(["verify", str(self.apk)]), 1)
        self.assertNotIn("secret-person-name", output.getvalue())
        self.assertIn("Privacy gate failed", output.getvalue())

    def test_android_ci_enforces_gate_after_build(self):
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/android-knowledge-ci.yml").read_text()
        self.assertIn("scripts/ci_verify_apk_privacy.py", workflow)
        self.assertLess(workflow.index("Unit tests and unsigned debug build"),
                        workflow.index("- name: Reject user data, secret keys"))
        self.assertIn("docs/INTEGRATION_ACCEPTANCE.md",
                      (root / "README.md").read_text())


if __name__ == "__main__":
    unittest.main()
