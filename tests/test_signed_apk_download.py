"""Offline checksum/ZIP triage for downloaded release APKs, no Android needed."""

from __future__ import annotations

import hashlib
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/verify_signed_apk_download.sh"


class SignedApkDownloadDiagnosticTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.folder = Path(temporary.name)
        self.apk = self.folder / "dpks-42-signed.apk"
        self.checksum = self.folder / "dpks-42-signed.apk.sha256"
        with zipfile.ZipFile(self.apk, "w") as archive:
            archive.writestr("AndroidManifest.xml", b"synthetic metadata")
        self.write_checksum()

    def write_checksum(self, *, digest=None, basename=None):
        if digest is None:
            digest = hashlib.sha256(self.apk.read_bytes()).hexdigest()
        self.checksum.write_text(
            f"{digest}  {basename or self.apk.name}\n", encoding="ascii"
        )

    def invoke(self):
        return subprocess.run(
            ["bash", str(SCRIPT), str(self.apk), str(self.checksum)],
            check=False, capture_output=True, text=True,
        )

    def test_exact_published_bytes_pass_without_network(self):
        result = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("PASS: downloaded APK matches release checksum", result.stdout)
        self.assertIn("not signature verification", result.stdout)
        self.assertNotIn(str(self.folder), result.stdout + result.stderr)

    def test_wrong_bytes_fail_with_count_only_diagnostics(self):
        with self.apk.open("ab") as stream:
            stream.write(b"altered-after-download")
        result = self.invoke()
        self.assertEqual(result.returncode, 1)
        self.assertIn("SHA-256 mismatch", result.stderr)
        self.assertIn("bytes=", result.stderr)
        self.assertNotIn(str(self.folder), result.stderr)

    def test_html_download_fails_even_if_checksum_matches(self):
        self.apk.write_bytes(b"<!doctype html><title>sign in</title>")
        self.write_checksum()
        result = self.invoke()
        self.assertEqual(result.returncode, 1)
        self.assertIn("not an APK ZIP header", result.stderr)

    def test_untrusted_checksum_filename_and_format_fail_closed(self):
        for line in (
            "../elsewhere.apk", "dpks-43-signed.apk", "../../dpks-42-signed.apk"
        ):
            with self.subTest(line=line):
                self.write_checksum(basename=line)
                result = self.invoke()
                self.assertEqual(result.returncode, 2)
                self.assertIn("checksum record", result.stderr)
        self.write_checksum()
        with self.checksum.open("a", encoding="ascii") as stream:
            stream.write("another record\n")
        self.assertEqual(self.invoke().returncode, 2)

    def test_absent_files_and_invalid_signature_are_rejected(self):
        self.checksum.write_text("not a digest\n", encoding="ascii")
        self.assertEqual(self.invoke().returncode, 2)
        self.checksum.unlink()
        self.assertEqual(self.invoke().returncode, 2)


if __name__ == "__main__":
    unittest.main()
