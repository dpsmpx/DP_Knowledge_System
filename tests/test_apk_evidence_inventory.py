"""Exact APK inventory is deterministic and never asserts release acceptance."""
import hashlib
import io
import tempfile
import unittest
import zipfile
from pathlib import Path

from scripts.ci_apk_evidence_inventory import inventory


class ApkEvidenceTests(unittest.TestCase):
    def test_inventory_and_no_signoff(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "fixture.apk"
            with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                archive.writestr("lib/arm64-v8a/libsynthetic.so", b"a" * 100)
                archive.writestr("lib/x86_64/libsynthetic.so", b"b" * 200)
                archive.writestr("assets/chaquopy/synthetic.imy", b"c" * 30)
                archive.writestr("META-INF/NOTICE.txt", b"synthetic notice")
                archive.writestr("res/raw/licenses_3rd_party.md", b"synthetic license")
            result = inventory(path, "a" * 40)
            self.assertEqual(result, inventory(path, "a" * 40))
            self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(), result["apk_sha256"])
            self.assertEqual(path.stat().st_size, result["apk_bytes"])
            self.assertEqual(5, result["entry_count"])
            self.assertEqual(100, result["native_abis"]["arm64-v8a"]["raw_bytes"])
            self.assertEqual(200, result["native_abis"]["x86_64"]["raw_bytes"])
            self.assertEqual(30, result["python_payload"]["raw_bytes"])
            self.assertEqual(["META-INF/NOTICE.txt", "res/raw/licenses_3rd_party.md"], result["notice_candidates"])
            self.assertFalse(result["license_signoff"])
            self.assertFalse(result["signature_verified"])
            with self.assertRaises(ValueError):
                inventory(path, "not-a-commit")

    def test_empty_archive_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "empty.apk"
            with zipfile.ZipFile(path, "w"):
                pass
            with self.assertRaises(ValueError):
                inventory(path, "a" * 40)

    def test_nested_python_archive_metadata(self):
        nested = io.BytesIO()
        with zipfile.ZipFile(nested, "w") as archive:
            archive.writestr("synthetic-1.dist-info/METADATA", "Name: synthetic")
            archive.writestr("synthetic-1.dist-info/LICENSE.txt", "Synthetic")
            archive.writestr("synthetic/module.so", b"x")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "fixture.apk"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("assets/chaquopy/requirements.imy", nested.getvalue())
                archive.writestr("assets/chaquopy/opaque.imy", b"not zip")
            records = inventory(path, "a" * 40)["python_archives"]
            self.assertEqual("not_zip_or_unreadable", records[0]["status"])
            self.assertEqual("zip_metadata_only", records[1]["status"])
            self.assertEqual(["synthetic-1.dist-info/METADATA"], records[1]["distribution_metadata"])
            self.assertEqual(["synthetic-1.dist-info/LICENSE.txt"], records[1]["notice_candidates"])
            self.assertEqual(1, records[1]["native_members"])
