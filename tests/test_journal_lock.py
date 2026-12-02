"""Cross-process journal write serialization, synthetic files only."""
import multiprocessing
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from ksys.core.clock import FixedClock
from ksys.core.errors import ErrorKind, KSError
from ksys.store.journal import Journal, journal_write_lock


def _writer(path, ready, start, outcomes, key):
    journal = Journal(Path(path), FixedClock())
    journal.entries()
    ready.put(key)
    if not start.wait(10):
        outcomes.put("start-timeout")
        return
    try:
        journal.append_many("label", [
            {"key": key + suffix, "label": key} for suffix in ("1", "2", "3")
        ])
    except KSError as exc:
        outcomes.put((exc.kind.value, exc.message))
    else:
        outcomes.put("ok")


class JournalLockTests(unittest.TestCase):
    def test_read_only_does_not_create_lock_or_journal(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "nested" / "journal.jsonl"
            journal = Journal(path, FixedClock())
            self.assertIsNone(journal.head)
            self.assertEqual([], journal.verify())
            self.assertFalse(path.parent.exists())

    def test_timeout_then_release_does_not_modify_journal(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "journal.jsonl"
            path.write_bytes(b"")
            with journal_write_lock(path):
                with self.assertRaisesRegex(KSError, "journal write lock busy") as ctx:
                    with journal_write_lock(path, timeout=0.05):
                        self.fail("lock unexpectedly acquired")
                self.assertEqual(ErrorKind.JOURNAL_ERROR, ctx.exception.kind)
                self.assertEqual(b"", path.read_bytes())
            journal = Journal(path, FixedClock())
            self.assertEqual(1, journal.append("label", {"key": "a", "label": "A"}).seq)
            self.assertEqual([], journal.verify())

    def test_append_many_encodes_every_event_before_writing(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "journal.jsonl"
            journal = Journal(path, FixedClock())
            journal.append("label", {"key": "a", "label": "A"})
            before = path.read_bytes()
            head = journal.head
            for invalid in (object(), "\ud800"):
                with self.subTest(invalid=type(invalid)):
                    with self.assertRaises((TypeError, UnicodeError)):
                        journal.append_many("label", [
                            {"key": "b", "label": "B"},
                            {"key": "c", "label": invalid},
                        ])
                    self.assertEqual(before, path.read_bytes())
                    self.assertEqual(head, journal.head)
                    self.assertEqual([], journal.verify())

    def test_group_preserves_exact_prefix_and_publishes_full_chain(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "journal.jsonl"
            journal = Journal(path, FixedClock())
            first = journal.append("label", {"key": "a", "label": "A"})
            # Legacy blank lines/CRLF must not be canonicalized during copy.
            path.write_bytes(path.read_bytes().replace(b"\n", b"\r\n") + b"\r\n")
            prefix = path.read_bytes()
            journal = Journal(path, FixedClock())
            group = journal.append_many("label", [
                {"key": "b", "label": "B"}, {"key": "c", "label": "C"}
            ])
            self.assertTrue(path.read_bytes().startswith(prefix))
            self.assertEqual(first.id, group[0].prev)
            fresh = Journal(path, FixedClock())
            self.assertEqual([first, *group], fresh.entries())
            self.assertEqual([], fresh.verify())
            self.assertEqual([], list(path.parent.glob(".journal-group-*")))

    def test_group_publication_failure_keeps_original_bytes_and_cache(self):
        for operation in ("shutil.copyfileobj", "os.fsync", "os.replace"):
            with self.subTest(operation=operation), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / "journal.jsonl"
                journal = Journal(path, FixedClock())
                first = journal.append("label", {"key": "a", "label": "A"})
                before = path.read_bytes()
                with patch("ksys.store.journal." + operation, side_effect=OSError("synthetic I/O")):
                    with self.assertRaisesRegex(KSError, "group publication failed"):
                        journal.append_many("label", [
                            {"key": "b", "label": "B"}, {"key": "c", "label": "C"}
                        ])
                self.assertEqual(before, path.read_bytes())
                self.assertEqual([first], journal.entries())
                self.assertEqual([], journal.verify())
                self.assertEqual([], list(path.parent.glob(".journal-group-*")))
                self.assertEqual([first], Journal(path, FixedClock()).entries())

    def test_group_from_missing_journal_does_not_publish_on_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "journal.jsonl"
            journal = Journal(path, FixedClock())
            with patch("ksys.store.journal.os.replace", side_effect=OSError("synthetic I/O")):
                with self.assertRaises(KSError):
                    journal.append_many("label", [
                        {"key": "a", "label": "A"}, {"key": "b", "label": "B"}
                    ])
            self.assertFalse(path.exists())
            self.assertEqual([], journal.entries())
            self.assertEqual([], list(path.parent.glob(".journal-group-*")))

    def test_two_processes_with_same_snapshot_cannot_fork_chain(self):
        # Spawn exercises independently opened lock descriptors on all OSes.
        ctx = multiprocessing.get_context("spawn")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "journal.jsonl"
            ready, outcomes, start = ctx.Queue(), ctx.Queue(), ctx.Event()
            processes = [ctx.Process(target=_writer, args=(str(path), ready, start, outcomes, key))
                         for key in ("a", "b")]
            started = []
            try:
                for process in processes:
                    process.start()
                    started.append(process)
                self.assertEqual({"a", "b"}, {ready.get(timeout=15), ready.get(timeout=15)})
                start.set()
                result = [outcomes.get(timeout=15), outcomes.get(timeout=15)]
                self.assertEqual(1, result.count("ok"))
                self.assertIn(("JOURNAL_ERROR", "journal changed since read; reopen"), result)
                for process in processes:
                    process.join(10)
                    self.assertEqual(0, process.exitcode)
                journal = Journal(path, FixedClock())
                entries = journal.entries()
                self.assertEqual(3, len(entries))
                winner = entries[0].data["label"]
                self.assertIn(winner, ("a", "b"))
                self.assertEqual([winner + str(i) for i in (1, 2, 3)],
                                 [entry.data["key"] for entry in entries])
                self.assertEqual([1, 2, 3], [entry.seq for entry in entries])
                self.assertEqual([], journal.verify())
            finally:
                start.set()
                for process in started:
                    if process.is_alive():
                        process.terminate()
                    process.join(5)
                ready.close()
                outcomes.close()
