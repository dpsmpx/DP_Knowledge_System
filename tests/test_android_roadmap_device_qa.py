"""The R8 synthetic checks are reachable from the existing unified QA route."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"

class RoadmapDeviceQaTests(unittest.TestCase):
    def test_unified_route_and_sandbox_contract(self):
        source = (JAVA / "KnowledgeDeviceQaRunner.java").read_text()
        block = source.split("if (unified) {\n                    runEditorChecks();", 1)[1].split(
            "} else if (!stress)", 1)[0]
        for code, method in (("POLICY-34", "checkSyntheticRegisteredPolicy"),
                             ("MIGRATE-V2-R6", "checkSyntheticScopedPortableFiles"),
                             ("E5-RANK-M7", "checkSyntheticE5Ranking"),
                             ("BOOK-READ-R7", "checkSyntheticSequentialReader"),
                             ("PEER-REVIEW-R8", "checkSyntheticPeerReview"),
                             ("PEER-SCOPE-R8", "checkSyntheticPeerScope"),
                             ("BACKUP-V2-R8", "checkSyntheticPortableCipher")):
            self.assertIn(f'step("{code}", this::{method})', block)
        self.assertIn('report.add("SKIP", "ROADMAP-UI-R8"', block)
        self.assertIn('report.add("SKIP", "PEER-DEVICE-R8"', block)
        self.assertIn("KnowledgePythonBridge.recordPeerReview(", source)
        self.assertIn("KnowledgeScopedPeerHighWater.recordAncestors(", source)
        self.assertIn("KnowledgePortableCipher.decryptToVerifiedStaging(", source)
        self.assertIn("PEER_STALE_SOURCE_ACCEPTED", source)
        self.assertIn("PEER_DUPLICATE_WRITE", source)
        for method in ("checkSyntheticRegisteredPolicy", "checkSyntheticScopedPortableFiles",
                       "checkSyntheticSequentialReader", "checkSyntheticPeerReview",
                       "checkSyntheticPortableCipher"):
            check = source.split("private String " + method + "()", 1)[1].split("\n    }", 1)[0]
            self.assertIn('new File(context.getCacheDir(), "dpks-device-qa-"', check)
            self.assertIn("removeSandbox(sandbox)", check)
            self.assertNotIn("actualIndex", check)
            self.assertNotIn("context.getNoBackupFilesDir()", check)
        self.assertIn("KnowledgePortableRestoreFiles.installPlanned(", source)
        self.assertIn("access, guard, null", source)
        self.assertIn("KnowledgePythonBridge.recordRegisteredPolicyBatch(", source)
        self.assertIn("KnowledgeBookNoteLink.findVerifiedPassage(text, reference)", source)
        metrics = source.split("private String checkSyntheticE5Ranking()", 1)[1].split("\n    }", 1)[0]
        self.assertIn("new float[]{1, 0}", metrics)
        self.assertNotIn("KnowledgeE5LocalClient", metrics)
        self.assertNotIn("modelPackages", metrics)
