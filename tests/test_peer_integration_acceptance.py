"""Synthetic round-trip of receipts, direct aliases and scope-independent review."""
import json
import tempfile
import unittest
from pathlib import Path

from tests.test_peer_comparison import event, content, sha
from ksys_android_bridge import peer_journal_compare, record_peer_review, peer_journal_commitments
from ksys.store.journal import Journal
from ksys.store.journal_recovery import validate_complete_journal
from ksys.store.workspace import Workspace
from ksys.store.state import KnowledgeState
from ksys.core.clock import FixedClock
from ksys.core.errors import KSError
from ksys.store.peer_review import ADOPTIONS, CONTEXT_ONLY
from ksys.store.journal import OPS


class PeerIntegrationAcceptance(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.a, self.b = Workspace(self.root / "a"), Workspace(self.root / "b")
        self.base = event(1, None)
        self.remote_events = [self.base, event(2, self.base["id"], "alias",
                                  {"alias": "coffee", "canonical": "caffeine"})]
        self.remote = content(self.remote_events)
        self.peer = "d" * 64
        self.a.journal_path.parent.mkdir(parents=True)
        self.a.journal_path.write_text(content([self.base]), encoding="utf-8")

    def read(self, ws):
        return ws.journal_path.read_text(encoding="utf-8") if ws.journal_path.exists() else ""

    def preview(self, ws, seq=2):
        return json.loads(peer_journal_compare(str(ws.root), self.remote, sha(self.remote),
                          sha(self.read(ws)), 0, seq, self.peer))

    def commit(self, ws, verdict, seq=2):
        return json.loads(record_peer_review(str(ws.root), self.remote, sha(self.remote),
                          sha(self.read(ws)), self.peer, seq, verdict))

    def test_inventory_complete(self):
        self.assertEqual(OPS, set(ADOPTIONS.values()) | CONTEXT_ONLY)
        self.assertFalse(set(ADOPTIONS.values()) & CONTEXT_ONLY)
        self.remote_events.append(event(3, self.remote_events[-1]["id"], "defer",
                                        {"reason": "synthetic"}))
        self.remote = content(self.remote_events)
        result = self.preview(self.a, 3)
        self.assertTrue(result["detail"]["review_only"])
        self.assertEqual({"adoption_candidate": 1, "review_only": 1}, result["operation_counts"])
        with self.assertRaises(ValueError):
            self.commit(self.a, "adopt_alias", 3)

    def test_alias_roundtrip_and_scope_isolation(self):
        self.assertTrue(self.preview(self.a)["detail"]["can_adopt_alias"])
        self.commit(self.a, "adopt_alias")
        journal = Journal(self.a.journal_path, FixedClock())
        state = KnowledgeState.replay(journal.entries())
        self.assertEqual({"coffee": "caffeine"}, state.aliases)
        self.assertEqual("adopt_alias", self.preview(self.a)["detail"]["review_state"])
        self.assertTrue(self.commit(self.a, "adopt_alias")["duplicate"])
        self.assertEqual("", self.preview(self.b)["detail"]["review_state"])
        self.assertFalse(self.b.root.exists())
        raw = self.read(self.a)
        validate_complete_journal(raw.encode())
        equivalent = content([json.loads(line) for line in raw.splitlines()], False)
        left = json.loads(peer_journal_commitments(raw, sha(raw)))
        right = json.loads(peer_journal_commitments(equivalent, sha(equivalent)))
        self.assertEqual(left["commitments"], right["commitments"])

    def test_alias_conflicts_and_redirects(self):
        for data in ({"alias": "coffee", "canonical": "other"},
                     {"alias": "caffeine", "canonical": "other"},
                     {"alias": "other", "canonical": "coffee"}):
            with self.subTest(data=data):
                self.a.journal_path.write_text(content([self.base]), encoding="utf-8")
                Journal(self.a.journal_path, FixedClock()).append("alias", data)
                self.assertFalse(self.preview(self.a)["detail"]["can_adopt_alias"])
                with self.assertRaises(ValueError):
                    self.commit(self.a, "adopt_alias")

    def test_superseded_alias_refused(self):
        self.remote_events.append(event(3, self.remote_events[-1]["id"], "alias",
                                        {"alias": "coffee", "canonical": "other"}))
        self.remote = content(self.remote_events)
        self.assertFalse(self.preview(self.a)["detail"]["can_adopt_alias"])

    def test_wrong_receipt_operation_or_anchor_refused(self):
        self.commit(self.a, "adopt_alias")
        events = [json.loads(line) for line in self.read(self.a).splitlines()]
        receipt = events[-1]["data"]["peer_review"]
        for field, value in (("local_commitment", "0" * 64),
                             ("common_commitment", "1" * 64),
                             ("verdict", "adopt_label")):
            with self.subTest(field=field):
                altered = dict(receipt, **{field: value})
                data = {"alias": "coffee", "canonical": "caffeine", "peer_review": altered}
                forged = event(2, self.base["id"], "alias", data)
                with self.assertRaises(KSError):
                    validate_complete_journal(content([self.base, forged]).encode())
