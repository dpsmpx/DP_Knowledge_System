"""Cross-process journal write serialization, synthetic files only."""
import multiprocessing
import tempfile
import unittest
from pathlib import Path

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
        journal.append("label", {"key": key, "label": key})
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
                self.assertEqual(1, len(journal.entries()))
                self.assertEqual([], journal.verify())
            finally:
                start.set()
                for process in started:
                    if process.is_alive():
                        process.terminate()
                    process.join(5)
                ready.close()
                outcomes.close()
