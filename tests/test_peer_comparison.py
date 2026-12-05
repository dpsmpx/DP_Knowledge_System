"""Synthetic read-only peer history comparison, with real canonical commitments."""
import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "third_party/markor/app/src/main/python"))
from ksys_android_bridge import peer_journal_compare
from ksys.store.journal import entry_id
from ksys.store.workspace import Workspace


def event(seq, prev, op="label", data=None):
    data = data if data is not None else {"key": "x", "label": "synthetic"}
    value = dict(seq=seq, prev=prev, ts="2026-01-01T00:00:00Z", actor="user",
                 op=op, data=data, note=None)
    value["id"] = entry_id(prev, seq, value["ts"], value["actor"], op, data, None)
    return value


def content(events, compact=True):
    return "".join(json.dumps(e, sort_keys=compact, separators=(",", ":") if compact else None)
                   + "\n" for e in events)


def sha(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


class PeerComparisonTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.workspace = Path(self.temp.name) / "scope"
        self.path = Workspace(self.workspace).journal_path
        self.a = event(1, None)
        self.b = event(2, self.a["id"], data={"key": "same", "label": "local"})
        self.c = event(2, self.a["id"], data={"key": "same", "label": "remote"})

    def compare(self, local, remote, **kwargs):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.path.write_text(local, encoding="utf-8")
        before = self.path.read_bytes()
        result = json.loads(peer_journal_compare(str(self.workspace), remote, sha(remote), **kwargs))
        self.assertEqual(before, self.path.read_bytes())
        return result

    def test_relations_and_overlap(self):
        for local, remote, relation, common in [
            ([self.a], [self.a], "identical", 1),
            ([self.a], [self.a, self.c], "local_prefix", 1),
            ([self.a, self.b], [self.a], "remote_prefix", 1),
            ([self.a, self.b], [self.a, self.c], "diverged", 1),
            ([self.a], [event(1, None, data={"key": "other", "label": "fork"})], "unrelated", 0),
        ]:
            with self.subTest(relation=relation):
                result = self.compare(content(local), content(remote, False))
                self.assertEqual(relation, result["relation"])
                self.assertEqual(common, result["common_events"])
                self.assertFalse(result["automatic_merge"])
                self.assertNotIn("detail", result)
        result = self.compare(content([self.a, self.b]), content([self.a, self.c]))
        self.assertEqual(1, result["possible_conflict_events"])
        self.assertTrue(result["events"][0]["possible_conflict"])
        self.assertNotIn("data", result["events"][0])

    def test_empty_scope_no_creation_and_stale_detail(self):
        remote = content([self.a, self.c])
        empty = json.loads(peer_journal_compare(str(self.workspace), remote, sha(remote)))
        self.assertEqual("local_prefix", empty["relation"])
        self.assertFalse(self.workspace.exists())
        local = content([self.a, self.b])
        preview = self.compare(local, remote)
        detail = self.compare(local, remote, local_sha=preview["local_sha256"], detail_seq=2)
        self.assertIn("remote", detail["detail"]["event_json"])
        with self.assertRaises(ValueError):
            self.compare(local, remote, local_sha=preview["local_sha256"], detail_seq=1)
        with self.assertRaises(ValueError):
            self.compare(content([self.a]), remote, local_sha=preview["local_sha256"], detail_seq=2)

    def test_pagination_and_unknown_operations(self):
        events = [self.a]
        for seq in range(2, 44):
            events.append(event(seq, events[-1]["id"], "defer", {"reason": "synthetic"}))
        remote = content(events)
        result = self.compare(content([self.a]), remote)
        self.assertEqual(40, len(result["events"]))
        self.assertTrue(result["has_more"])
        self.assertTrue(result["has_unclassified_operations"])
        self.assertEqual(42, result["possible_conflict_events"])
        page = self.compare(content([self.a]), remote, local_sha=result["local_sha256"], offset=40)
        self.assertEqual(2, len(page["events"]))
        self.assertFalse(page["has_more"])

    def test_android_route(self):
        java = ROOT / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"
        inbox = (java / "KnowledgeScopedPeerInbox.java").read_text()
        hub = (java / "KnowledgeHubActivity.java").read_text()
        self.assertIn("return readAuthenticated(context, root, scope, name, access", inbox)
        self.assertIn("KnowledgePythonBridge.peerJournalCompare(", inbox)
        self.assertIn("remoteSha.equals(preview.sha)", inbox)
        self.assertIn("reviewPeerBranch(root, scope, record, localSha, remoteSha", hub)
        self.assertNotIn("journalRestoreCommit", inbox)
