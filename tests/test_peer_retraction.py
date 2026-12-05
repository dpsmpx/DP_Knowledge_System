"""Explicit local withdrawal of the exact shared revision."""
import json
import tempfile
import unittest
from pathlib import Path

from tests.test_peer_comparison import sha
from ksys_android_bridge import (inspect_note, preview_fragment, record_decision,
                                 peer_journal_compare, record_peer_review)
from ksys.core.clock import FixedClock
from ksys.store.journal import Journal
from ksys.store.state import KnowledgeState
from ksys.store.workspace import Workspace


class PeerRetractionTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.local = Workspace(root / "local")
        self.foreign = Workspace(root / "foreign")
        note = "# Demo\nСтресс приводит к бессоннице.\n"
        frag = json.loads(inspect_note("synthetic.md", note))["fragments"][1]["id"]
        preview = json.loads(preview_fragment(str(self.local.root), "synthetic.md", note, frag))
        record_decision(str(self.local.root), "synthetic.md", note, frag,
                        preview["preview"]["options"][0]["reading_id"], "claim",
                        sha(note), preview["journal_head"])
        self.original = self.local.journal_path.read_bytes()
        original_event = Journal(self.local.journal_path, FixedClock()).entries()[0]
        self.target = original_event.data["node"]["id"]
        self.foreign.journal_path.parent.mkdir(parents=True)
        self.foreign.journal_path.write_bytes(self.original)
        Journal(self.foreign.journal_path, FixedClock()).append("retract",
                         {"target": self.target, "reason": "synthetic"})
        self.remote = self.foreign.journal_path.read_text(encoding="utf-8")
        self.peer = "b" * 64

    def preview(self):
        local = self.local.journal_path.read_text(encoding="utf-8")
        return json.loads(peer_journal_compare(str(self.local.root), self.remote, sha(self.remote),
                          sha(local), 0, 2, self.peer))["detail"]

    def commit(self, token, local_sha=None):
        local = self.local.journal_path.read_text(encoding="utf-8")
        return json.loads(record_peer_review(str(self.local.root), self.remote, sha(self.remote),
                          local_sha or sha(local), self.peer, 2, "adopt_retract", "", token))

    def test_explicit_retraction_and_receipt(self):
        detail = self.preview()
        self.assertTrue(detail["can_adopt_retract"])
        self.assertEqual(self.target, detail["retract_target"])
        with self.assertRaises(ValueError):
            self.commit("0" * 64)
        self.assertEqual(self.original, self.local.journal_path.read_bytes())
        self.commit(detail["retract_token"])
        self.assertTrue(self.local.journal_path.read_bytes().startswith(self.original))
        journal = Journal(self.local.journal_path, FixedClock())
        self.assertEqual([], journal.verify())
        state = KnowledgeState.replay(journal.entries())
        self.assertFalse(state.active(self.target))
        self.assertEqual("adopt_retract", journal.entries()[-1].data["peer_review"]["verdict"])
        self.assertEqual("adopt_retract", self.preview()["review_state"])

    def test_changed_revision_refused(self):
        detail = self.preview()
        original_sha = sha(self.original.decode("utf-8"))
        journal = Journal(self.local.journal_path, FixedClock())
        journal.append("accept", journal.entries()[0].data)
        self.assertFalse(self.preview()["can_adopt_retract"])
        with self.assertRaises(ValueError):
            self.commit(detail["retract_token"], original_sha)
        with self.assertRaises(ValueError):
            self.commit(detail["retract_token"])
        self.assertTrue(KnowledgeState.replay(journal.entries()).active(self.target))
