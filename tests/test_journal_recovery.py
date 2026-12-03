"""Synthetic recovery fixtures: original journal is never modified."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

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

    def test_hash_valid_but_invalid_payload_blocks_recovery(self):
        journal = Journal(self.path, FixedClock())
        journal.append("accept", {"private": "do not leak"})
        self.assertEqual([], journal.verify())
        self.path.write_bytes(self.path.read_bytes() + b'{')
        before = self.path.read_bytes()
        report = inspect_journal(self.path)
        self.assertEqual("semantic_error", report["status"])
        self.assertEqual("error", report["replay_status"])
        self.assertEqual(2, report["verified_entries"])
        self.assertEqual(1, report["replay_entries"])
        self.assertEqual(2, report["replay_failed_seq"])
        self.assertNotIn("do not leak", str(report))
        self.assertIsNone(report["candidate_bytes"])
        with self.assertRaisesRegex(KSError, "no safe recovery candidate"):
            export_recovery(self.path, self.dest, report["sha256"])
        self.assertFalse(self.dest.exists())
        self.assertEqual(before, self.path.read_bytes())

    def test_replay_diagnostic_blocks_recovery_even_without_exception(self):
        journal = Journal(self.path, FixedClock())
        journal.append("retract", {"target": "unknown-private-record"})
        report = inspect_journal(self.path)
        self.assertEqual("semantic_error", report["status"])
        self.assertEqual(1, report["replay_errors"])
        self.assertEqual(2, report["replay_failed_seq"])
        self.assertNotIn("unknown-private-record", str(report))

    def test_inference_failure_blocks_recovery_without_leaking_details(self):
        self.path.write_bytes(self.original + b'{')
        with patch("ksys.inference.engine.Engine.bulk_load",
                   side_effect=RuntimeError("private path and contents")):
            report = inspect_journal(self.path)
            self.assertEqual("semantic_error", report["status"])
            self.assertEqual(1, report["replay_entries"])
            self.assertIsNone(report["replay_failed_seq"])
            self.assertNotIn("private path", str(report))
            with self.assertRaisesRegex(KSError, "no safe recovery candidate"):
                export_recovery(self.path, self.dest, report["sha256"])
        self.assertFalse(self.dest.exists())

    def test_valid_fact_and_claim_replay_builds_both_layers(self):
        from ksys.ir.ksf import parse_one
        from ksys.semantics.normalize import ksf_symbol
        from ksys.store.kb import convert_role
        journal = Journal(self.path, FixedClock())
        for role, src in (("fact", "f(a)"), ("claim", "g(a)")):
            node = convert_role(parse_one(src, ksf_symbol), role)
            journal.append("accept", {"node": node.to_dict(), "role": role})
        self.path.write_bytes(self.path.read_bytes() + b'{')
        from ksys.inference.engine import Engine
        original_bulk_load = Engine.bulk_load
        calls = []
        def observe(engine, rules, facts):
            calls.append(len(facts))
            return original_bulk_load(engine, rules, facts)
        with patch.object(Engine, "bulk_load", observe):
            report = inspect_journal(self.path)
        self.assertEqual("torn_tail", report["status"])
        self.assertEqual("ok", report["replay_status"])
        self.assertEqual(3, report["replay_entries"])
        self.assertEqual([1, 2], calls)
        export_recovery(self.path, self.dest, report["sha256"])
        self.assertEqual([], Journal(self.dest, FixedClock()).verify())

    def test_stale_report_cannot_export(self):
        self.path.write_bytes(self.original + b'{')
        report = inspect_journal(self.path)
        self.path.write_bytes(self.original + b'{"different":')
        with self.assertRaisesRegex(KSError, "changed after recovery inspection"):
            export_recovery(self.path, self.dest, report["sha256"])
        self.assertFalse(self.dest.exists())
