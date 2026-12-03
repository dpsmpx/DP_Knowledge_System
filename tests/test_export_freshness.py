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

    def test_query_checks_live_source_without_changing_verdict(self):
        from ksys.query.answers import Answerer
        node = self.kb.state.records[self.rid].node
        from ksys.ir.terms import Literal
        lit = Literal(node.assertion.atom, node.assertion.negated)
        answerer = Answerer(self.kb)
        head = self.kb.state.head
        result = answerer.ask_literals("test", [lit])
        self.assertEqual("PROVEN", result.status)
        self.assertEqual("current", result.evidence[0]["source_freshness"])
        self.note.write_bytes(b"modified")
        result = answerer.ask_literals("test", [lit])
        self.assertEqual("PROVEN", result.status)
        self.assertEqual("stale", result.evidence[0]["source_freshness_by_record"][self.rid])
        self.assertTrue(any("Актуальность" in note for note in result.notes))
        self.note.unlink()
        result = answerer.ask_literals("test", [lit.complement()])
        self.assertEqual("DISPROVEN", result.status)
        self.assertEqual("missing", result.contradictions[0]["source_freshness"])
        self.assertEqual(head, self.kb.state.head)

    def test_wh_query_marks_evidence_and_keeps_binding(self):
        from ksys.query.answers import Answerer
        from ksys.ir.terms import Atom, Literal, Var
        node = self.kb.state.records[self.rid].node
        atom = node.assertion.atom
        lit = Literal(Atom(atom.predicate, (Var("WHO"),) + atom.args[1:]), node.assertion.negated)
        answerer = Answerer(self.kb)
        before = answerer.ask_literals("who", [lit])
        self.assertEqual("PROVEN", before.status)
        self.assertEqual("current", before.bindings[0]["evidence_freshness"][0]["source_freshness"])
        self.note.write_bytes(b"edited")
        after = answerer.ask_literals("who", [lit])
        self.assertEqual(before.answer, after.answer)
        self.assertEqual(before.bindings[0]["binding"], after.bindings[0]["binding"])
        self.assertEqual("stale", after.bindings[0]["evidence_freshness"][0]["source_freshness"])
        self.assertTrue(any("Актуальность" in note for note in after.notes))

    def test_trace_and_explain_check_fact_and_rule_revisions(self):
        from ksys.dialogue.session import Dialogue
        from ksys.ir.ksf import parse_one
        from ksys.semantics.normalize import ksf_symbol
        fact = parse_one("f(a).", ksf_symbol)
        rule = parse_one("g(X) :- f(X).", ksf_symbol)
        self.kb.accept([fact], provenance=self.prov)
        rule_file = self.vault / "rule.md"
        rule_file.write_bytes(b"rule")
        self.kb.accept([rule], provenance=dict(self.prov, document="rule.md",
                                               document_sha=hashlib.sha256(b"rule").hexdigest()))
        conclusion = parse_one("g(a).", ksf_symbol).assertion.id
        dialogue = Dialogue(self.kb)
        before = dialogue.handle("Почему " + conclusion + "?")
        self.assertEqual("PROVEN", before.status)
        self.assertEqual({fact.id: "current", rule.id: "current"},
                         before.sections["source_freshness"]["records"])
        head = self.kb.state.head
        rule_file.write_bytes(b"modified")
        self.note.unlink()
        after = dialogue.handle("Откуда взялся этот вывод?")
        self.assertEqual("TRACED", after.status)
        report = after.sections["source_freshness"]
        self.assertEqual({fact.id: "missing", rule.id: "stale"}, report["records"])
        self.assertTrue(report["needs_review"])
        self.assertFalse(report["trace_truncated"])
        self.assertEqual(head, self.kb.state.head)

    def test_bounded_trace_does_not_claim_complete_freshness(self):
        from ksys.provenance.proof import trace_sources, trace_freshness
        aid = self.kb.state.records[self.rid].node.assertion.id
        trace = trace_sources(self.kb.auth, self.kb.state, aid, limit=0, include_coverage=True)
        report = trace_freshness(self.kb, trace)
        self.assertTrue(report["trace_truncated"])
        self.assertTrue(report["needs_review"])
        self.assertEqual({}, report["records"])

    def test_freshness_includes_alternatives_of_directly_accepted_fact(self):
        from ksys.dialogue.session import Dialogue
        from ksys.ir.ksf import parse_one
        from ksys.provenance.proof import trace_sources, trace_freshness
        from ksys.semantics.normalize import ksf_symbol
        fact = parse_one("f(a).", ksf_symbol)
        other = parse_one("g(a).", ksf_symbol)
        rule = parse_one("f(X) :- g(X).", ksf_symbol)
        reverse = parse_one("g(X) :- f(X).", ksf_symbol)
        alternative = self.vault / "alternative.md"
        alternative.write_bytes(b"alternative")
        self.kb.accept([fact], provenance=self.prov)
        self.kb.accept([other], provenance=dict(self.prov, document="alternative.md",
                                                document_sha=hashlib.sha256(b"alternative").hexdigest()))
        self.kb.accept([rule, reverse], provenance=self.prov)
        aid = fact.assertion.id
        self.assertTrue(self.kb.auth.justifications(aid))
        terminal = trace_sources(self.kb.auth, self.kb.state, aid)
        self.assertEqual([fact.id], terminal["base_facts"])
        self.assertEqual([], terminal["rules"])
        dialogue = Dialogue(self.kb)
        before = dialogue.handle("Почему " + aid + "?")
        self.assertEqual("PROVEN", before.status)
        report = before.sections["source_freshness"]
        self.assertEqual("reachable_bases_and_rules", report["scope"])
        self.assertEqual({rid: "current" for rid in (fact.id, other.id, rule.id, reverse.id)},
                         report["records"])
        self.assertFalse(report["trace_truncated"])
        head = self.kb.state.head
        alternative.write_bytes(b"edited")
        after = dialogue.handle("Откуда взялся этот вывод?")
        self.assertEqual("TRACED", after.status)
        self.assertEqual(terminal, after.sections["trace"])
        report = after.sections["source_freshness"]
        self.assertEqual("stale", report["records"][other.id])
        self.assertEqual("current", report["records"][fact.id])
        self.assertTrue(report["needs_review"])
        self.assertEqual(head, self.kb.state.head)
        limited = trace_sources(self.kb.auth, self.kb.state, aid, limit=1,
                                include_coverage=True, include_base_alternatives=True)
        self.assertTrue(trace_freshness(self.kb, limited)["trace_truncated"])

    def test_scoped_freshness_only_reads_selected_records(self):
        from unittest.mock import patch
        other = self.vault / "other.md"
        other.write_bytes(b"other")
        node = self.kb.preview("Чай полезен.").options[0]["nodes"]
        self.kb.accept(node, provenance=dict(self.prov, document="other.md",
                                              document_sha=hashlib.sha256(b"other").hexdigest()))
        original_open = Path.open
        opened = []
        def observe(path, *args, **kwargs):
            if path.suffix == ".md":
                opened.append(path)
            return original_open(path, *args, **kwargs)
        with patch.object(Path, "open", observe):
            report = source_freshness(self.kb, record_ids=[self.rid, self.rid])
        self.assertEqual({self.rid}, set(report["records"]))
        self.assertEqual([self.note], opened)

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

    def test_live_span_is_independent_of_document_revision(self):
        from ksys.core.ids import digest, nfc
        from ksys.export.reports import Reporter
        text = "Заголовок\nКофе полезен.\n"
        quote = "Кофе полезен."
        start = text.index(quote)
        raw = text.encode("utf-8")
        self.note.write_bytes(raw)
        provenance = dict(self.prov, document_sha=hashlib.sha256(raw).hexdigest(),
                          span=[start, start + len(quote)], text=quote,
                          text_hash=digest(nfc(quote).strip()))
        self.kb.accept([self.kb.state.records[self.rid].node], provenance=provenance)
        head = self.kb.state.head
        def status():
            return source_freshness(self.kb, include_spans=True)["records"][self.rid]["sources"][-1]
        self.assertEqual("same_span", status()["span_status"])
        self.assertEqual("current", status()["status"])
        self.note.write_bytes((text + "Дополнение.").encode("utf-8"))
        self.assertEqual("stale", status()["status"])
        self.assertEqual("same_span", status()["span_status"])
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        self.assertIn("same_span", reporter.provenance_report())
        self.note.write_bytes(("X" + text).encode("utf-8"))
        self.assertEqual("different_span", status()["span_status"])
        self.assertEqual("unique_elsewhere", status()["location_status"])
        self.assertEqual([start + 1, start + 1 + len(quote)], status()["candidate_span"])
        self.assertIn("unique_elsewhere", reporter.provenance_report())
        self.note.write_bytes((text + quote).encode("utf-8"))
        self.assertEqual("same_span", status()["span_status"])
        self.assertEqual("ambiguous", status()["location_status"])
        self.assertIsNone(status()["candidate_span"])
        self.note.write_bytes(b"no citation")
        self.assertEqual("absent", status()["location_status"])
        self.note.write_bytes(b"\xff")
        self.assertEqual("unverified", status()["span_status"])
        self.note.unlink()
        self.assertEqual("unverified", status()["span_status"])
        self.assertEqual(head, self.kb.state.head)

    def test_span_validation_rejects_bad_coordinates_and_hash(self):
        from ksys.core.ids import digest
        from ksys.export.freshness import _span_status
        source = {"span": [0, 3], "text": "abc", "text_hash": digest("abc")}
        self.assertEqual("same_span", _span_status("abc abc", source))
        self.assertEqual("different_span", _span_status("xyz abc", source))
        for bad in ([-1, 2], [False, 3], [0, 4], ["0", 3], None):
            self.assertEqual("unverified", _span_status("abc", dict(source, span=bad)))
        self.assertEqual("unverified", _span_status("abc", dict(source, text_hash="wrong")))

    def test_location_budget_and_overlapping_duplicates(self):
        from unittest.mock import patch
        from ksys.core.ids import digest
        from ksys.export.freshness import _citation_locations
        def source(quote):
            return {"span": [0, len(quote)], "text": quote, "text_hash": digest(quote)}
        text = "aaa x"
        a, duplicate, b = source("aa"), source("aa"), source("x")
        with patch("ksys.export.freshness.MAX_LOCATION_SCAN_CHARS", 2 * len(text) + 2):
            checks = _citation_locations(text, [a, duplicate, b])
        self.assertEqual("ambiguous", checks[id(a)]["location_status"])
        self.assertEqual("ambiguous", checks[id(duplicate)]["location_status"])
        self.assertIsNone(checks[id(a)]["candidate_span"])
        self.assertEqual("unverified", checks[id(b)]["location_status"])
        self.assertIsNone(checks[id(b)]["candidate_span"])
        self.assertEqual("unique_elsewhere", _citation_locations(text, [b])[id(b)]["location_status"])

    def test_unique_literal_is_not_necessarily_an_exact_live_fragment(self):
        from ksys.source.markdown import parse_document
        from ksys.export.reports import Reporter
        original = "Кофе полезен.\n"
        leaf = parse_document("a.md", original).fragments[0]
        self.note.write_bytes(original.encode("utf-8"))
        self.kb.accept([self.kb.state.records[self.rid].node], provenance=dict(
            self.prov, document_sha=hashlib.sha256(original.encode("utf-8")).hexdigest(),
            fragment_id=leaf.id, span=list(leaf.span), text=leaf.text, text_hash=leaf.text_hash))
        head = self.kb.state.head
        def status():
            return source_freshness(self.kb, include_spans=True)["records"][self.rid]["sources"][-1]
        self.assertEqual("same_fragment_id", status()["fragment_status"])
        self.assertEqual(leaf.id, status()["candidate_fragment_id"])
        self.note.write_bytes(("# Заголовок\n\n" + original).encode("utf-8"))
        self.assertEqual("unique_elsewhere", status()["location_status"])
        self.assertEqual("same_fragment_id", status()["fragment_status"])
        self.assertEqual("stale", status()["status"])
        self.note.write_bytes(("Не " + original).encode("utf-8"))
        self.assertEqual("unique_elsewhere", status()["location_status"])
        self.assertEqual("not_exact_leaf", status()["fragment_status"])
        self.assertIsNone(status()["candidate_fragment_id"])
        self.note.write_bytes(("> " + original).encode("utf-8"))
        self.assertEqual("not_exact_leaf", status()["fragment_status"])
        self.note.write_bytes((original + "\n" + original).encode("utf-8"))
        self.assertEqual("ambiguous", status()["location_status"])
        self.assertEqual("unverified", status()["fragment_status"])
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        self.assertIn("citation_fragments=", reporter.provenance_report())
        self.assertEqual(head, self.kb.state.head)

    def test_fragment_kind_change_and_parse_budget(self):
        from unittest.mock import patch
        from ksys.source.markdown import parse_document
        from ksys.export.freshness import _citation_locations, _check_fragment_boundaries
        # A plain sentence and a setext heading may share text only if their full
        # spans match. A stale historical ID must not be reported as unchanged.
        text = "Кофе полезен."
        leaf = parse_document("a.md", text).fragments[0]
        source = {"span": list(leaf.span), "text": leaf.text, "text_hash": leaf.text_hash,
                  "fragment_id": "f_0000000000000000"}
        checks = _citation_locations(text, [source])
        _check_fragment_boundaries("a.md", text, [source], checks)
        self.assertEqual("different_fragment_id", checks[id(source)]["fragment_status"])
        self.assertEqual(leaf.id, checks[id(source)]["candidate_fragment_id"])
        with patch("ksys.export.freshness.MAX_FRAGMENT_PARSE_CHARS", 1):
            _check_fragment_boundaries("a.md", text, [source], checks)
        self.assertEqual("unverified", checks[id(source)]["fragment_status"])
        self.assertIsNone(checks[id(source)]["candidate_fragment_id"])
        self.assertEqual("unique_same_span", checks[id(source)]["location_status"])

    def test_context_compares_only_index_of_accepted_document_revision(self):
        from ksys.source.markdown import parse_document
        from ksys.importer.vault import import_vault
        from ksys.export.reports import Reporter
        original = "# Преимущества\n\nКофе полезен.\n"
        leaf = parse_document("a.md", original).fragments[-1]
        self.note.write_bytes(original.encode("utf-8"))
        import_vault(self.kb.ws, self.vault, FixedClock())
        self.kb.accept([self.kb.state.records[self.rid].node], provenance=dict(
            self.prov, document_sha=hashlib.sha256(original.encode("utf-8")).hexdigest(),
            fragment_id=leaf.id, span=list(leaf.span), text=leaf.text, text_hash=leaf.text_hash))
        head = self.kb.state.head
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        def status():
            return source_freshness(self.kb, include_spans=True,
                                    indexed_context=reporter._indexed_citation_context)["records"][self.rid]["sources"][-1]
        self.assertEqual("same_indexed_context", status()["indexed_context_status"])
        self.note.write_bytes(original.replace("Преимущества", "Ошибки").encode("utf-8"))
        self.assertEqual("same_fragment_id", status()["fragment_status"])
        self.assertEqual("changed_indexed_context", status()["indexed_context_status"])
        self.assertEqual("stale", status()["status"])
        self.assertIn("changed_indexed_context", reporter.provenance_report())
        import_vault(self.kb.ws, self.vault, FixedClock())
        self.assertEqual("unverified", status()["indexed_context_status"])
        self.assertEqual("same_fragment_id", status()["fragment_status"])
        self.assertEqual(head, self.kb.state.head)

    def test_context_unverified_for_missing_or_malformed_index_metadata(self):
        from ksys.export.reports import Reporter
        from ksys.source.markdown import parse_document
        from ksys.importer.vault import import_vault
        original = "# Тема\n\nКофе полезен.\n"
        leaf = parse_document("a.md", original).fragments[-1]
        self.note.write_bytes(original.encode("utf-8"))
        import_vault(self.kb.ws, self.vault, FixedClock())
        source = dict(self.prov, document_sha=hashlib.sha256(original.encode("utf-8")).hexdigest(),
                      fragment_id=leaf.id, span=list(leaf.span), text=leaf.text, text_hash=leaf.text_hash)
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        self.assertIsNotNone(reporter._indexed_citation_context(source))
        self.assertIsNone(reporter._indexed_citation_context(dict(source, text_hash="wrong")))
        reporter.con.execute("UPDATE fragments SET heading_path='{}' WHERE id=?", (leaf.id,))
        reporter.con.commit()
        self.assertIsNone(reporter._indexed_citation_context(source))

    def test_saved_context_survives_reindex_and_journal_replay(self):
        from ksys.importer.vault import import_vault
        from ksys.importer.language_analyzer import LanguageAnalyzer
        from ksys.store.db import connect
        from ksys.export.reports import Reporter
        original = "# Преимущества\n\nКофе полезен.\n"
        self.note.write_bytes(original.encode("utf-8"))
        import_vault(self.kb.ws, self.vault, FixedClock(),
                     LanguageAnalyzer(self.kb.lexicon, self.kb.state))
        con = connect(self.kb.ws.db_path)
        try:
            cid = con.execute("SELECT id FROM candidates ORDER BY id LIMIT 1").fetchone()[0]
        finally:
            con.close()
        preview = self.kb.candidate(cid)
        self.assertIn("context_snapshot", preview["provenance"])
        self.assertNotIn("Преимущества", json.dumps(preview["provenance"]["context_snapshot"],
                                                     ensure_ascii=False))
        self.kb.accept_candidate(cid, role="fact")
        rid = preview["nodes"][0].id
        # The preview may be a Claim; find the accepted record by candidate origin.
        rec = next(r for r in self.kb.state.records.values()
                   if any(p.get("context_snapshot") for p in r.provenance))
        rid = rec.id
        head = self.kb.state.head
        self.note.write_bytes(original.replace("Преимущества", "Ошибки").encode("utf-8"))
        import_vault(self.kb.ws, self.vault, FixedClock())
        reopened = KnowledgeBase(self.kb.ws, FixedClock(), use_cache=False)
        result = source_freshness(reopened, include_spans=True)["records"][rid]["sources"][-1]
        self.assertEqual("changed_saved_context", result["saved_context_status"])
        self.assertEqual("unverified", result["indexed_context_status"])
        self.assertEqual("stale", result["status"])
        self.assertEqual(head, reopened.state.head)
        self.assertEqual([], reopened.journal.verify())
        reporter = Reporter(reopened, None)
        self.addCleanup(reporter.con.close)
        self.assertIn("changed_saved_context", reporter.provenance_report())

    def test_capture_requires_exact_live_revision_and_supported_version(self):
        from ksys.source.context import capture_context, compare_context
        from ksys.source.markdown import parse_document
        original = "# Тема\n\nКофе полезен.\n"
        leaf = parse_document("a.md", original).fragments[-1]
        self.note.write_bytes(original.encode("utf-8"))
        source = dict(self.prov, document_sha=hashlib.sha256(original.encode("utf-8")).hexdigest(),
                      fragment_id=leaf.id, span=list(leaf.span), text=leaf.text, text_hash=leaf.text_hash)
        snapshot = capture_context(self.vault, source)
        self.assertIsNotNone(snapshot)
        self.assertEqual("same_saved_context", compare_context(dict(source, context_snapshot=snapshot), leaf))
        self.assertEqual("unverified", compare_context(dict(source, context_snapshot=dict(snapshot, version=2)), leaf))
        self.assertIsNone(capture_context(self.vault, dict(source, span=[0, len(leaf.text)])))
        self.note.write_bytes((original + "Дополнение.").encode("utf-8"))
        self.assertIsNone(capture_context(self.vault, source))

    def test_cross_document_hints_verify_live_indexed_spans_and_never_relocate(self):
        from ksys.source.markdown import parse_document
        from ksys.importer.vault import import_vault
        from ksys.export.reports import Reporter
        from ksys.export.relocation import IndexedRelocation
        original = "Кофе полезен.\n"
        leaf = parse_document("a.md", original).fragments[0]
        self.note.write_bytes(original.encode())
        provenance = dict(self.prov, document_sha=hashlib.sha256(original.encode()).hexdigest(),
                          fragment_id=leaf.id, span=list(leaf.span), text=leaf.text,
                          text_hash=leaf.text_hash)
        self.kb.accept([self.kb.state.records[self.rid].node], provenance=provenance)
        head = self.kb.state.head
        self.note.unlink()
        (self.vault / "b.md").write_bytes(original.encode())
        import_vault(self.kb.ws, self.vault, FixedClock())
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        def search():
            finder = IndexedRelocation(reporter.con, self.vault)
            return finder.find(provenance)
        found = search()
        self.assertEqual("one_verified_indexed_span", found["status"])
        self.assertEqual("b.md", found["candidates"][0]["document"])
        self.assertFalse(found["navigation_authorized"])
        self.assertIn("one_verified_indexed_span", reporter.provenance_report())
        (self.vault / "c.md").write_bytes(original.encode())
        import_vault(self.kb.ws, self.vault, FixedClock())
        self.assertEqual("multiple_verified_indexed_spans", search()["status"])
        (self.vault / "b.md").write_bytes(b"changed")
        (self.vault / "c.md").unlink()
        result = search()
        self.assertEqual("no_verified_indexed_span", result["status"])
        self.assertTrue(result["limited"])
        self.assertEqual([], result["candidates"])
        self.assertEqual("unverified", IndexedRelocation(reporter.con, self.root).find(provenance)["status"])
        self.assertEqual(head, self.kb.state.head)

    def test_cross_document_bucket_cache_and_last_import_scope(self):
        from unittest.mock import patch
        from ksys.source.markdown import parse_document
        from ksys.importer.vault import import_vault
        from ksys.export.reports import Reporter
        from ksys.export.relocation import IndexedRelocation
        original = "Кофе полезен.\n"
        leaf = parse_document("a.md", original).fragments[0]
        source = dict(self.prov, fragment_id=leaf.id, span=list(leaf.span),
                      text=leaf.text, text_hash=leaf.text_hash)
        self.note.write_bytes(original.encode())
        (self.vault / "b.md").write_bytes(original.encode())
        import_vault(self.kb.ws, self.vault, FixedClock())
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        with patch("ksys.export.relocation.MAX_RELOCATION_QUERIES", 1):
            finder = IndexedRelocation(reporter.con, self.vault)
            first = finder.find(source)
            second = finder.find(dict(source, document="b.md"))
            self.assertEqual(["b.md"], [c["document"] for c in first["candidates"]])
            self.assertEqual(["a.md"], [c["document"] for c in second["candidates"]])
            self.assertEqual(1, finder.queries)
            self.assertEqual("full_walk", first["import_scope"])
            self.assertEqual("unverified", first["vault_coverage"])
        import_vault(self.kb.ws, self.vault, FixedClock(), include={"a.md"})
        self.assertEqual("partial", IndexedRelocation(reporter.con, self.vault).find(source)["import_scope"])
        import_vault(self.kb.ws, self.vault, FixedClock(), only_extensions={".md"},
                     skip_hidden=True, reconcile_missing=False)
        self.assertEqual("filtered", IndexedRelocation(reporter.con, self.vault).find(source)["import_scope"])
        reporter.con.execute("DELETE FROM meta WHERE key='citation_import_scope_v1'")
        reporter.con.commit()
        self.assertEqual("unknown", IndexedRelocation(reporter.con, self.vault).find(source)["import_scope"])

    def test_cross_document_scope_survives_cancelled_import_and_root_switch(self):
        from contextlib import closing
        import sqlite3
        from ksys.core.ids import digest, nfc
        from ksys.importer.vault import import_vault
        from ksys.export.relocation import IndexedRelocation

        text = "Кофе полезен."
        self.note.write_text(text, encoding="utf-8")
        (self.vault / "b.md").write_text(text, encoding="utf-8")
        ws = self.kb.ws
        clock = FixedClock()
        source = dict(document="historical.md", text=text, span=[0, len(text)],
                      text_hash=digest(nfc(text).strip()))
        journal = ws.journal_path.read_bytes()
        import_vault(ws, self.vault, clock)

        def snapshot():
            with closing(sqlite3.connect(ws.db_path.resolve().as_uri() + "?mode=ro", uri=True)) as con:
                return (
                    con.execute("SELECT key,value FROM meta WHERE key IN "
                                "('vault_root','citation_import_scope_v1') ORDER BY key").fetchall(),
                    con.execute("SELECT path,sha256,status FROM documents ORDER BY path").fetchall(),
                    con.execute("SELECT id,doc,text_hash,start,end FROM fragments ORDER BY id").fetchall(),
                )

        def hint(vault):
            with closing(sqlite3.connect(ws.db_path.resolve().as_uri() + "?mode=ro", uri=True)) as con:
                return IndexedRelocation(con, vault).find(source)

        baseline = snapshot()
        self.assertEqual("full_walk", hint(self.vault)["import_scope"])
        self.assertEqual(2, hint(self.vault)["verified_count"])
        other = self.root / "other"
        other.mkdir()
        (other / "x.md").write_text(text, encoding="utf-8")
        (other / "y.md").write_text(text, encoding="utf-8")

        # Cancellation at the second check follows a real first-file import.
        # Test both an incremental write and the transaction's root reset.
        for root in (self.vault, other):
            calls = iter((False, True))
            with self.assertRaises(InterruptedError):
                import_vault(ws, root, clock, force=True, cancelled=lambda: next(calls))
            self.assertEqual(baseline, snapshot())
            self.assertEqual("full_walk", hint(self.vault)["import_scope"])
            self.assertEqual(2, hint(self.vault)["verified_count"])
            self.assertEqual("unverified", hint(other)["status"])

        result = import_vault(ws, self.vault, clock, max_files=1)
        self.assertTrue(result.manifest["truncated"])
        partial = hint(self.vault)
        self.assertEqual("partial", partial["import_scope"])
        self.assertEqual("unverified", partial["vault_coverage"])
        self.assertEqual(2, partial["verified_count"])
        import_vault(ws, other, clock)
        self.assertEqual("unverified", hint(self.vault)["status"])
        self.assertEqual("full_walk", hint(other)["import_scope"])
        self.assertEqual({"x.md", "y.md"}, {c["document"] for c in hint(other)["candidates"]})
        self.assertEqual(journal, ws.journal_path.read_bytes())

    def test_cross_document_utf8_cache_preserves_literal_and_rejects_oversize_early(self):
        from unittest.mock import patch
        from ksys.core.ids import digest, nfc
        from ksys.importer.vault import import_vault
        from ksys.export.reports import Reporter
        from ksys.export.relocation import IndexedRelocation, MAX_RELOCATION_BYTES

        def source(text):
            return dict(document="historical.md", text=text, span=[0, len(text)],
                        text_hash=digest(nfc(text).strip()))

        composed, decomposed = "Café.", "Cafe\u0301."
        (self.vault / "b.md").write_bytes(composed.encode("utf-8"))
        (self.vault / "c.md").write_bytes(decomposed.encode("utf-8"))
        import_vault(self.kb.ws, self.vault, FixedClock())
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        finder = IndexedRelocation(reporter.con, self.vault)
        self.assertEqual(source(composed)["text_hash"], source(decomposed)["text_hash"])
        for text, path in ((composed, "b.md"), (decomposed, "c.md"), (composed, "b.md")):
            result = finder.find(source(text))
            self.assertEqual([path], [c["document"] for c in result["candidates"]])
        self.assertEqual(2, finder.queries)
        with patch("ksys.export.relocation._span_status", side_effect=AssertionError("unexpected hash")):
            for text in ("x" * (MAX_RELOCATION_BYTES + 1),
                         "😀" * (MAX_RELOCATION_BYTES // 4 + 1), "\ud800"):
                self.assertEqual("unverified", finder.find(dict(document="historical.md",
                                                               text=text))["status"])
        self.assertEqual(2, finder.queries)

    def test_cross_document_search_limits_and_external_symlinks(self):
        from unittest.mock import patch
        from ksys.source.markdown import parse_document
        from ksys.importer.vault import import_vault
        from ksys.export.reports import Reporter
        from ksys.export.relocation import IndexedRelocation
        original = "Кофе полезен.\n"
        leaf = parse_document("a.md", original).fragments[0]
        source = dict(self.prov, fragment_id=leaf.id, span=list(leaf.span),
                      text=leaf.text, text_hash=leaf.text_hash)
        for name in ("b.md", "c.md", "d.md"):
            (self.vault / name).write_bytes(original.encode())
        import_vault(self.kb.ws, self.vault, FixedClock())
        reporter = Reporter(self.kb, None)
        self.addCleanup(reporter.con.close)
        with patch("ksys.export.relocation.MAX_RELOCATION_ROWS", 1):
            result = IndexedRelocation(reporter.con, self.vault).find(source)
            self.assertTrue(result["limited"])
            self.assertEqual(1, result["verified_count"])
        with patch("ksys.export.relocation.MAX_RELOCATION_FILES", 0):
            self.assertEqual(0, IndexedRelocation(reporter.con, self.vault).find(source)["verified_count"])
        with patch("ksys.export.relocation.MAX_RELOCATION_QUERIES", 0):
            self.assertEqual("unverified", IndexedRelocation(reporter.con, self.vault).find(source)["status"])
        external = self.root / "private.md"
        external.write_bytes(original.encode())
        path = self.vault / "b.md"
        path.unlink()
        path.symlink_to(external)
        result = IndexedRelocation(reporter.con, self.vault).find(source)
        self.assertTrue(result["limited"])
        self.assertEqual({"c.md", "d.md"}, {c["document"] for c in result["candidates"]})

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
