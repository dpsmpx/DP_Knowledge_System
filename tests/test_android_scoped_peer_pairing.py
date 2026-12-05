"""Device-local scoped pairing contract; no remote replay in this slice."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class ScopedPeerPairingTests(unittest.TestCase):
    def test_explicit_scoped_trust(self):
        peer = (JAVA / "KnowledgeScopedPeerIdentity.java").read_text()
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        prefs = (JAVA / "KnowledgeMigrationPreferences.java").read_text()
        self.assertIn("KnowledgeWorkspaceRoute.rootKey(root) +", peer)
        self.assertIn("KnowledgeWorkspaceRoute.Status.LEGACY_BOUND", peer)
        self.assertIn("requireCode(key, nonce, code)", peer)
        self.assertIn("expectedGrant.equals(store.getString(name, null))", peer)
        self.assertIn("UUID.randomUUID().toString()", peer)
        self.assertIn("KnowledgeScopedPeerIdentity.PREF", prefs)
        self.assertIn("KnowledgeScopedPeerIdentity.PREF.equals(base)", prefs)
        self.assertIn("KnowledgeScopedPeerIdentity.pair(", hub)
        self.assertIn("KnowledgeScopedPeerIdentity.revoke(", hub)
        self.assertIn("KnowledgeWorkspaceOperations.isSelectionCurrent(selection)", hub)
        self.assertNotIn("PythonBridge", peer)
        rules = ET.parse(ROOT / "res/xml/full_backup_rules.xml").getroot()
        self.assertTrue(any(x.get("path") == "dpks_scoped_peers_v1.xml" for x in rules.findall("exclude")))
        for locale in ("values", "values-ru"):
            names = {x.get("name") for x in ET.parse(ROOT / "res" / locale / "knowledge_daily_restore_strings.xml").getroot()}
            self.assertTrue({"knowledge_peer_title", "knowledge_peer_pair_warning",
                             "knowledge_peer_revoke_confirm"} <= names)
