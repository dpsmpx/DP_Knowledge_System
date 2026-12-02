"""Live source revisions must not depend on rebuilding the SQLite index."""
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from ksys.core.clock import FixedClock
from ksys.store.kb import KnowledgeBase
from ksys.store.workspace import Workspace
from ksys.export.canonical import export_jsonl, export_turtle, export_obsidian, stale
from ksys.export.freshness import source_freshness


class ExportFreshnessTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.vault = self.root / "vault"
        self.vault.mkdir()
        self.note = self.vault / "a.md"
        self.note.write_bytes(b"original")
        ws = Workspace(self.root / "workspace")
        ws.init(str(self.vault))
        self.kb = KnowledgeBase(ws, FixedClock(), use_cache=False)
        self.prov = {"source_type": "vault_note", "document": "a.md",
                     "document_sha": hashlib.sha256(b"original").hexdigest()}
        node = self.kb.preview("Кофе полезен.").options[0]["nodes"]
        self.kb.accept(node, provenance=self.prov)
        self.rid = node[0].id

    def test_provenance_report_marks_live_revision_without_reindex(self):
        from ksys.export.reports import Reporter
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        self.assertIn("source_freshness=current", reporter.provenance_report())
        head = self.kb.state.head
        self.note.write_bytes(b"changed")
        self.assertIn("source_freshness=stale", reporter.provenance_report())
        self.note.unlink()
        self.assertIn("source_freshness=missing", reporter.provenance_report())
        self.assertEqual(head, self.kb.state.head)

    def test_edit_and_delete_without_index_rebuild(self):
        target = self.root / "export"
        m = export_jsonl(self.kb, target)
        self.assertEqual("current", m["source_freshness"]["records"][self.rid]["status"])
        self.assertFalse(stale(self.kb, target / "manifest.json")["stale"])
        original_head = self.kb.state.head
        self.note.write_bytes(b"modified")
        result = stale(self.kb, target / "manifest.json")
        self.assertTrue(result["stale"])
        self.assertTrue(result["source_snapshot_changed"])
        self.assertFalse(result["commit_changed"])
        self.assertEqual([], result["added_basis"])
        self.assertTrue(result["sources_need_review"])
        export_jsonl(self.kb, target)
        record = json.loads((target / "records.jsonl").read_text().splitlines()[0])
        self.assertEqual("stale", record["source_freshness"])
        self.note.unlink()
        self.assertEqual("missing", source_freshness(self.kb)["records"][self.rid]["status"])
        self.assertEqual(original_head, self.kb.state.head)

    def test_provenance_only_decision_invalidates_export(self):
        target = self.root / "export"
        export_jsonl(self.kb, target)
        self.kb.accept([self.kb.state.records[self.rid].node], provenance=self.prov)
        result = stale(self.kb, target / "manifest.json")
        self.assertTrue(result["stale"])
        self.assertTrue(result["commit_changed"])
        self.assertEqual([], result["added_basis"])

    def test_missing_vault_and_traversal_not_current(self):
        self.kb.ws.config_path.write_text("{}")
        self.assertEqual("unverified", source_freshness(self.kb)["records"][self.rid]["status"])
        self.assertEqual("current", source_freshness(self.kb, self.vault)["records"][self.rid]["status"])
        bad = dict(self.prov, document="../outside.md")
        self.kb.accept([self.kb.state.records[self.rid].node], provenance=bad)
        self.assertEqual("unverified", source_freshness(self.kb, self.vault)["records"][self.rid]["status"])

    def test_all_export_formats_mark_changed_revision(self):
        self.note.write_bytes(b"modified")
        ttl = self.root / "ttl"
        obsidian = self.root / "obsidian"
        m = export_turtle(self.kb, ttl)
        self.assertIn('ks:sourceFreshness "stale"', (ttl / "knowledge.ttl").read_text())
        self.assertTrue(m["source_freshness"]["needs_review"])
        m = export_obsidian(self.kb, obsidian)
        self.assertTrue(any("source_freshness: stale" in (obsidian / name).read_text()
                            for name in m["files"]))
