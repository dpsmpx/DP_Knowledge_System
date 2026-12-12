"""Scope and persistence boundaries for incoming peer branches."""
from pathlib import Path
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class ScopedPeerInboxTests(unittest.TestCase):
    def test_receive_reopens_and_protects_history(self):
        inbox = (JAVA / "KnowledgeScopedPeerInbox.java").read_text()
        ledger = (JAVA / "KnowledgeScopedPeerHighWater.java").read_text()
        transport = (JAVA / "KnowledgePeerTransport.java").read_text()
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        self.assertIn("return retain ? KnowledgeScopedPeerInbox.save", transport)
        self.assertIn("KnowledgePeerTransport.validatePayload(", inbox)
        self.assertIn("KnowledgePythonBridge.peerJournalCommitments(", inbox)
        self.assertLess(inbox.index("KnowledgeScopedPeerHighWater.observe("), inbox.index("Os.link("))
        self.assertIn("cipher.updateAAD(aad(scope, name))", inbox)
        self.assertIn("updated.contains(ids[ids.length - 1])", ledger)
        self.assertIn("scope + \":\" + fingerprint", ledger)
        self.assertIn("hasKey != file.isFile()", ledger)
        self.assertNotIn("KnowledgeScopedPeerHighWater", inbox.split("static void delete(", 1)[1])
        self.assertIn("knowledge_peer_receive_warning", hub)
        self.assertIn("KnowledgeScopedPeerInbox.delete(", hub)
        self.assertIn("derived.add(KnowledgeScopedPeerInbox.DIRECTORY)", (JAVA / "KnowledgeMigrationInventory.java").read_text())
        self.assertIn("inTree(relative, KnowledgeScopedPeerInbox.DIRECTORY)", (JAVA / "KnowledgeWorkspaceMigrationGuard.java").read_text())

    def test_full_history_commitments_are_canonical_and_prefix_stable(self):
        import hashlib
        import json
        import sys
        sys.path.insert(0, str(JAVA.parents[4] / "python"))
        from ksys_android_bridge import peer_journal_commitments
        from ksys.store.journal import entry_id

        def event(seq, prev, reason):
            value = dict(seq=seq, prev=prev, ts="2026-01-01T00:00:00Z",
                         actor="user", op="defer", data={"reason": reason}, note=None)
            value["id"] = entry_id(prev, seq, value["ts"], value["actor"],
                                   value["op"], value["data"], value["note"])
            return value

        a = event(1, None, "synthetic")
        b = event(2, a["id"], "second")
        def commitments(events, compact):
            content = "".join(json.dumps(e, sort_keys=compact, separators=(",", ":") if compact else None)
                              + "\n" for e in events)
            return json.loads(peer_journal_commitments(content, hashlib.sha256(content.encode()).hexdigest()))["commitments"]
        prefix = commitments([a], True)
        full = commitments([a, b], True)
        self.assertEqual(full[:1], prefix)
        self.assertEqual(full, commitments([a, b], False))
        self.assertEqual(64, len(full[-1]))
        self.assertNotEqual(full[-1], commitments([a, event(2, a["id"], "fork")], True)[-1])
