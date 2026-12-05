"""Synthetic source-verified adoption with real Android decision format."""
import json
import tempfile
import unittest
from pathlib import Path

from tests.test_peer_comparison import sha
from ksys_android_bridge import (inspect_note, preview_fragment, record_decision,
                                 peer_journal_compare, record_peer_review, _peer_statement_plan)
from ksys.store.workspace import Workspace
from ksys.store.journal import Journal
from ksys.core.clock import FixedClock


class PeerStatementTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.vault = root / "notes"
        self.vault.mkdir()
        self.note = self.vault / "synthetic.md"
        self.markdown = "# Demo\nСтресс приводит к бессоннице.\n"
        self.note.write_text(self.markdown, encoding="utf-8")
        foreign = str(root / "foreign")
        frag = json.loads(inspect_note("synthetic.md", self.markdown))["fragments"][1]["id"]
        preview = json.loads(preview_fragment(foreign, "synthetic.md", self.markdown, frag))
        reading = preview["preview"]["options"][0]["reading_id"]
        record_decision(foreign, "synthetic.md", self.markdown, frag, reading, "claim",
                        sha(self.markdown), preview["journal_head"])
        self.remote = Workspace(Path(foreign)).journal_path.read_text(encoding="utf-8")
        self.local = Workspace(root / "local")
        self.peer = "a" * 64

    def preview(self):
        local = self.local.journal_path.read_text() if self.local.journal_path.exists() else ""
        return json.loads(peer_journal_compare(str(self.local.root), self.remote, sha(self.remote),
                          sha(local), 0, 1, self.peer, str(self.vault)))["detail"]

    def commit(self, token):
        return json.loads(record_peer_review(str(self.local.root), self.remote, sha(self.remote),
                          sha(""), self.peer, 1, "adopt_statement", str(self.vault), token))

    def test_reconstruct_and_append(self):
        # Direct synthetic reconstruction must pass independently of UI error
        # translation; a failure now identifies the precise validation gate.
        plan = _peer_statement_plan(self.local, str(self.vault), "", self.remote, 1)
        self.assertEqual("claim", plan["role"])
        detail = self.preview()
        self.assertTrue(detail["can_adopt_statement"], detail.get("statement_block_reason"))
        self.assertEqual("claim", detail["statement_role"])
        self.assertEqual("synthetic.md", detail["statement_source"])
        self.assertEqual(64, len(detail["statement_token"]))
        self.assertFalse(self.local.root.exists())
        self.commit(detail["statement_token"])
        journal = Journal(self.local.journal_path, FixedClock())
        self.assertEqual([], journal.verify())
        event = journal.entries()[0]
        self.assertEqual("accept", event.op)
        self.assertEqual("claim", event.data["role"])
        self.assertEqual("adopt_statement", event.data["peer_review"]["verdict"])
        self.assertIsNone(event.data["confidence"])
        self.assertEqual("adopt_statement", self.preview()["review_state"])
        self.assertEqual(self.markdown, self.note.read_text(encoding="utf-8"))

    def test_source_change_and_wrong_plan_refused(self):
        detail = self.preview()
        self.assertTrue(detail["can_adopt_statement"], detail.get("statement_block_reason"))
        with self.assertRaises(ValueError):
            self.commit("0" * 64)
        self.note.write_text(self.markdown + "\nchanged", encoding="utf-8")
        self.assertFalse(self.preview()["can_adopt_statement"])
        with self.assertRaises(ValueError):
            self.commit(detail["statement_token"])
        self.assertFalse(self.local.journal_path.exists())

    def test_redirected_note_refused(self):
        detail = self.preview()
        self.assertTrue(detail["can_adopt_statement"], detail.get("statement_block_reason"))
        target = self.vault.parent / "other.md"
        target.write_text(self.markdown, encoding="utf-8")
        self.note.unlink()
        self.note.symlink_to(target)
        blocked = self.preview()
        self.assertFalse(blocked["can_adopt_statement"])
        self.assertEqual("source_unavailable", blocked["statement_block_reason"])
        with self.assertRaises(ValueError):
            self.commit(detail["statement_token"])
