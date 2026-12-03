"""Portable source revision preflight uses authenticated hashes, never journal paths."""
import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "third_party/markor/app/src/main/python"))
from ksys_android_bridge import portable_journal_source_preflight
from ksys.core.clock import FixedClock
from ksys.store.journal import Journal
from ksys.store.kb import KnowledgeBase
from ksys.store.workspace import Workspace


class PortableSourcePreflightTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        ws = Workspace(self.root / "source")
        ws.init()
        kb = KnowledgeBase(ws, FixedClock(), use_cache=False)
        kb.accept_text("Кофе полезен.")
        self.journal = Journal(ws.journal_path, FixedClock())
        self.sha = hashlib.sha256(b"synthetic note").hexdigest()
        self.other = hashlib.sha256(b"changed note").hexdigest()

    def source(self, path, sha=None):
        return {"path": path, "source_sha256": self.sha if sha is None else sha}

    def report(self, manifest):
        raw = self.journal.path.read_bytes()
        result = portable_journal_source_preflight(raw.decode(), hashlib.sha256(raw).hexdigest(),
                                                  json.dumps(manifest))
        self.assertEqual(raw, self.journal.path.read_bytes())
        return json.loads(result)

    def test_historical_review_seals_and_no_path_access(self):
        event = self.journal.append("source_link", {"sources": [
            self.source("a.md"), self.source("b.md")], "paths": ["a.md", "b.md"]})
        self.journal.append("source_unlink", {"paths": ["a.md", "b.md"], "decision_id": event.id})
        self.journal.append("source_assess", {"source": self.source("missing.md")})
        self.journal.append("version_review", {"sources": [
            self.source("../outside.md"), self.source("bad.md", "not-a-hash")]})
        self.journal.append("alias", {"alias": "a", "canonical": "b",
                                      "evidence": [self.source("a.md")]})
        manifest = [{"path": "a.md", "sha256": self.sha},
                    {"path": "b.md", "sha256": self.other}]
        raw = self.journal.path.read_bytes()
        with patch("pathlib.Path.open", side_effect=AssertionError("Unexpected file read")):
            report = json.loads(portable_journal_source_preflight(
                raw.decode(), hashlib.sha256(raw).hexdigest(), json.dumps(manifest)))
        self.assertEqual((2, 1, 1, 2, 1), tuple(report[k] for k in
                         ("matching", "changed", "missing", "unverified", "non_vault")))
        self.assertEqual("dpksys.portable_sources.v1", report["protocol"])
        self.assertNotIn("source_protocol", report)
        self.assertEqual(7, report["source_references"])
        self.assertNotIn("a.md", json.dumps(report))
        self.assertEqual(raw, self.journal.path.read_bytes())

    def test_vault_provenance_and_merged_sources(self):
        kb = KnowledgeBase(Workspace(self.root / "source"), FixedClock(), use_cache=False)
        node = next(iter(kb.state.records.values())).node
        kb.accept([node], provenance={"source_type": "vault_note", "document": "a.md",
                    "document_sha": self.sha, "merged_sources": [
                    {"source_type": "vault_note", "document": "b.md", "document_sha": self.sha},
                    {"source_type": "human_input"}]})
        report = self.report([{"path": "a.md", "sha256": self.sha}])
        self.assertEqual(1, report["matching"])
        self.assertEqual(1, report["missing"])
        self.assertEqual(2, report["non_vault"])

    def test_duplicate_unsafe_and_invalid_manifest_rejected(self):
        good = {"path": "a.md", "sha256": self.sha}
        for manifest in ([good, good], [{"path": "../a", "sha256": self.sha}],
                         [{"path": "/a", "sha256": self.sha}],
                         [{"path": "a.md", "sha256": "bad"}]):
            with self.subTest(manifest=manifest), self.assertRaises(ValueError):
                self.report(manifest)

    def test_exact_hash_and_complete_chain_required(self):
        raw = self.journal.path.read_bytes()
        with self.assertRaises(ValueError):
            portable_journal_source_preflight(raw.decode(), self.other, "[]")
        bad = raw + b'{"partial":'
        with self.assertRaises(ValueError):
            portable_journal_source_preflight(bad.decode(), hashlib.sha256(bad).hexdigest(), "[]")

    def test_missing_is_not_relocated_by_equal_hash(self):
        self.journal.append("source_assess", {"source": self.source("old.md")})
        report = self.report([{"path": "new.md", "sha256": self.sha}])
        self.assertEqual(0, report["matching"])
        self.assertEqual(1, report["missing"])


if __name__ == "__main__":
    unittest.main()
