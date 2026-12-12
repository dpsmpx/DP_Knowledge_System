"""Human peer review: exact CAS, causal provenance and limited local label resolution."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from tests.test_peer_comparison import event, content, sha
from ksys_android_bridge import peer_journal_compare, record_peer_review
from ksys.store.workspace import Workspace
from ksys.store.journal import Journal
from ksys.store.state import KnowledgeState
from ksys.core.clock import FixedClock
from ksys.core.errors import KSError


class ManualPeerReviewTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "scope"
        self.path = Workspace(self.root).journal_path
        self.path.parent.mkdir(parents=True)
        a = event(1, None)
        self.path.write_text(content([a, event(2, a["id"], data={"key": "x", "label": "local"})]))
        self.remote_events = [a, event(2, a["id"], data={"key": "x", "label": "remote"})]
        self.remote = content(self.remote_events)
        self.peer = "a" * 64

    def preview(self, seq=2):
        return json.loads(peer_journal_compare(str(self.root), self.remote, sha(self.remote),
                          sha(self.path.read_text()), 0, seq, self.peer))

    def commit(self, verdict, local_sha=None):
        return json.loads(record_peer_review(str(self.root), self.remote, sha(self.remote),
                          local_sha or sha(self.path.read_text()), self.peer, 2, verdict))

    def state(self):
        journal = Journal(self.path, FixedClock())
        self.assertEqual([], journal.verify())
        return KnowledgeState.replay(journal.entries())

    def test_receipt_is_inactive_and_terminal(self):
        before = self.path.read_bytes()
        first = self.commit("hold")
        self.assertTrue(self.path.read_bytes().startswith(before))
        self.assertEqual("local", self.state().labels["x"])
        self.assertEqual("hold", self.preview()["detail"]["review_state"])
        again = self.commit("hold")
        self.assertTrue(again["duplicate"])
        self.assertEqual(first["journal_id"], again["journal_id"])
        self.commit("reject")
        self.assertEqual("reject", self.preview()["detail"]["review_state"])
        with self.assertRaises(ValueError):
            self.commit("adopt_label")
        self.assertEqual("local", self.state().labels["x"])

    def test_adopt_label_preserves_history_and_provenance(self):
        detail = self.preview()["detail"]
        self.assertTrue(detail["can_adopt_label"])
        self.assertEqual("local", detail["local_label"])
        self.assertEqual("remote", detail["incoming_label"])
        before = self.path.read_bytes()
        self.commit("adopt_label")
        self.assertTrue(self.path.read_bytes().startswith(before))
        state = self.state()
        self.assertEqual("remote", state.labels["x"])
        receipt = state.entries[-1].data["peer_review"]
        self.assertEqual("adopt_label", receipt["verdict"])
        self.assertEqual(64, len(receipt["remote_event_commitment"]))
        self.assertEqual(64, len(receipt["local_commitment"]))
        self.remote_events.append(event(3, self.remote_events[-1]["id"], data={"key": "z", "label": "extension"}))
        self.remote = content(self.remote_events, False)
        self.assertTrue(self.commit("adopt_label")["duplicate"])

    def test_stale_and_concurrent_write_refused(self):
        expected = sha(self.path.read_text())
        Journal(self.path, FixedClock()).append("label", {"key": "z", "label": "changed"})
        with self.assertRaises(ValueError):
            self.commit("hold", expected)
        before = self.path.read_bytes()
        original = Journal.append
        path = self.path
        def race(journal, op, data):
            original(Journal(path, FixedClock()), "label", {"key": "race", "label": "changed"})
            return original(journal, op, data)
        with patch.object(Journal, "append", race):
            with self.assertRaises(KSError):
                self.commit("hold")
        self.assertTrue(self.path.read_bytes().startswith(before))
        self.assertEqual("changed", self.state().labels["race"])
        self.assertEqual("local", self.state().labels["x"])

    def test_other_operation_not_accepted(self):
        self.remote_events[1] = event(2, self.remote_events[0]["id"], "defer", {"reason": "synthetic"})
        self.remote = content(self.remote_events)
        self.assertFalse(self.preview()["detail"]["can_adopt_label"])
        with self.assertRaises(ValueError):
            self.commit("adopt_label")
        self.commit("keep_local")
        self.assertEqual("local", self.state().labels["x"])
