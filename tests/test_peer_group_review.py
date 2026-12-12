"""Grouped peer review regression: shared structural changes and live-source batches."""
import json
import tempfile
import unittest
from pathlib import Path

from tests.test_peer_comparison import sha
from ksys_android_bridge import (inspect_note, preview_fragment, record_decision,
                                 peer_journal_compare, record_peer_review,
                                 preview_reviewed_batch, accept_reviewed_batch)
from ksys.core.clock import FixedClock
from ksys.store.journal import Journal
from ksys.store.kb import KnowledgeBase, convert_role
from ksys.store.workspace import Workspace
from ksys.store.state import KnowledgeState


class PeerGroupTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.local = Workspace(self.root / "local")
        self.foreign = Workspace(self.root / "foreign")
        self.vault = self.root / "notes"
        self.vault.mkdir()
        self.peer = "c" * 64

    def read(self, ws):
        return ws.journal_path.read_text(encoding="utf-8") if ws.journal_path.exists() else ""

    def detail(self, seq):
        local, remote = self.read(self.local), self.read(self.foreign)
        result = json.loads(peer_journal_compare(str(self.local.root), remote, sha(remote),
                     sha(local), 0, seq, self.peer, str(self.vault)))
        return result

    def commit(self, seq, verdict, token, local_sha=None):
        local, remote = self.read(self.local), self.read(self.foreign)
        return json.loads(record_peer_review(str(self.local.root), remote, sha(remote),
                     local_sha or sha(local), self.peer, seq, verdict, str(self.vault), token))

    def kb(self, ws):
        return KnowledgeBase(ws, FixedClock(), use_cache=False)

    def seed(self, text, path):
        note = "# Demo\n" + text + "\n"
        (self.vault / path).write_text(note, encoding="utf-8")
        fragment = json.loads(inspect_note(path, note))["fragments"][1]["id"]
        preview = json.loads(preview_fragment(str(self.local.root), path, note, fragment))
        record_decision(str(self.local.root), path, note, fragment,
                        preview["preview"]["options"][0]["reading_id"], "claim",
                        sha(note), preview["journal_head"])
        return self.kb(self.local).journal.entries()[-1].data["node"]["id"]

    def node(self, kb, text):
        return convert_role(kb.preview(text).options[0]["nodes"][0], "claim")

    def copy_branch(self):
        self.foreign.journal_path.parent.mkdir(parents=True)
        self.foreign.journal_path.write_bytes(self.local.journal_path.read_bytes())

    def structure(self, op):
        a = self.seed("Стресс приводит к бессоннице.", "one.md")
        targets = [a]
        if op == "merge":
            targets.append(self.seed("Кофе вызывает усталость.", "two.md"))
        self.copy_branch()
        kb = self.kb(self.foreign)
        one = self.node(kb, "Шум вызывает бессонницу.")
        if op == "revise":
            kb.revise(a, one)
        elif op == "split":
            kb.split(a, [one, self.node(kb, "Стресс вызывает усталость.")])
        else:
            kb.merge_records(targets, one)
        return targets, len(kb.journal.entries())

    def check_structure(self, op):
        targets, seq = self.structure(op)
        old = self.read(self.local)
        preview = self.detail(seq)
        detail = preview["detail"]
        self.assertTrue(detail["can_adopt_group"], detail)
        self.assertEqual("adopt_" + op, detail["group_verdict"])
        self.assertEqual(len(targets), len(detail["group_before"]))
        self.assertEqual(2 if op == "split" else 1, len(detail["group_after"]))
        self.assertEqual(1, preview["review_counts"]["unreviewed"])
        with self.assertRaises(ValueError):
            self.commit(seq, "adopt_" + op, "0" * 64)
        self.assertEqual(old, self.read(self.local))
        self.commit(seq, "adopt_" + op, detail["group_token"])
        self.assertTrue(self.read(self.local).startswith(old))
        kb = self.kb(self.local)
        self.assertEqual([], kb.journal.verify())
        self.assertTrue(all(not kb.state.active(t) for t in targets))
        self.assertEqual(2 if op == "split" else 1, len(kb.state.claims()))
        self.assertEqual("adopt_" + op, kb.journal.entries()[-1].data["peer_review"]["verdict"])
        self.assertEqual(1, self.detail(seq)["review_counts"]["terminal"])
        self.assertTrue(self.commit(seq, "adopt_" + op, detail["group_token"])["duplicate"])

    def test_revision(self):
        self.check_structure("revise")

    def test_split(self):
        self.check_structure("split")

    def test_merge(self):
        self.check_structure("merge")

    def test_changed_shared_target(self):
        targets, seq = self.structure("revise")
        detail = self.detail(seq)["detail"]
        journal = self.kb(self.local).journal
        journal.append("accept", journal.entries()[0].data)
        self.assertFalse(self.detail(seq)["detail"]["can_adopt_group"])
        with self.assertRaises(ValueError):
            self.commit(seq, "adopt_revise", detail["group_token"])

    def batch(self):
        selections = []
        for path, text in [("one.md", "Стресс приводит к бессоннице."),
                           ("two.md", "Кофе вызывает усталость.")]:
            note = "# Demo\n" + text + "\n"
            (self.vault / path).write_text(note, encoding="utf-8")
            fragment = json.loads(inspect_note(path, note))["fragments"][1]["id"]
            preview = json.loads(preview_fragment(str(self.foreign.root), path, note, fragment))
            selections.append({"path": path, "markdown": note, "fragment_id": fragment,
                               "reading_id": preview["preview"]["options"][0]["reading_id"],
                               "role": "claim", "confidence": "high"})
        raw = json.dumps(selections)
        preview = json.loads(preview_reviewed_batch(str(self.foreign.root), raw))
        accept_reviewed_batch(str(self.foreign.root), raw, preview["batch_hash"], preview["journal_head"], True)

    def test_atomic_batch(self):
        self.batch()
        detail = self.detail(1)["detail"]
        self.assertTrue(detail["can_adopt_group"], detail)
        self.assertEqual(2, len(detail["group_after"]))
        self.assertFalse(self.local.root.exists())
        self.commit(1, "adopt_batch", detail["group_token"])
        kb = self.kb(self.local)
        self.assertEqual(1, len(kb.journal.entries()))
        self.assertEqual(2, len(kb.state.claims()))
        self.assertTrue(all(i["confidence"] is None for i in kb.journal.entries()[0].data["items"]))
        self.assertEqual("adopt_batch", self.detail(1)["detail"]["review_state"])

    def test_batch_source_change_is_atomic(self):
        self.batch()
        detail = self.detail(1)["detail"]
        self.assertTrue(detail["can_adopt_group"], detail)
        (self.vault / "two.md").write_text("Changed", encoding="utf-8")
        self.assertFalse(self.detail(1)["detail"]["can_adopt_group"])
        with self.assertRaises(ValueError):
            self.commit(1, "adopt_batch", detail["group_token"])
        self.assertFalse(self.local.journal_path.exists())
