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
