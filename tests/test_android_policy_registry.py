"""Android registry transport contract (no device or private notes)."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "third_party/markor/app/src/main/python"))
from ksys_android_bridge import (policy_registry_list, preview_policy_grant,
                                 record_policy_grant, preview_policy_revoke,
                                 record_policy_revoke, preview_registered_policy_batch,
                                 record_registered_policy_batch)
from ksys.store.workspace import Workspace
from ksys.store.kb import KnowledgeBase
from ksys.core.clock import FixedClock


class AndroidPolicyRegistryTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.ws = Workspace(root / "private")
        self.vault = root / "notes"
        (self.vault / "approved").mkdir(parents=True)
        self.policy = {"version": 1, "id": "test", "revision": 1, "enabled": True,
                       "scope": "approved", "predicates": ["causes"], "max_batch": 2}

    def preview(self, prior=None):
        return json.loads(preview_policy_grant(str(self.ws.root), str(self.vault),
                                               json.dumps(self.policy), prior))

    def grant(self, preview, prior=None, confirmed=True):
        return json.loads(record_policy_grant(str(self.ws.root), str(self.vault),
                                              json.dumps(self.policy), prior,
                                              preview["preview_sha256"], confirmed))

    def test_mobile_grant_revision_revoke_and_no_implicit_writes(self):
        self.assertEqual([], json.loads(policy_registry_list(str(self.ws.root)))["policies"])
        first = self.preview()
        self.assertFalse(self.ws.root.exists())
        with self.assertRaises(ValueError):
            self.grant(first, confirmed=False)
        self.assertFalse(self.ws.root.exists())
        grant = self.grant(first)["journal_id"]
        with self.assertRaises(ValueError):
            self.preview()
        revoke = json.loads(preview_policy_revoke(str(self.ws.root), "test", grant))
        self.policy["revision"] = 2
        second = self.preview(grant)
        new_grant = self.grant(second, grant)["journal_id"]
        with self.assertRaises(ValueError):
            record_policy_revoke(str(self.ws.root), "test", grant,
                                 revoke["preview_sha256"], True)
        with self.assertRaises(ValueError):
            preview_policy_revoke(str(self.ws.root), "test", grant)
        current = json.loads(preview_policy_revoke(str(self.ws.root), "test", new_grant))
        record_policy_revoke(str(self.ws.root), "test", new_grant,
                             current["preview_sha256"], True)
        listed = json.loads(policy_registry_list(str(self.ws.root)))["policies"]
        self.assertEqual(1, len(listed))
        self.assertIsNotNone(listed[0]["revoked_by"])
        kb = KnowledgeBase(self.ws, FixedClock(), use_cache=False)
        self.assertEqual([], kb.journal.verify())
        self.assertEqual({}, kb.state.records)
        self.assertEqual(["policy_grant", "policy_grant", "policy_revoke"],
                         [e.op for e in kb.journal.entries()])

    def test_preview_hash_rejects_changed_fields(self):
        first = self.preview()
        self.policy["max_batch"] = 3
        with self.assertRaises(ValueError):
            self.grant(first)
        self.assertFalse(self.ws.root.exists())

    def test_registered_batch_transport_preview_rejection_and_commit(self):
        import hashlib
        from ksys.source.markdown import parse_document
        grant = self.grant(self.preview())["journal_id"]
        selections = []
        for path, text in (("approved/a.md", "Стресс приводит к бессоннице.\n"),
                           ("approved/b.md", "Кофе вызывает усталость.\n")):
            (self.vault / path).write_text(text, encoding="utf-8")
            selections.append({"path": path, "sha256": hashlib.sha256(text.encode()).hexdigest(),
                               "fragment_id": parse_document(path, text).fragments[0].id})
        request = {"policy_id": "test", "selections": selections}
        args = (str(self.ws.root), str(self.vault), json.dumps(request), grant)
        before = self.ws.journal_path.read_bytes()
        preview = json.loads(preview_registered_policy_batch(*args))
        self.assertEqual("eligible", preview["status"])
        self.assertEqual(grant, preview["grant_id"])
        self.assertEqual(before, self.ws.journal_path.read_bytes())
        with self.assertRaises(ValueError):
            record_registered_policy_batch(*args, preview["preview_sha256"], False)
        bad = json.loads(json.dumps(request))
        bad["selections"][1]["sha256"] = "0" * 64
        refused = json.loads(preview_registered_policy_batch(
            args[0], args[1], json.dumps(bad), grant))
        self.assertEqual("rejected", refused["status"])
        self.assertEqual([True, False], [row["eligible"] for row in refused["items"]])
        self.assertNotIn("preview_sha256", refused)
        self.assertEqual(before, self.ws.journal_path.read_bytes())
        saved = json.loads(record_registered_policy_batch(*args, preview["preview_sha256"], True))
        self.assertEqual(2, saved["count"])
        self.assertEqual(grant, saved["grant_id"])
        kb = KnowledgeBase(self.ws, FixedClock(), use_cache=False)
        self.assertEqual(["policy_grant", "batch_accept"], [e.op for e in kb.journal.entries()])
        self.assertEqual(2, len(kb.state.claims()))
        self.assertEqual([], kb.state.authoritative())
        for record in kb.state.claims():
            self.assertEqual(grant, record.provenance[0]["review_policy"]["grant_id"])

    def test_registered_batch_refuses_revoked_and_revised_grant(self):
        grant = self.grant(self.preview())["journal_id"]
        args = (str(self.ws.root), str(self.vault),
                json.dumps({"policy_id": "test", "selections": []}), grant)
        self.policy["revision"] = 2
        new_grant = self.grant(self.preview(grant), grant)["journal_id"]
        with self.assertRaises(ValueError):
            preview_registered_policy_batch(*args)
        revoke = json.loads(preview_policy_revoke(args[0], "test", new_grant))
        record_policy_revoke(args[0], "test", new_grant, revoke["preview_sha256"], True)
        with self.assertRaises(ValueError):
            preview_registered_policy_batch(args[0], args[1], args[2], new_grant)

    def test_android_route_and_bilingual_resources(self):
        import xml.etree.ElementTree as ET
        src = ROOT / "third_party/markor/app/src/main"
        layout = (src / "res/layout/knowledge__activity.xml").read_text()
        self.assertIn("@+id/knowledge_decision_tools", layout)
        menu = (src / "res/menu/knowledge_decision_tools.xml").read_text()
        self.assertIn("@+id/knowledge_policy_registry", menu)
        self.assertNotIn("@+id/knowledge_policy_registry", layout)
        java = src / "java/net/gsantner/markor/knowledge"
        hub = (java / "KnowledgeHubActivity.java").read_text()
        dialog = (java / "KnowledgePolicyRegistryDialog.java").read_text()
        self.assertIn("new KnowledgePolicyRegistryDialog", hub)
        self.assertIn("activity.policyDialogAvailable(notebook)", dialog)
        import re
        required = set(re.findall(r"R\.string\.(knowledge_policy_\w+)", dialog))
        for folder in ("values", "values-ru"):
            names = {element.get("name") for element in
                     ET.parse(src / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue(required <= names)

    def test_registered_batch_route_and_mutation_boundary(self):
        src = ROOT / "third_party/markor/app/src/main"
        java = src / "java/net/gsantner/markor/knowledge"
        hub = (java / "KnowledgeHubActivity.java").read_text()
        dialog = (java / "KnowledgeRegisteredBatchDialog.java").read_text()
        bridge = (java / "KnowledgePythonBridge.java").read_text()
        self.assertIn("new KnowledgeRegisteredBatchDialog", hub)
        self.assertIn("previewReviewedBatch(candidates, selected, chosenRoles", hub)
        self.assertIn("KnowledgeBookReviewGuard.verifyForReview(this, path, source.text)", hub)
        self.assertIn("session.runWorkspace(", dialog)
        self.assertIn("recordRegisteredPolicyBatch(", dialog)
        self.assertIn("previewRegisteredPolicyBatch(", dialog)
        self.assertIn('if ("rejected".equals(report.optString("status")))', dialog)
        self.assertIn('"record_registered_policy_batch"', bridge)
        self.assertIn('method.startsWith("record_")', bridge)
        import re
        import xml.etree.ElementTree as ET
        required = set(re.findall(r"R\.string\.(knowledge_policy_batch_\w+)", dialog + hub))
        for folder in ("values", "values-ru"):
            names = {element.get("name") for element in
                     ET.parse(src / "res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue(required <= names)
