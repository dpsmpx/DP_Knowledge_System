"""Portable journal validation/recovery, entirely with synthetic decisions."""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "third_party" / "markor" / "app" / "src" / "main" / "python"))
from ksys_android_bridge import (journal_export_info, journal_restore_preview, journal_restore_commit,
                                 journal_recovery_inspect, journal_recovery_candidate)
from ksys.core.clock import FixedClock
from ksys.store.kb import KnowledgeBase
from ksys.store.workspace import Workspace


class BackupTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        ws = Workspace(self.root / "source")
        ws.init()
        kb = KnowledgeBase(ws, FixedClock(), use_cache=False)
        kb.accept_text("Кофе полезен.")
        self.original = ws.journal_path.read_text(encoding="utf-8")
        self.source = ws

    def test_recovery_bridge_works_without_opening_corrupt_kb(self):
        path = self.source.journal_path
        prefix = path.read_bytes()
        path.write_bytes(prefix + b'{"partial":')
        before = path.read_bytes()
        report = json.loads(journal_recovery_inspect(str(self.source.root)))
        self.assertEqual("dpksys.journal_recovery.v1", report["protocol"])
        self.assertEqual("torn_tail", report["status"])
        self.assertEqual("ok", report["replay_status"])
        self.assertNotIn("text", report)
        candidate = json.loads(journal_recovery_candidate(str(self.source.root), report["sha256"]))
        self.assertEqual(prefix, candidate["text"].encode("utf-8"))
        self.assertEqual(before, path.read_bytes())
        target = self.root / "recovered"
        preview = json.loads(journal_restore_preview(str(target), candidate["text"]))
        journal_restore_commit(str(target), candidate["text"], preview["sha256"])
        self.assertEqual(prefix, Workspace(target).journal_path.read_bytes())
        path.write_bytes(before + b"1")
        with self.assertRaises(Exception):
            journal_recovery_candidate(str(self.source.root), report["sha256"])

    def test_recovery_bridge_does_not_initialize_missing_workspace(self):
        target = self.root / "missing"
        report = json.loads(journal_recovery_inspect(str(target)))
        self.assertEqual("missing", report["status"])
        self.assertFalse(target.exists())

    def test_export_and_restore_keep_hash_chain(self):
        summary = json.loads(journal_export_info(str(self.source.root)))
        preview = json.loads(journal_restore_preview(str(self.root / "restored"), self.original))
        self.assertEqual(summary["head"], preview["head"])
        restored = json.loads(journal_restore_commit(
            str(self.root / "restored"), self.original, preview["sha256"]))
        self.assertEqual(preview["head"], restored["head"])
        self.assertEqual(self.original, Workspace(self.root / "restored")
                         .journal_path.read_text(encoding="utf-8"))

    def test_empty_decision_journal_has_no_export_payload(self):
        empty = Workspace(self.root / "no_decisions")
        with self.assertRaisesRegex(ValueError, "Journal is empty"):
            journal_export_info(str(empty.root))
        self.assertFalse(empty.journal_path.is_file())

    def test_restore_refuses_existing_journal_or_changed_preview(self):
        with self.assertRaises(ValueError):
            journal_restore_preview(str(self.source.root), self.original)
        with self.assertRaises(ValueError):
            journal_restore_commit(str(self.root / "other"), self.original, "wrong-hash")
        self.assertFalse((self.root / "other").exists())

    def test_export_and_restore_reject_hash_valid_invalid_payload(self):
        from ksys.store.journal import Journal
        journal = Journal(self.source.journal_path, FixedClock())
        journal.append("accept", {"invalid": "private payload"})
        self.assertEqual([], journal.verify())
        bad = self.source.journal_path.read_text(encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "complete replayable"):
            journal_export_info(str(self.source.root))
        import hashlib
        target = self.root / "invalid"
        with self.assertRaisesRegex(ValueError, "complete replayable"):
            journal_restore_preview(str(target), bad)
        with self.assertRaisesRegex(ValueError, "complete replayable"):
            journal_restore_commit(str(target), bad, hashlib.sha256(bad.encode()).hexdigest())
        self.assertFalse(target.exists())

    def test_invalid_embedded_schema_refused_before_restore(self):
        from ksys.store.journal import Journal
        journal = Journal(self.source.journal_path, FixedClock())
        journal.append("schema", {"schema": {"predicates": ["not a mapping"]}})
        self.assertEqual([], journal.verify())
        bad = self.source.journal_path.read_text(encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "complete replayable"):
            journal_restore_preview(str(self.root / "bad-schema"), bad)
        self.assertFalse((self.root / "bad-schema").exists())

    def test_missing_lf_requires_recovery_not_normal_backup(self):
        path = self.source.journal_path
        raw = path.read_bytes().rstrip(b"\n")
        path.write_bytes(raw)
        with self.assertRaisesRegex(ValueError, "complete replayable"):
            journal_export_info(str(self.source.root))
        with self.assertRaisesRegex(ValueError, "complete replayable"):
            journal_restore_preview(str(self.root / "missing-lf"), raw.decode())
        report = json.loads(journal_recovery_inspect(str(self.source.root)))
        self.assertEqual("missing_final_lf", report["status"])
        self.assertEqual(raw, path.read_bytes())

    def test_nonempty_whitespace_destination_is_not_empty(self):
        target = Workspace(self.root / "whitespace")
        target.init()
        target.journal_path.write_bytes(b" \n")
        with self.assertRaisesRegex(ValueError, "not empty"):
            journal_restore_preview(str(target.root), self.original)
        self.assertEqual(b" \n", target.journal_path.read_bytes())

    def test_rejects_tampered_backup(self):
        tampered = self.original.replace('"actor":"human:me"', '"actor":"intruder"')
        with self.assertRaises(ValueError):
            journal_restore_preview(str(self.root / "restored"), tampered)
        self.assertFalse((self.root / "restored").exists())


if __name__ == "__main__":
    unittest.main()
