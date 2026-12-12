"""Portable journal validation/recovery, entirely with synthetic decisions."""
from __future__ import annotations

import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "third_party" / "markor" / "app" / "src" / "main" / "python"))
from ksys_android_bridge import (journal_export_info, journal_restore_preview, journal_restore_commit,
                                 journal_recovery_inspect, journal_recovery_candidate,
                                 portable_journal_validate, portable_journal_install,
                                 portable_restore_pending_inspect, portable_restore_pending_finish,
                                 portable_journal_prepare_coordinated,
                                 portable_journal_repair_coordinated,
                                 portable_restore_coordinated_finish)
from ksys.core.clock import FixedClock
from ksys.core.errors import KSError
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

    def _portable_target(self, key="a"):
        return self.root / "knowledge_workspaces_v2" / (key * 64)

    def test_portable_validation_is_read_only_and_install_preserves_exact_bytes(self):
        import hashlib
        target = self._portable_target()
        expected = hashlib.sha256(self.original.encode("utf-8")).hexdigest()
        info = json.loads(portable_journal_validate(self.original, expected))
        self.assertFalse(target.parent.exists())
        self.assertEqual("dpksys.backup.v1", info["protocol"])
        result = json.loads(portable_journal_install(str(target), self.original, expected))
        self.assertEqual(info, result)
        self.assertEqual(self.original.encode("utf-8"), Workspace(target).journal_path.read_bytes())
        self.assertFalse(Workspace(target).config_path.exists())
        self.assertFalse(Workspace(target).db_path.exists())
        self.assertFalse(target.with_name(target.name + ".restore-pending").exists())
        self.assertEqual([], list(self.root.glob("workspace-journal-*.tmp")))
        with self.assertRaises(ValueError):
            portable_journal_install(str(target), self.original, expected)
        self.assertEqual(self.original.encode("utf-8"), Workspace(target).journal_path.read_bytes())

    def test_portable_install_refuses_invalid_chain_or_hash_before_reservation(self):
        import hashlib
        target = self._portable_target()
        for content, expected in ((self.original, "0" * 64),
                                  (self.original.rstrip("\n"), hashlib.sha256(
                                      self.original.rstrip("\n").encode()).hexdigest()),
                                  (self.original + "{", hashlib.sha256(
                                      (self.original + "{").encode()).hexdigest())):
            with self.subTest(content_length=len(content)), self.assertRaises(ValueError):
                portable_journal_install(str(target), content, expected)
            self.assertFalse(target.parent.exists())
        from ksys.store.journal import Journal
        Journal(self.source.journal_path, FixedClock()).append("accept", {"invalid": "synthetic"})
        bad = self.source.journal_path.read_text(encoding="utf-8")
        with self.assertRaises(ValueError):
            portable_journal_install(str(target), bad, hashlib.sha256(bad.encode()).hexdigest())
        self.assertFalse(target.parent.exists())

    def test_portable_install_rejects_existing_empty_workspace_and_wrong_route(self):
        import hashlib
        expected = hashlib.sha256(self.original.encode()).hexdigest()
        target = self._portable_target()
        target.mkdir(parents=True)
        for path in (target, self.root / "legacy", target.parent / "invalid"):
            with self.subTest(path=path.name), self.assertRaises(ValueError):
                portable_journal_install(str(path), self.original, expected)
        self.assertEqual([], list(target.iterdir()))
        self.assertFalse((self.root / "legacy").exists())

    def test_portable_install_never_replaces_journal_created_during_reservation(self):
        import hashlib
        from unittest.mock import patch
        target = self._portable_target()
        expected = hashlib.sha256(self.original.encode()).hexdigest()
        path = Workspace(target).journal_path
        def competing_link(source, destination):
            self.assertEqual(path, destination)
            destination.write_bytes(b"competing journal")
            raise FileExistsError("already exists")
        with patch("os.link", side_effect=competing_link), self.assertRaises(FileExistsError):
            portable_journal_install(str(target), self.original, expected)
        self.assertEqual(b"competing journal", path.read_bytes())
        pending = target.with_name(target.name + ".restore-pending")
        self.assertEqual(expected, pending.read_text(encoding="ascii"))
        self.assertEqual([], list(self.root.glob("workspace-journal-*.tmp")))

    def test_portable_install_refuses_pending_marker_before_reservation(self):
        import hashlib
        target = self._portable_target()
        target.parent.mkdir()
        pending = target.with_name(target.name + ".restore-pending")
        pending.write_bytes(b"")
        with self.assertRaises(ValueError):
            portable_journal_install(str(target), self.original,
                                     hashlib.sha256(self.original.encode()).hexdigest())
        self.assertFalse(target.exists())
        self.assertEqual(b"", pending.read_bytes())

    def test_portable_install_retains_marker_when_readback_fails(self):
        import hashlib
        from unittest.mock import patch
        target = self._portable_target()
        expected = hashlib.sha256(self.original.encode()).hexdigest()
        with patch("ksys.store.journal_recovery.inspect_complete_journal",
                   side_effect=ValueError("synthetic readback failure")), self.assertRaises(ValueError):
            portable_journal_install(str(target), self.original, expected)
        self.assertEqual(self.original.encode(), Workspace(target).journal_path.read_bytes())
        self.assertEqual(expected, target.with_name(target.name + ".restore-pending")
                         .read_text(encoding="ascii"))
        with self.assertRaises(ValueError):
            portable_journal_install(str(target), self.original, expected)

    def _pending_fixture(self, content=None, marker=None):
        target = self._portable_target()
        path = Workspace(target).journal_path
        path.parent.mkdir(parents=True)
        pending = target.with_name(target.name + ".restore-pending")
        expected = hashlib.sha256(self.original.encode()).hexdigest()
        pending.write_bytes(expected.encode("ascii") if marker is None else marker)
        if content is not None:
            path.write_bytes(content)
        return target, pending, path, expected

    def test_pending_inspection_classifies_missing_invalid_and_matching_journal(self):
        target, pending, path, expected = self._pending_fixture()
        def inspect():
            return json.loads(portable_restore_pending_inspect(str(target)))
        self.assertEqual("missing_journal", inspect()["status"])
        self.assertFalse(path.exists())
        path.write_bytes(b"bad")
        self.assertEqual("invalid_journal", inspect()["status"])
        path.write_bytes(self.original.encode())
        pending.write_bytes(b"0" * 64)
        self.assertEqual("hash_mismatch", inspect()["status"])
        pending.write_bytes(b"")
        self.assertEqual("invalid_marker", inspect()["status"])
        pending.write_bytes(expected.encode())
        report = inspect()
        self.assertEqual("ready", report["status"])
        self.assertEqual(expected, report["sha256"])
        self.assertEqual(self.original.encode(), path.read_bytes())
        self.assertEqual([path], list(path.parent.iterdir()))
        self.assertTrue(pending.exists())

    def test_pending_finish_requires_exact_confirmation_and_preserves_journal(self):
        target, pending, path, expected = self._pending_fixture(self.original.encode())
        report = json.loads(portable_restore_pending_inspect(str(target)))
        for sha, head, count in (("0" * 64, report["head"], report["count"]),
                                 (expected, "J:wrong", report["count"]),
                                 (expected, report["head"], report["count"] + 1)):
            with self.assertRaises(ValueError):
                portable_restore_pending_finish(str(target), sha, head, count)
            self.assertTrue(pending.exists())
        finished = json.loads(portable_restore_pending_finish(
            str(target), expected, report["head"], report["count"]))
        self.assertEqual("finished", finished["status"])
        self.assertFalse(pending.exists())
        self.assertEqual(self.original.encode(), path.read_bytes())
        self.assertEqual("missing_marker", json.loads(
            portable_restore_pending_inspect(str(target)))["status"])
        with self.assertRaises(ValueError):
            portable_restore_pending_finish(str(target), expected, report["head"], report["count"])

    def test_pending_finish_refuses_changed_journal_after_preview(self):
        target, pending, path, expected = self._pending_fixture(self.original.encode())
        report = json.loads(portable_restore_pending_inspect(str(target)))
        path.write_bytes(self.original.encode() + b"\n")
        with self.assertRaises(ValueError):
            portable_restore_pending_finish(str(target), expected, report["head"], report["count"])
        self.assertTrue(pending.exists())
        self.assertEqual(self.original.encode() + b"\n", path.read_bytes())

    def test_coordinated_prepare_keeps_package_bound_marker_and_blocks_old_finish(self):
        target = self._portable_target()
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        package = hashlib.sha256(b"synthetic authenticated manifest").hexdigest()
        result = json.loads(portable_journal_prepare_coordinated(
            str(target), self.original, sha, package))
        pending = target.with_name(target.name + ".restore-pending")
        self.assertEqual("coordinated_pending", result["status"])
        self.assertEqual(package, result["package_sha256"])
        self.assertEqual("v2:" + sha + ":" + package, pending.read_text())
        self.assertEqual(self.original.encode(), Workspace(target).journal_path.read_bytes())
        self.assertEqual("coordinated_pending", json.loads(
            portable_restore_pending_inspect(str(target)))["status"])
        with self.assertRaises(ValueError):
            portable_restore_pending_finish(str(target), sha, result["head"], result["count"])
        with self.assertRaises(ValueError):
            portable_journal_install(str(target), self.original, sha)
        self.assertTrue(pending.exists())
        self.assertFalse(Workspace(target).config_path.exists())

    def test_coordinated_prepare_rejects_bad_package_binding_before_writes(self):
        target = self._portable_target()
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        with self.assertRaises(ValueError):
            portable_journal_prepare_coordinated(str(target), self.original, sha, "invalid")
        self.assertFalse(target.parent.exists())

    def test_coordinated_prepare_readback_failure_remains_blocked(self):
        from unittest.mock import patch
        target = self._portable_target()
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        package = "b" * 64
        with patch("ksys.store.journal_recovery.inspect_complete_journal",
                   side_effect=ValueError("synthetic readback failure")), self.assertRaises(ValueError):
            portable_journal_prepare_coordinated(str(target), self.original, sha, package)
        pending = target.with_name(target.name + ".restore-pending")
        self.assertEqual("v2:" + sha + ":" + package, pending.read_text())
        self.assertEqual("coordinated_pending", json.loads(
            portable_restore_pending_inspect(str(target)))["status"])
        self.assertEqual([], list(self.root.glob("workspace-journal-*.tmp")))

    def test_coordinated_repair_handles_all_prepublication_directory_stages(self):
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        package = "b" * 64
        for key, depth in (("a", 0), ("b", 1), ("c", 2), ("d", 3), ("e", 4)):
            with self.subTest(depth=depth):
                target = self._portable_target(key)
                path = Workspace(target).journal_path
                target.parent.mkdir(exist_ok=True)
                pending = target.with_name(target.name + ".restore-pending")
                pending.write_text("v2:" + sha + ":" + package, encoding="ascii")
                if depth:
                    (target, target / "data", path.parent, path.parent)[depth - 1].mkdir(parents=True)
                if depth == 4:
                    path.with_name("." + path.name + ".lock").touch()
                for _ in range(2):
                    result = json.loads(portable_journal_repair_coordinated(
                        str(target), self.original, sha, package))
                    self.assertEqual("coordinated_pending", result["status"])
                    self.assertEqual(self.original.encode(), path.read_bytes())
                    self.assertEqual("v2:" + sha + ":" + package, pending.read_text())
                self.assertFalse(Workspace(target).config_path.exists())
                self.assertFalse(Workspace(target).db_path.exists())
        self.assertEqual([], list(self.root.glob("workspace-journal-*.tmp")))

    def test_coordinated_repair_refuses_missing_wrong_or_legacy_marker(self):
        target = self._portable_target()
        target.parent.mkdir()
        pending = target.with_name(target.name + ".restore-pending")
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        for marker in (None, sha, "v2:" + sha + ":" + "c" * 64, ""):
            if marker is not None:
                pending.write_text(marker, encoding="ascii")
            with self.assertRaises(ValueError):
                portable_journal_repair_coordinated(str(target), self.original, sha, "b" * 64)
            self.assertFalse(target.exists())
            if marker is not None:
                self.assertEqual(marker, pending.read_text())

    def test_coordinated_repair_refuses_unexpected_workspace_or_journal(self):
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        for key, extra in (("a", "ks.json"), ("b", "data/formal/journal.jsonl")):
            target = self._portable_target(key)
            target.parent.mkdir(exist_ok=True)
            pending = target.with_name(target.name + ".restore-pending")
            pending.write_text("v2:" + sha + ":" + "b" * 64, encoding="ascii")
            file = target / extra
            file.parent.mkdir(parents=True)
            file.write_bytes(b"unexpected")
            with self.assertRaises((ValueError, KSError)):
                portable_journal_repair_coordinated(str(target), self.original, sha, "b" * 64)
            self.assertEqual(b"unexpected", file.read_bytes())
            self.assertTrue(pending.exists())
            lock = Workspace(target).journal_path.with_name(".journal.jsonl.lock")
            self.assertFalse(lock.exists())

    def test_coordinated_repair_never_replaces_competing_publication(self):
        from unittest.mock import patch
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        target, pending, path, _ = self._pending_fixture(
            marker=("v2:" + sha + ":" + "b" * 64).encode())
        def competing_link(source, destination):
            self.assertEqual(path, destination)
            destination.write_bytes(b"competing")
            raise FileExistsError("already exists")
        with patch("os.link", side_effect=competing_link), self.assertRaises(FileExistsError):
            portable_journal_repair_coordinated(str(target), self.original, sha, "b" * 64)
        self.assertEqual(b"competing", path.read_bytes())
        self.assertTrue(pending.exists())
        self.assertEqual([], list(self.root.glob("workspace-journal-*.tmp")))

    def test_coordinated_repair_rejects_redirected_lock(self):
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        target, pending, path, _ = self._pending_fixture(
            marker=("v2:" + sha + ":" + "b" * 64).encode())
        outside = self.root / "outside-lock"
        outside.touch()
        try:
            path.with_name(".journal.jsonl.lock").symlink_to(outside)
        except (OSError, NotImplementedError):
            self.skipTest("symlink unavailable")
        with self.assertRaises(ValueError):
            portable_journal_repair_coordinated(str(target), self.original, sha, "b" * 64)
        self.assertFalse(path.exists())
        self.assertEqual(b"", outside.read_bytes())
        self.assertTrue(pending.exists())

    def test_coordinated_finish_exact_confirmation_only_removes_marker(self):
        target = self._portable_target()
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        package = "b" * 64
        result = json.loads(portable_journal_prepare_coordinated(str(target), self.original, sha, package))
        pending = target.with_name(target.name + ".restore-pending")
        path = Workspace(target).journal_path
        for wrong_sha, head, count, binding in (
                ("0" * 64, result["head"], result["count"], package),
                (sha, "J:wrong", result["count"], package),
                (sha, result["head"], result["count"] + 1, package),
                (sha, result["head"], result["count"], "c" * 64)):
            with self.assertRaises(ValueError):
                portable_restore_coordinated_finish(str(target), wrong_sha, head, count, binding)
            self.assertTrue(pending.exists())
            self.assertEqual(self.original.encode(), path.read_bytes())
        finished = json.loads(portable_restore_coordinated_finish(
            str(target), sha, result["head"], result["count"], package))
        self.assertEqual("coordinated_finished", finished["status"])
        self.assertEqual(package, finished["package_sha256"])
        self.assertEqual(sha, finished["sha256"])
        self.assertFalse(pending.exists())
        self.assertEqual(self.original.encode(), path.read_bytes())
        self.assertFalse(Workspace(target).config_path.exists())
        self.assertFalse(Workspace(target).db_path.exists())
        with self.assertRaises(ValueError):
            portable_restore_coordinated_finish(str(target), sha, result["head"], result["count"], package)

    def test_coordinated_finish_refuses_legacy_missing_and_changed_journal(self):
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        package = "b" * 64
        info = json.loads(portable_journal_validate(self.original, sha))
        target, pending, path, _ = self._pending_fixture(self.original.encode())
        def finish():
            return portable_restore_coordinated_finish(str(target), sha, info["head"], info["count"], package)
        with self.assertRaises(ValueError):
            finish()
        pending.write_text("v2:" + sha + ":" + package)
        path.unlink()
        with self.assertRaises(ValueError):
            finish()
        path.write_bytes(b"unexpected")
        with self.assertRaises((ValueError, KSError)):
            finish()
        self.assertEqual(b"unexpected", path.read_bytes())
        self.assertTrue(pending.exists())
        self.assertFalse(path.with_name(".journal.jsonl.lock").exists())

    def test_coordinated_finish_refuses_marker_change_under_lock(self):
        from unittest.mock import patch
        from contextlib import contextmanager
        from ksys.store.journal import journal_write_lock
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        package = "b" * 64
        target = self._portable_target()
        info = json.loads(portable_journal_prepare_coordinated(str(target), self.original, sha, package))
        pending = target.with_name(target.name + ".restore-pending")
        path = Workspace(target).journal_path

        @contextmanager
        def changed_lock(journal_path):
            with journal_write_lock(journal_path):
                pending.write_text("v2:" + sha + ":" + "c" * 64)
                yield

        with patch("ksys.store.journal.journal_write_lock", changed_lock), self.assertRaises(ValueError):
            portable_restore_coordinated_finish(str(target), sha, info["head"], info["count"], package)
        self.assertEqual("v2:" + sha + ":" + "c" * 64, pending.read_text())
        self.assertEqual(self.original.encode(), path.read_bytes())

    def test_coordinated_finish_refuses_nonempty_lock(self):
        sha = hashlib.sha256(self.original.encode()).hexdigest()
        package = "b" * 64
        target = self._portable_target()
        info = json.loads(portable_journal_prepare_coordinated(str(target), self.original, sha, package))
        path = Workspace(target).journal_path
        lock = path.with_name(".journal.jsonl.lock")
        lock.write_bytes(b"unexpected")
        with self.assertRaises(ValueError):
            portable_restore_coordinated_finish(str(target), sha, info["head"], info["count"], package)
        self.assertEqual(b"unexpected", lock.read_bytes())
        self.assertTrue(target.with_name(target.name + ".restore-pending").exists())

    def test_portable_install_refuses_redirected_namespace(self):
        import hashlib
        target = self._portable_target()
        outside = self.root / "outside"
        outside.mkdir()
        try:
            target.parent.symlink_to(outside, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest("symlink unavailable")
        with self.assertRaises(ValueError):
            portable_journal_install(str(target), self.original,
                                     hashlib.sha256(self.original.encode()).hexdigest())
        self.assertEqual([], list(outside.iterdir()))

    def test_rejects_tampered_backup(self):
        tampered = self.original.replace('"actor":"human:me"', '"actor":"intruder"')
        with self.assertRaises(ValueError):
            journal_restore_preview(str(self.root / "restored"), tampered)
        self.assertFalse((self.root / "restored").exists())


if __name__ == "__main__":
    unittest.main()
