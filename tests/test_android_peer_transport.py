"""Static boundary of the read-only, scoped signed journal exchange."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
JAVA = ROOT / "java/net/gsantner/markor/knowledge"

class PeerTransportTests(unittest.TestCase):
    def test_scoped_signed_exchange_is_read_only(self):
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        transport = (JAVA / "KnowledgePeerTransport.java").read_text()
        identity = (JAVA / "KnowledgeScopedPeerIdentity.java").read_text()
        archive = (JAVA / "KnowledgePortableArchive.java").read_text()
        self.assertIn("KnowledgePeerTransport.export(", hub)
        self.assertIn("KnowledgePeerTransport.inspect(", hub)
        self.assertIn("startPeerTransferIfReady()", hub)
        self.assertIn("KnowledgePortableExportDestination.writeAndVerify(", hub)
        self.assertIn("KnowledgePythonBridge.journalExportInfo(", transport)
        self.assertIn("KnowledgePythonBridge.portableJournalValidate(", transport)
        self.assertIn("KnowledgeScopedPeerIdentity.requireTrusted(", transport)
        self.assertIn("trustKey(scope, fingerprint)", identity)
        self.assertIn("DPKS-PEER-SNAPSHOT-V1", transport)
        self.assertIn("zip.size() != 3", archive)
        self.assertIn("peerManifest(", archive)
        self.assertNotIn("journalRestoreCommit", transport)
        self.assertNotIn("journalRestorePreview", transport)
        for locale in ("values", "values-ru"):
            names = {x.get("name") for x in ET.parse(ROOT / "res" / locale / "knowledge_daily_restore_strings.xml").getroot()}
            self.assertTrue({"knowledge_peer_export", "knowledge_peer_import",
                             "knowledge_peer_preview"} <= names)
