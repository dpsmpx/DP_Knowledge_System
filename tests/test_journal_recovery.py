"""Synthetic recovery fixtures: original journal is never modified."""
import tempfile
import unittest
from pathlib import Path

from ksys.core.clock import FixedClock
from ksys.core.errors import KSError
from ksys.store.journal import Journal
from ksys.store.journal_recovery import export_recovery, inspect_journal


class JournalRecoveryTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name) / "journal.jsonl"
        self.dest = self.path.with_name("candidate.jsonl")
        journal = Journal(self.path, FixedClock())
        self.event = journal.append("label", {"key": "a", "label": "private\u2028text"})
        self.original = self.path.read_bytes()

    def test_jsonl_unicode_line_separator_roundtrips(self):
        fresh = Journal(self.path, FixedClock())
        self.assertEqual([self.event], fresh.entries())
        self.assertEqual([], fresh.verify())
        self.assertEqual("ok", inspect_journal(self.path)["status"])

    def test_torn_tail_recovery_copy_and_no_overwrite(self):
        for suffix in (b'{"incomplete":', b'{"label":"\xff'):
            with self.subTest(suffix=suffix):
                before = self.original + suffix
                self.path.write_bytes(before)
                report = inspect_journal(self.path)
                self.assertEqual("torn_tail", report["status"])
                self.assertEqual(2, report["first_bad_line"])
                self.assertEqual(len(self.original), report["verified_bytes"])
                self.assertNotIn("private", str(report))
                self.assertEqual(before, self.path.read_bytes())
                export_recovery(self.path, self.dest, report["sha256"])
                self.assertEqual(self.original, self.dest.read_bytes())
                self.assertEqual([], Journal(self.dest, FixedClock()).verify())
                with self.assertRaisesRegex(KSError, "destination already exists"):
                    export_recovery(self.path, self.dest, report["sha256"])
                with self.assertRaisesRegex(KSError, "destination already exists"):
                    export_recovery(self.path, self.path, report["sha256"])
                self.assertEqual(before, self.path.read_bytes())
                self.dest.unlink()

    def test_missing_lf_preserves_valid_final_event(self):
        before = self.original.rstrip(b"\n")
        self.path.write_bytes(before)
        report = inspect_journal(self.path)
        self.assertEqual("missing_final_lf", report["status"])
        self.assertEqual(1, report["verified_entries"])
        export_recovery(self.path, self.dest, report["sha256"])
        self.assertEqual(self.original, self.dest.read_bytes())
        self.assertEqual(before, self.path.read_bytes())

    def test_corrupt_completed_line_or_bad_hash_is_not_recoverable(self):
        for before in (self.original + b'{bad\n',
                       self.original.replace(b'"key":"a"', b'"key":"b"').rstrip(b"\n"),
                       b'[]\n' + self.original):
            with self.subTest(before=before):
                self.path.write_bytes(before)
                report = inspect_journal(self.path)
                self.assertEqual("corrupt", report["status"])
                with self.assertRaisesRegex(KSError, "no safe recovery candidate"):
                    export_recovery(self.path, self.dest, report["sha256"])
                self.assertFalse(self.dest.exists())
                self.assertEqual(before, self.path.read_bytes())

    def test_stale_report_cannot_export(self):
        self.path.write_bytes(self.original + b'{')
        report = inspect_journal(self.path)
        self.path.write_bytes(self.original + b'{"different":')
        with self.assertRaisesRegex(KSError, "changed after recovery inspection"):
            export_recovery(self.path, self.dest, report["sha256"])
        self.assertFalse(self.dest.exists())
