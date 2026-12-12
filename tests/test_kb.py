import json
import unittest

from ksys.core.errors import ErrorKind, KSError
from ksys.ir.ksf import parse_one
from ksys.query.answers import Answerer
from ksys.query.hypothesis import HypothesisEngine
from ksys.query import smt
from ksys.semantics.normalize import ksf_symbol
from tests.helpers import TempKB


def lit(src):
    return parse_one(src, ksf_symbol).assertion.literal


class WorkflowTests(unittest.TestCase):
    def setUp(self):
        self.t = TempKB()
        self.kb = self.t.kb

    def tearDown(self):
        self.t.close()

    def test_preview_shows_original_formal_canonical(self):
        pv = self.kb.preview("Стресс приводит к бессоннице.")
        d = pv.to_dict()
        self.assertEqual(d["original"], "Стресс приводит к бессоннице.")
        self.assertEqual(d["options"][0]["ksf"], ["causes(стресс, бессонниц)."])
        self.assertTrue(d["options"][0]["paraphrase"])
        self.assertEqual(self.kb.journal.entries(), [])  # предпросмотр ничего не пишет

    def test_nothing_authoritative_without_acceptance(self):
        self.kb.preview("Python является языком.")
        self.assertEqual(self.kb.state.authoritative(), [])
        self.assertEqual(Answerer(self.kb).ask_literals("?", [lit("is_a(python, язык)")]).status, "UNKNOWN")

    def test_accept_metadata_validation_precedes_all_events(self):
        kb = self.kb
        nodes = [parse_one(src, ksf_symbol) for src in ("f1(a)", "f2(a)")]
        before = (kb.auth.snapshot(), kb.full.snapshot())
        for kwargs in ({"provenance": "not a mapping"},
                       {"provenance": {"bad": object()}},
                       {"surface": {"a": object()}},
                       {"candidates": [["unhashable"]]},
                       {"reading_choice": 1},
                       {"note": object()}):
            with self.subTest(kwargs=kwargs):
                with self.assertRaises(KSError) as exc:
                    kb.accept(nodes, **kwargs)
                self.assertEqual(ErrorKind.QUERY_ERROR, exc.exception.kind)
                self.assertEqual([], kb.journal.entries())
                self.assertEqual({}, kb.state.records)
                self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))

    def test_accept_ordered_inference_failure_precedes_first_event(self):
        kb = self.kb
        rule = parse_one("f3(X) :- f2(X)", ksf_symbol)
        nodes = [parse_one(src, ksf_symbol) for src in ("f1(a)", "f2(a)")]
        kb.accept([rule])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        for layer in (kb.auth, kb.full):
            original = layer.max_items
            layer.max_items = 2
            try:
                with self.assertRaisesRegex(KSError, "inference exceeded"):
                    kb.accept(nodes, reading_choice=("synthetic-origin", "synthetic-reading"))
                self.assertEqual(head, kb.journal.head)
                self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
                self.assertEqual({rule.id}, set(kb.state.records))
                self.assertIsNone(kb.state.reading_choice("synthetic-origin"))
            finally:
                layer.max_items = original
        replayed = self.t.reopen()
        self.assertEqual(before, (replayed.auth.snapshot(), replayed.full.snapshot()))
        self.assertEqual([], replayed.journal.verify())

    def test_multi_accept_preserves_individual_history_and_replay(self):
        kb = self.kb
        nodes = [parse_one(src, ksf_symbol) for src in ("f1(a)", "f2(a)", "f3(a)")]
        result = kb.accept(nodes, note="one decision")
        self.assertEqual([1, 2, 3], [event.seq for event in result.entries])
        self.assertEqual(["accept"] * 3, [event.op for event in result.entries])
        self.assertEqual(["one decision"] * 3, [event.note for event in result.entries])
        self.assertEqual([None] + [event.id for event in result.entries[:-1]],
                         [event.prev for event in result.entries])
        historical = self.t.reopen(at=result.entries[0].id)
        self.assertEqual({nodes[0].id}, set(historical.state.records))
        with self.assertRaises(KSError):
            historical.accept(nodes[1:])
        fresh = self.t.reopen()
        self.assertEqual(kb.auth.snapshot(), fresh.auth.snapshot())
        self.assertEqual(set(kb.state.records), set(fresh.state.records))
        self.assertEqual([], fresh.journal.verify())

    def test_accept_candidate_iterator_is_reused_and_format_preserved(self):
        kb = self.kb
        nodes = [parse_one(src, ksf_symbol) for src in ("f1(a)", "f2(a)")]
        result = kb.accept(nodes, candidates=iter(["synthetic-candidate"]))
        self.assertEqual(["accept", "accept"], [e.op for e in result.entries])
        self.assertTrue(all(e.data["candidates"] == ["synthetic-candidate"]
                            for e in result.entries))
        self.assertEqual([n.id for n in nodes],
                         kb.state.accepted_candidates["synthetic-candidate"])
        replayed = self.t.reopen()
        self.assertEqual(kb.state.accepted_candidates, replayed.state.accepted_candidates)
        self.assertEqual(kb.auth.snapshot(), replayed.auth.snapshot())
        self.assertEqual([], replayed.journal.verify())

    def test_legacy_claim_batch_invalid_last_item_leaves_no_journal(self):
        kb = self.kb
        valid = {"node": parse_one("f1(a)", ksf_symbol),
                 "provenance": {"source_type": "synthetic"}}
        second = {"node": parse_one("f2(a)", ksf_symbol),
                  "provenance": {"source_type": "synthetic"}}
        before = (kb.auth.snapshot(), kb.full.snapshot())
        for invalid in (
                {**second, "provenance": "not a mapping"},
                {**second, "provenance": {"invalid": object()}},
                {**second, "provenance": {1: "not a string key"}},
                {"node": second["node"]},
                {**second, "node": parse_one("f3(X) :- f2(X)", ksf_symbol)}):
            with self.subTest(invalid=invalid):
                with self.assertRaises(KSError) as exc:
                    kb.batch_accept_claims([valid, invalid])
                self.assertEqual(ErrorKind.QUERY_ERROR, exc.exception.kind)
                self.assertEqual([], kb.journal.entries())
                self.assertEqual({}, kb.state.records)
                self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
        result = kb.batch_accept_claims([valid, second])
        self.assertEqual(1, len(result.entries))
        self.assertNotIn("version", result.entries[0].data)
        self.assertEqual(2, len(kb.state.claims()))
        reopened = self.t.reopen()
        self.assertEqual(2, len(reopened.state.claims()))
        self.assertEqual(kb.full.snapshot(), reopened.full.snapshot())
        self.assertEqual([], reopened.journal.verify())

    def test_legacy_claim_batch_inference_and_schema_rejection_are_atomic(self):
        kb = self.kb
        kb.add_schema({"attributes": {"score": {"datatype": "number", "max": 100}}})
        kb.accept([parse_one(src, ksf_symbol) for src in
                   ("not f2(a)", "f2(X) :- f1(X)", "value(X,score,150) :- f3(X)")])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        def item(src):
            return {"node": parse_one(src, ksf_symbol),
                    "provenance": {"source_type": "synthetic"}}
        for src, message in (("f2(a)", "conflicts with existing knowledge"),
                             ("f1(a)", "contradiction in full"),
                             ("f3(a)", "schema violation in full")):
            for operation in (kb.prepare_claim_batch, kb.batch_accept_claims):
                with self.subTest(src=src, operation=operation.__name__):
                    with self.assertRaisesRegex(KSError, message):
                        operation([item(src), item("f4(a)")])
                    self.assertEqual(head, kb.journal.head)
                    self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
        result = kb.batch_accept_claims([item("f4(a)"), item("f5(a)")])
        self.assertNotIn("version", result.entries[0].data)
        self.assertEqual(before[0], kb.auth.snapshot())
        self.assertEqual(kb.full.snapshot(), self.t.reopen().full.snapshot())

    def test_legacy_claim_batch_inference_limit_is_checked_before_append(self):
        kb = self.kb
        kb.full.max_items = 1
        before = (kb.auth.snapshot(), kb.full.snapshot())
        items = [{"node": parse_one(src, ksf_symbol),
                  "provenance": {"source_type": "synthetic"}}
                 for src in ("f1(a)", "f2(a)")]
        with self.assertRaisesRegex(KSError, "inference exceeded"):
            kb.batch_accept_claims(items)
        self.assertEqual([], kb.journal.entries())
        self.assertEqual({}, kb.state.records)
        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))

    def test_reviewed_batch_individual_roles_and_replay(self):
        kb = self.kb
        nodes = [parse_one(text, ksf_symbol) for text in ("f1(a)", "f1(b)", "f1(c)")]
        roles = ["fact", "claim", "hypothesis"]
        items = [{"node": node, "role": role, "provenance": {"source_type": "synthetic", "row": i},
                  "confidence": "high" if i == 0 else None}
                 for i, (node, role) in enumerate(zip(nodes, roles))]
        result = kb.batch_accept_reviewed(items)
        self.assertEqual(1, len(result.entries))
        self.assertEqual(["batch_accept"], [e.op for e in kb.journal.entries()])
        self.assertEqual(2, result.entries[0].data["version"])
        for view in (kb, self.t.reopen()):
            records = {r.role: r for r in view.state.records.values()}
            self.assertEqual(set(roles), set(records))
            self.assertEqual("HUMAN_ACCEPTED", records["fact"].status.value)
            self.assertEqual("CLAIMED", records["claim"].status.value)
            self.assertEqual("UNKNOWN", records["hypothesis"].status.value)
            for i, role in enumerate(roles):
                self.assertEqual(i, records[role].provenance[0]["row"])
                self.assertEqual(result.entries[0].id, records[role].journal[0])
            self.assertEqual("high", records["fact"].confidence.value)
            self.assertIn(nodes[0].assertion.id, view.auth.items)
            self.assertNotIn(nodes[1].assertion.id, view.auth.items)
            self.assertIn(nodes[1].assertion.id, view.full.items)
            self.assertNotIn(nodes[2].assertion.id, view.full.items)
            self.assertEqual([], view.journal.verify())

    def test_reviewed_batch_rejects_entire_invalid_selection(self):
        kb = self.kb
        def item(text, role="fact", **extra):
            return {"node": parse_one(text, ksf_symbol), "role": role,
                    "provenance": {"source_type": "synthetic"}, **extra}
        base = item("f1(a)")
        cases = [
            [base, item("f1(a)", "claim")],
            [base, {**item("f1(b)"), "role": "unsupported"}],
            [base, item("f1(b)", confidence="invalid")],
            [base, {**item("f1(b)"), "provenance": {}}],
            [base, {**item("f1(b)"), "node": parse_one("f1(X) :- f2(X)", ksf_symbol)}],
            [base],
        ]
        for selection in cases:
            with self.subTest(selection=selection):
                with self.assertRaises(KSError):
                    kb.batch_accept_reviewed(selection)
                self.assertEqual([], kb.journal.entries())
                self.assertEqual({}, kb.state.records)
        opposite = parse_one("f1(a)", ksf_symbol)
        from ksys.ir.nodes import Fact
        opposite = Fact(opposite.assertion.with_(negated=True))
        with self.assertRaises(KSError):
            kb.batch_accept_reviewed([base, {**base, "node": opposite}])
        self.assertEqual([], kb.journal.entries())
        kb.accept([opposite])
        head = kb.journal.head
        with self.assertRaises(KSError):
            kb.batch_accept_reviewed([base, item("f1(b)")])
        self.assertEqual(head, kb.journal.head)
        self.assertEqual(1, len(kb.state.records))

    def test_reviewed_batch_inference_conflict_is_atomic_in_both_layers(self):
        kb = self.kb
        kb.accept([parse_one(text, ksf_symbol) for text in
                   ("p(X) :- f1(X)", "not p(X) :- f2(X)")])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        for role, expected_layer in (("fact", "auth"), ("claim", "full")):
            with self.subTest(role=role):
                items = [{"node": parse_one(text, ksf_symbol), "role": role,
                          "provenance": {"source_type": "synthetic"}}
                         for text in ("f1(a)", "f2(a)")]
                with self.assertRaisesRegex(KSError, "contradiction in " + expected_layer):
                    kb.batch_accept_reviewed(items)
                self.assertEqual(head, kb.journal.head)
                self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
                self.assertEqual(2, len(kb.state.records))
                self.assertEqual([], kb.journal.verify())

    def test_reviewed_batch_multihop_refutation_and_existing_conflict(self):
        kb = self.kb
        kb.accept([parse_one(text, ksf_symbol) for text in
                   ("f2(X) :- f1(X)", "not f3(X) :- f2(X)", "f4(b)", "not f4(b)")])
        def item(text, role="fact"):
            return {"node": parse_one(text, ksf_symbol), "role": role,
                    "provenance": {"source_type": "synthetic"}}
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        with self.assertRaisesRegex(KSError, "refutes a selected hypothesis"):
            kb.batch_accept_reviewed([item("f1(a)"), item("f3(a)", "hypothesis")])
        self.assertEqual(head, kb.journal.head)
        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
        result = kb.batch_accept_reviewed([item("f1(a)"), item("f5(a)", "hypothesis")])
        self.assertEqual(1, len(result.entries))
        self.assertIn(parse_one("not f3(a)", ksf_symbol).assertion.id, kb.auth.items)
        self.assertNotIn(parse_one("f5(a)", ksf_symbol).assertion.id, kb.full.items)
        self.assertEqual(kb.auth.snapshot(), self.t.reopen().auth.snapshot())

    def test_reviewed_batch_new_conclusion_conflicts_with_existing_fact(self):
        kb = self.kb
        kb.accept([parse_one(text, ksf_symbol) for text in
                   ("f2(X) :- f1(X)", "f3(X) :- f2(X)", "not f3(a)")])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        items = [{"node": parse_one(text, ksf_symbol), "role": "fact",
                  "provenance": {"source_type": "synthetic"}}
                 for text in ("f1(a)", "f5(a)")]
        with self.assertRaisesRegex(KSError, "contradiction in auth"):
            kb.batch_accept_reviewed(items)
        self.assertEqual(head, kb.journal.head)
        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))

    def test_reviewed_batch_schema_rejects_functional_and_derived_values(self):
        kb = self.kb
        kb.add_schema({"attributes": {"test_score": {"datatype": "number", "min": 0,
                                                       "max": 100, "functional": True}}})
        kb.accept([parse_one(text, ksf_symbol) for text in
                   ("value(X, test_score, 150) :- f1(X)", "value(a, test_score, 30)")])
        before = (kb.auth.snapshot(), kb.full.snapshot())
        head = kb.journal.head
        for role, layer in (("fact", "auth"), ("claim", "full")):
            for text in ("value(a, test_score, 40)", "f1(b)"):
                items = [{"node": parse_one(src, ksf_symbol), "role": role,
                          "provenance": {"source_type": "synthetic"}}
                         for src in (text, "f5(a)")]
                with self.subTest(role=role, text=text):
                    with self.assertRaisesRegex(KSError, "schema violation in " + layer):
                        kb.batch_accept_reviewed(items)
                    self.assertEqual(head, kb.journal.head)
                    self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))

    def test_reviewed_batch_schema_checks_old_relation_against_new_type(self):
        kb = self.kb
        kb.add_schema({"predicates": {"p": {"arity": 2, "domain": "cat"}},
                       "disjoint": [["cat", "dog"]]})
        kb.accept([parse_one(text, ksf_symbol) for text in
                   ("p(a,b)", "is_a(X,dog) :- f1(X)")])
        head = kb.journal.head
        items = [{"node": parse_one(text, ksf_symbol), "role": "fact",
                  "provenance": {"source_type": "synthetic"}}
                 for text in ("f1(a)", "f2(a)")]
        with self.assertRaisesRegex(KSError, "domain must be"):
            kb.batch_accept_reviewed(items)
        self.assertEqual(head, kb.journal.head)
        self.assertEqual([], kb.journal.verify())

    def test_reviewed_batch_unrelated_type_does_not_change_old_domain_error(self):
        kb = self.kb
        kb.add_schema({"predicates": {"p": {"arity": 2, "domain": "cat"}},
                       "disjoint": [["cat", "dog"], ["cat", "bird"]]})
        kb.accept([parse_one(text, ksf_symbol) for text in
                   ("p(a,b)", "is_a(a,dog)")])
        def item(text):
            return {"node": parse_one(text, ksf_symbol), "role": "fact",
                    "provenance": {"source_type": "synthetic"}}
        old_errors = kb.validator.validate(kb.auth.items)
        self.assertEqual(1, len(old_errors))
        head = kb.journal.head
        result = kb.batch_accept_reviewed([item("is_a(a,animal)"), item("f1(a)")])
        self.assertEqual(1, len(result.entries))
        self.assertNotEqual(head, kb.journal.head)
        self.assertEqual(old_errors, kb.validator.validate(kb.auth.items))
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        with self.assertRaisesRegex(KSError, "domain must be"):
            kb.batch_accept_reviewed([item("is_a(a,bird)"), item("f2(a)")])
        self.assertEqual(head, kb.journal.head)
        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
        replayed = self.t.reopen()
        self.assertEqual(before, (replayed.auth.snapshot(), replayed.full.snapshot()))
        self.assertEqual([], replayed.journal.verify())

    def test_reviewed_batch_disjoint_membership_refuses_direct_and_derived_conflicts(self):
        kb = self.kb
        kb.add_schema({"disjoint": [["cat", "dog"]]})
        kb.accept([parse_one(text, ksf_symbol) for text in
                   ("is_a(a,cat)", "is_a(X,dog) :- f1(X)")])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        for role in ("fact", "claim", "hypothesis"):
            for text in (("is_a(a,dog)", "f1(a)") if role != "hypothesis"
                         else ("is_a(a,dog)",)):
                items = [{"node": parse_one(src, ksf_symbol), "role": role,
                          "provenance": {"source_type": "synthetic"}}
                         for src in (text, "f2(a)")]
                with self.subTest(role=role, text=text):
                    with self.assertRaisesRegex(KSError, "disjoint classes"):
                        kb.batch_accept_reviewed(items)
                    self.assertEqual(head, kb.journal.head)
                    self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
        replayed = self.t.reopen()
        self.assertEqual(before, (replayed.auth.snapshot(), replayed.full.snapshot()))
        self.assertEqual([], replayed.journal.verify())

    def test_reviewed_batch_scoped_denial_allows_disjoint_contexts(self):
        from ksys.ir.nodes import Fact
        kb = self.kb
        kb.add_schema({"constraints": ['constraint "scope ban": :- f1(X), f2(X).']})
        def item(text, context):
            a = parse_one(text, ksf_symbol).assertion.with_(context=context)
            return {"node": Fact(a), "role": "fact",
                    "provenance": {"source_type": "synthetic"}}
        result = kb.batch_accept_reviewed([item("f1(a)", "work"), item("f2(a)", "home")])
        self.assertEqual(1, len(result.entries))
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        with self.assertRaisesRegex(KSError, "scope ban"):
            kb.batch_accept_reviewed([item("f2(a)", "work"), item("f3(a)", "work")])
        self.assertEqual(head, kb.journal.head)
        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
        replayed = self.t.reopen()
        self.assertEqual(before, (replayed.auth.snapshot(), replayed.full.snapshot()))
        self.assertEqual([], replayed.journal.verify())

    def test_reviewed_batch_schema_and_journal_constraints(self):
        kb = self.kb
        kb.add_schema({"constraints": ['constraint "schema ban": :- f1(X), f2(X).']})
        kb.accept_text('constraint "journal ban": :- f3(X), f4(X).')
        head = kb.journal.head
        for texts, reason in ((("f1(a)", "f2(a)"), "schema ban"),
                              (("f3(a)", "f4(a)"), "journal ban")):
            items = [{"node": parse_one(text, ksf_symbol), "role": "fact",
                      "provenance": {"source_type": "synthetic"}} for text in texts]
            with self.assertRaisesRegex(KSError, reason):
                kb.batch_accept_reviewed(items)
            self.assertEqual(head, kb.journal.head)

    def test_reviewed_batch_schema_hypothesis_and_open_world(self):
        kb = self.kb
        kb.add_schema({"attributes": {"test_score": {"datatype": "number", "max": 100}},
                       "classes": {"cat": {"required": ["test_score"]}}})
        # A historical violation and an open-world warning are not new errors.
        kb.accept([parse_one("value(b, test_score, 150)", ksf_symbol)])
        def item(text, role):
            return {"node": parse_one(text, ksf_symbol), "role": role,
                    "provenance": {"source_type": "synthetic"}}
        head = kb.journal.head
        with self.assertRaisesRegex(KSError, "schema violation in auth/hypothesis"):
            kb.batch_accept_reviewed([item("value(a, test_score, 150)", "hypothesis"),
                                      item("f1(a)", "hypothesis")])
        self.assertEqual(head, kb.journal.head)
        result = kb.batch_accept_reviewed([item("is_a(a,cat)", "fact"),
                                           item("f1(a)", "hypothesis")])
        self.assertEqual(1, len(result.entries))
        self.assertNotIn(parse_one("f1(a)", ksf_symbol).assertion.id, kb.full.items)
        self.assertEqual(kb.auth.snapshot(), self.t.reopen().auth.snapshot())

    def test_reviewed_batch_inference_limit_failure_preserves_engines(self):
        kb = self.kb
        kb.auth.max_items = 1
        before = (kb.auth.snapshot(), kb.full.snapshot())
        items = [{"node": parse_one(text, ksf_symbol), "role": "fact",
                  "provenance": {"source_type": "synthetic"}}
                 for text in ("f1(a)", "f2(a)")]
        with self.assertRaisesRegex(KSError, "inference exceeded"):
            kb.batch_accept_reviewed(items)
        self.assertEqual([], kb.journal.entries())
        self.assertEqual({}, kb.state.records)
        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))

    def test_reviewed_batch_replay_invalid_last_item_is_atomic(self):
        from ksys.store.state import KnowledgeState
        kb = self.kb
        valid = {"node": parse_one("f1(a)", ksf_symbol).to_dict(), "role": "fact",
                 "provenance": {"source_type": "synthetic"}, "confidence": None, "candidates": []}
        invalid = {**valid, "node": parse_one("f1(b)", ksf_symbol).to_dict(), "confidence": "invalid"}
        entry = kb.journal.append("batch_accept", {"version": 2, "items": [valid, invalid]})
        state = KnowledgeState.replay([entry])
        self.assertEqual({}, state.records)
        self.assertEqual(1, len(state.diagnostics))
        self.assertEqual(ErrorKind.JOURNAL_ERROR, state.diagnostics[0].kind)
        self.assertEqual([], kb.journal.verify())

    def test_ambiguity_requires_choice_and_is_remembered(self):
        with self.assertRaises(KSError) as cm:
            self.kb.accept_text("Алекс держит магазин.")
        self.assertEqual(cm.exception.kind, ErrorKind.SEMANTIC_AMBIGUITY)
        pv = self.kb.preview("Алекс держит магазин.")
        owns = next(o for o in pv.options if "sense=owns" in o["labels"])
        self.kb.accept_text("Алекс держит магазин.", reading=owns["reading_id"])
        entries = self.kb.journal.entries()
        self.assertEqual(["accept"], [e.op for e in entries])
        self.assertEqual({"origin": pv.formalization.origin,
                          "reading_id": owns["reading_id"]},
                         entries[0].data["reading_choice"])
        again = self.kb.preview("Алекс держит магазин.")
        self.assertEqual(again.formalization.status, "FORMALIZED")  # выбор сохранён и переиспользован
        self.assertEqual(again.formalization.selected.reading_id, owns["reading_id"])
        replayed = self.t.reopen()
        self.assertEqual(owns["reading_id"],
                         replayed.preview("Алекс держит магазин.").formalization.selected.reading_id)
        self.assertEqual([], self.kb.journal.verify())

    def test_failed_ambiguous_accept_cannot_commit_resolution_alone(self):
        text = "Алекс держит магазин."
        pv = self.kb.preview(text)
        owns = next(o for o in pv.options if "sense=owns" in o["labels"])
        self.kb.reject(targets=[owns["nodes"][0].id], reason="синтетический отказ")
        head_before = self.kb.journal.head
        with self.assertRaises(KSError):
            self.kb.accept_text(text, reading=owns["reading_id"])
        self.assertEqual(head_before, self.kb.journal.head)
        self.assertEqual(["reject"], [e.op for e in self.kb.journal.entries()])
        self.assertNotIn(pv.formalization.origin, self.kb.state.choices)
        self.assertEqual("AMBIGUOUS", self.t.reopen().preview(text).formalization.status)
        self.assertEqual([], self.kb.journal.verify())

    def test_ambiguous_reading_prefix_must_match_exactly_one_option(self):
        text = "Алекс держит магазин."
        pv = self.kb.preview(text)
        self.assertGreater(len(pv.options), 1)
        with self.assertRaises(KSError):
            self.kb.accept_text(text, reading="")
        self.assertEqual([], self.kb.journal.entries())
        self.assertEqual({}, self.kb.state.choices)

    def test_invalid_ambiguous_role_does_not_save_choice(self):
        text = "Алекс держит магазин."
        pv = self.kb.preview(text)
        owns = next(o for o in pv.options if "sense=owns" in o["labels"])
        with self.assertRaises(KSError):
            self.kb.accept_text(text, reading=owns["reading_id"], role="unsupported-role")
        self.assertEqual([], self.kb.journal.entries())
        self.assertEqual({}, self.kb.state.choices)

    def test_invalid_confidence_cannot_leave_unreplayable_journal_event(self):
        text = "Алекс держит магазин."
        pv = self.kb.preview(text)
        owns = next(o for o in pv.options if "sense=owns" in o["labels"])
        with self.assertRaises(KSError):
            self.kb.accept_text(text, reading=owns["reading_id"], confidence="unknown-level")
        self.assertEqual([], self.kb.journal.entries())
        self.assertEqual({}, self.kb.state.choices)

    def test_existing_two_event_resolve_accept_journal_remains_replayable(self):
        text = "Алекс держит магазин."
        pv = self.kb.preview(text)
        owns = next(o for o in pv.options if "sense=owns" in o["labels"])
        self.kb._commit("resolve", {"origin": pv.formalization.origin,
                                    "reading_id": owns["reading_id"]})
        self.kb.accept(owns["nodes"])
        self.assertEqual(["resolve", "accept"], [e.op for e in self.kb.journal.entries()])
        self.assertEqual(owns["reading_id"],
                         self.t.reopen().preview(text).formalization.selected.reading_id)
        self.assertEqual([], self.kb.journal.verify())

    def test_unresolved_reference_then_bind(self):
        with self.assertRaises(KSError) as cm:
            self.kb.accept_text("Он использует Python.", origin="note:1")
        self.assertEqual(cm.exception.kind, ErrorKind.UNRESOLVED_REFERENCE)
        self.kb.bind("note:1", "c0.0", "алекс")
        self.kb.accept_text("Он использует Python.", origin="note:1")
        self.assertEqual(Answerer(self.kb).ask_literals("?", [lit("uses(алекс, python)")]).status, "PROVEN")

    def test_rejected_cannot_become_authoritative_without_new_decision(self):
        node = parse_one("uses(алекс, java)", ksf_symbol)
        self.kb.reject(targets=[node.id], reason="неверно")
        with self.assertRaises(KSError):
            self.kb.accept([node])
        self.assertFalse(self.kb.state.active(node.id))
        self.kb.accept([node], override_rejection=True, note="пересмотрено человеком")
        self.assertTrue(self.kb.state.records[node.id].authoritative)

    def test_claim_is_not_fact(self):
        self.kb.accept_text("По словам врача, кофе повышает давление.")
        st = self.kb.state
        self.assertEqual([r.role for r in st.records.values()], ["claim"])
        self.assertEqual(st.authoritative(), [])
        a = Answerer(self.kb).ask_literals("?", [lit("increases(кофе, давление)")])
        self.assertEqual(a.status, "UNKNOWN")
        self.assertTrue(a.notes)  # но система сообщает, что заявление есть
        h = HypothesisEngine(self.kb).evaluate_text("Кофе повышает давление.")
        self.assertEqual(h.status, "SUPPORTED")
        # человек принимает утверждение как факт — новое решение
        claim = next(iter(st.records.values()))
        self.kb.accept([claim.node], role="fact", confidence="medium")
        self.assertEqual(HypothesisEngine(self.kb).evaluate_text("Кофе повышает давление.").status, "PROVEN")


class ReasoningScenarioTests(unittest.TestCase):
    def setUp(self):
        self.t = TempKB()
        self.kb = self.t.kb
        self.ans = Answerer(self.kb)

    def tearDown(self):
        self.t.close()

    def test_rule_derivation_with_proof_to_source(self):
        kb = self.kb
        kb.accept_text("Алекс является разработчиком.", confidence="high")
        kb.accept_text("Алекс работает с Python.", confidence="medium")
        kb.accept_text("Если X является разработчиком и X работает с Python, то X использует Python.",
                       confidence="high")
        r = self.ans.ask_literals("Использует ли Алекс Python?", [lit("uses(алекс, python)")])
        self.assertEqual(r.status, "PROVEN")
        self.assertEqual(r.evidence[0]["kind"], "DERIVED")
        proof = r.proof[0]
        self.assertIn("по правилу R:", proof)
        self.assertIn("Алекс работает с Python.", proof)  # провенанс до исходного текста
        self.assertIn("уверенность=medium", proof)        # самое слабое звено

    def test_contradiction_is_local_not_explosive(self):
        kb = self.kb
        kb.accept_text("Кофе полезен.")
        kb.accept_text("Кофе не полезен.")
        kb.accept_text("Чай полезен.")
        r = self.ans.ask_literals("?", [lit("is_a(кофе, полезный)")])
        self.assertEqual(r.status, "BOTH")
        self.assertEqual(self.ans.ask_literals("?", [lit("is_a(чай, полезный)")]).status, "PROVEN")
        self.assertEqual(self.ans.ask_literals("?", [lit("is_a(чай, вредный)")]).status, "UNKNOWN")
        c = self.ans.contradictions()
        self.assertEqual(len(c), 1)
        self.assertTrue(c[0]["positive_basis"][0]["provenance"][0]["text"].startswith("Кофе полезен"))

    def test_unknown_is_not_false(self):
        self.kb.accept_text("Алекс любит кошек.")
        self.assertEqual(self.ans.ask_literals("?", [lit("likes(алекс, собака)")]).status, "UNKNOWN")
        self.kb.accept_text("Алекс не любит собак.")
        self.assertEqual(self.ans.ask_literals("?", [lit("likes(алекс, собака)")]).status, "DISPROVEN")

    def test_revision_invalidates_and_supersedes(self):
        kb = self.kb
        kb.accept_text("Возраст Алекса равен 12.")
        kb.accept_text("older(X, Y) :- value(X, возраст, A), value(Y, возраст, B), A > B.")
        kb.accept_text("Возраст Анны равен 11.")
        self.assertEqual(self.ans.ask_literals("?", [lit("older(алекс, анна)")]).status, "PROVEN")
        old = parse_one("value(алекс, возраст, 12)", ksf_symbol)
        res = kb.revise(old.id, parse_one("value(алекс, возраст, 10)", ksf_symbol), reason="Исправление")
        self.assertIn("A:" + parse_one("older(алекс, анна)", ksf_symbol).id[2:], res.auth.removed)
        self.assertEqual(self.ans.ask_literals("?", [lit("older(алекс, анна)")]).status, "UNKNOWN")
        self.assertEqual(self.ans.ask_literals("?", [lit("older(анна, алекс)")]).status, "PROVEN")
        rec_old = kb.state.records[old.id]
        self.assertEqual(rec_old.status.value, "OBSOLETE")
        self.assertTrue(rec_old.superseded_by.startswith("F:"))

    def test_revision_invalid_successors_do_not_change_journal_or_inference(self):
        kb = self.kb
        old = parse_one("f1(a)", ksf_symbol)
        existing = parse_one("f1(b)", ksf_symbol)
        rejected = parse_one("f1(c)", ksf_symbol)
        fresh = parse_one("f1(d)", ksf_symbol)
        kb.accept([old, existing])
        kb.reject(targets=[rejected.id], reason="synthetic rejection")
        head = kb.journal.head
        before = [e.id for e in kb.journal.entries()]
        for successor, confidence in ((old, None), (existing, None),
                                      (rejected, None), (fresh, "invalid")):
            with self.subTest(successor=successor.id, confidence=confidence):
                with self.assertRaises(KSError):
                    kb.revise(old.id, successor, confidence=confidence)
                self.assertEqual(head, kb.journal.head)
                self.assertEqual(before, [e.id for e in kb.journal.entries()])
                self.assertTrue(kb.state.active(old.id))
                self.assertTrue(kb.state.active(existing.id))
                self.assertFalse(kb.state.active(rejected.id))
                self.assertFalse(kb.state.active(fresh.id))
                self.assertEqual("PROVEN", self.ans.ask_literals("?", [lit("f1(a)")]).status)
        reopened = self.t.reopen()
        self.assertTrue(reopened.state.active(old.id))
        self.assertEqual([], reopened.journal.verify())
        # Normal revision still works and survives replay.
        kb.revise(old.id, fresh, confidence="high")
        reopened = self.t.reopen()
        self.assertFalse(reopened.state.active(old.id))
        self.assertTrue(reopened.state.active(fresh.id))
        self.assertEqual("high", reopened.state.records[fresh.id].confidence.value)
        self.assertEqual(old.id, reopened.state.records[fresh.id].supersedes[0])
        self.assertEqual([], reopened.journal.verify())

    def test_replacement_provenance_failure_does_not_append(self):
        kb = self.kb
        old, second, fresh, other = [parse_one(src, ksf_symbol) for src in
                                     ("f1(a)", "f1(b)", "f2(a)", "f2(b)")]
        kb.accept([old, second])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        for op, args in ((kb.revise, (old.id, fresh)),
                         (kb.split, (old.id, [fresh, other])),
                         (kb.merge_records, ([old.id, second.id], fresh))):
            for provenance in ("invalid", {"bad": object()}, {1: "not a string key"}):
                with self.subTest(op=op.__name__, provenance=provenance):
                    with self.assertRaisesRegex(KSError, "invalid replacement provenance"):
                        op(*args, provenance=provenance)
                    self.assertEqual(head, kb.journal.head)
                    self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
                    self.assertTrue(kb.state.active(old.id))
                    self.assertTrue(kb.state.active(second.id))
                    self.assertNotIn(fresh.id, kb.state.records)
        self.assertEqual([], kb.journal.verify())

    def test_replacement_inference_failure_keeps_original_records(self):
        kb = self.kb
        old, second, fresh, other = [parse_one(src, ksf_symbol) for src in
                                     ("f1(a)", "f1(b)", "f2(a)", "f2(b)")]
        kb.accept([old, second] + [parse_one(src, ksf_symbol) for src in
                                  ("f3(X) :- f2(X)", "f4(X) :- f2(X)")])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        for layer in (kb.auth, kb.full):
            previous_limit = layer.max_items
            layer.max_items = 2
            try:
                for op, args in ((kb.revise, (old.id, fresh)),
                                 (kb.split, (old.id, [fresh, other])),
                                 (kb.merge_records, ([old.id, second.id], fresh))):
                    with self.subTest(op=op.__name__, layer=layer):
                        with self.assertRaisesRegex(KSError, "inference exceeded"):
                            op(*args)
                        self.assertEqual(head, kb.journal.head)
                        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
                        self.assertTrue(kb.state.active(old.id))
                        self.assertTrue(kb.state.active(second.id))
                        self.assertNotIn(fresh.id, kb.state.records)
            finally:
                layer.max_items = previous_limit
        reopened = self.t.reopen()
        self.assertEqual(before, (reopened.auth.snapshot(), reopened.full.snapshot()))
        self.assertEqual([], reopened.journal.verify())

    def test_replacement_removes_old_support_before_adding_successor(self):
        kb = self.kb
        old = parse_one("f1(a)", ksf_symbol)
        fresh = parse_one("not f1(a)", ksf_symbol)
        kb.accept([old])
        kb.auth.max_items = 1
        self.assertIsNone(kb._full)
        result = kb.revise(old.id, fresh)
        self.assertEqual(1, len(result.entries))
        self.assertIsNone(kb._full)
        self.assertFalse(kb.state.active(old.id))
        self.assertTrue(kb.state.active(fresh.id))
        self.assertNotIn(old.assertion.id, kb.auth.items)
        self.assertIn(fresh.assertion.id, kb.auth.items)
        self.assertEqual(kb.auth.snapshot(), self.t.reopen().auth.snapshot())

    def test_revision_cannot_reactivate_an_obsolete_predecessor(self):
        kb = self.kb
        first = parse_one("f1(a)", ksf_symbol)
        second = parse_one("f1(b)", ksf_symbol)
        kb.accept([first])
        kb.revise(first.id, second)
        head = kb.journal.head
        with self.assertRaises(KSError):
            kb.revise(second.id, first)
        self.assertEqual(head, kb.journal.head)
        self.assertFalse(kb.state.active(first.id))
        self.assertTrue(kb.state.active(second.id))
        self.assertEqual([], kb.journal.verify())

    def test_retraction_reports_decision_impact(self):
        kb = self.kb
        kb.accept_text("Linux является бесплатным.")
        kb.accept_text("Решение: перейти на Linux, потому что Linux является бесплатным.")
        fact = parse_one("is_a(linux, бесплатный)", ksf_symbol)
        res = kb.retract(fact.id, reason="ошибка")
        self.assertTrue(any("перейти на Linux" in n for n in res.notes))

    def test_what_if_does_not_write(self):
        kb = self.kb
        kb.accept_text("f1(a).")
        kb.accept_text("f2(X) :- f1(X).")
        n = len(kb.journal.entries())
        d = kb.what_if_retract(parse_one("f1(a)", ksf_symbol).id)
        self.assertEqual(len(d.removed), 2)
        self.assertEqual(len(kb.journal.entries()), n)
        self.assertIn("A:" + parse_one("f2(a)", ksf_symbol).id[2:], kb.auth.items)

    def test_temporal_validity(self):
        self.kb.accept_text("С 2025-01-01 по 2025-06-01 Алекс работает в Google.")
        q = [lit("works_at(алекс, google)")]
        self.assertEqual(self.ans.ask_literals("?", q, at="2025-03-01").status, "PROVEN")
        self.assertEqual(self.ans.ask_literals("?", q, at="2025-07-01").status, "UNKNOWN")

    def test_hypothesis_statuses(self):
        kb = self.kb
        kb.accept_text("Стресс вызывает бессонницу.")
        kb.accept_text("По словам Ивана, кофе вызывает бессонницу.")
        kb.accept_text("По словам Петра, кофе не вызывает бессонницу.")
        kb.accept_text("Шум не вызывает бессонницу.")
        kb.accept_text("По словам Ивана, шум вызывает бессонницу.")
        kb.accept_text("Если X вызывает бессонницу, то X мешает сну.")
        H = HypothesisEngine(kb)
        self.assertEqual(H.evaluate_text("Стресс вызывает бессонницу.").status, "PROVEN")
        self.assertEqual(H.evaluate_text("Кофе вызывает бессонницу.").status, "CONTESTED")
        self.assertEqual(H.evaluate_text("Шум вызывает бессонницу.").status, "REFUTED")  # факт сильнее заявления
        u = H.evaluate_text("Чай вызывает бессонницу.")
        self.assertEqual(u.status, "UNKNOWN")

    def test_missing_premises_for_unknown(self):
        kb = self.kb
        kb.accept_text("Если X является разработчиком и X работает с Python, то X использует Python.")
        kb.accept_text("Алекс является разработчиком.")
        u = HypothesisEngine(kb).evaluate_text("Алекс использует Python.")
        self.assertEqual(u.status, "UNKNOWN")
        self.assertEqual(u.missing_premises[0]["missing"], ["works_with(алекс, python)"])


class ValidationAndSmtTests(unittest.TestCase):
    def setUp(self):
        self.t = TempKB()
        self.kb = self.t.kb

    def tearDown(self):
        self.t.close()

    def test_schema_errors_in_preview(self):
        self.kb.accept_text("Возраст Алекса равен 30.")
        pv = self.kb.preview("Возраст Алекса равен 35.")
        kinds = [d["kind"] for d in pv.options[0]["diagnostics"]]
        self.assertIn("SCHEMA_ERROR", kinds)  # возраст функционален
        pv = self.kb.preview("Возраст Анны равен 500.")
        self.assertTrue(any("outside" in d["message"] for d in pv.options[0]["diagnostics"]))
        pv = self.kb.preview("born_on(алекс, москва).")
        self.assertTrue(any(d["kind"] == "TYPE_ERROR" for d in pv.options[0]["diagnostics"]))

    def test_schema_indices_preserve_diagnostics_and_focus(self):
        from ksys.core.errors import Severity
        from ksys.validation.schema import Schema, Validator
        schema = Schema.from_dict({
            "predicates": {"p": {"arity": 2, "domain": "cat", "range": "cat", "asymmetric": True}},
            "classes": {"cat": {"required": ["score"]}}, "disjoint": [["cat", "dog"]],
        })
        validator = Validator(schema)
        nodes = [parse_one(text, ksf_symbol) for text in
                 ("p(a,b)", "p(b,a)", "is_a(a,cat)", "is_a(b,dog)",
                  "not is_a(b,cat)", "not value(a,score,1)")]
        items = dict(sorted((n.assertion.id, n.assertion) for n in nodes))
        all_diagnostics = validator.validate(items)
        self.assertEqual(4, len(all_diagnostics))
        self.assertEqual(2, sum(d.kind == ErrorKind.TYPE_ERROR for d in all_diagnostics))
        self.assertEqual(1, sum("asymmetric" in d.message for d in all_diagnostics))
        self.assertEqual(1, sum(d.severity == Severity.WARNING for d in all_diagnostics))
        focus = {nodes[0].assertion.id}
        focused = validator.validate(items, focus=focus)
        self.assertTrue(any("range must be cat" in d.message for d in focused))
        self.assertFalse(any("INCOMPLETE" in d.message for d in focused))
        positive = parse_one("value(a,score,1)", ksf_symbol).assertion
        changed = {**items, positive.id: positive}
        self.assertFalse(any("INCOMPLETE" in d.message for d in validator.validate(changed)))
        # Indices must be rebuilt per call: previous validation cannot leak.
        self.assertEqual(all_diagnostics, validator.validate(items))

    def test_asymmetric_schema_all_overlapping_pairs_and_focus(self):
        from ksys.ir.terms import Interval
        from ksys.validation.schema import Schema, Validator
        validator = Validator(Schema.from_dict({"predicates": {"p": {"asymmetric": True}}}))
        forward = parse_one("p(a,b)", ksf_symbol).assertion.with_(
            context="work", interval=Interval("2025-01-01", "2025-06-30"))
        reverse = parse_one("p(b,a)", ksf_symbol).assertion
        overlaps = [reverse.with_(context="work", interval=Interval("2025-01-01", "2025-02-01")),
                    reverse.with_(context="work", interval=Interval("2025-06-30", "2025-07-01"))]
        unrelated = [reverse.with_(context="home"),
                     reverse.with_(context="work", interval=Interval("2025-07-01", None)),
                     reverse.with_(negated=True)]
        items = {a.id: a for a in [forward, *overlaps, *unrelated]}
        expected = {",".join(sorted((forward.id, a.id))) for a in overlaps}
        diagnostics = validator.validate(items)
        self.assertEqual(expected, {d.location for d in diagnostics})
        self.assertEqual(2, len(diagnostics))
        self.assertEqual(diagnostics, validator.validate(dict(reversed(list(items.items())))))
        self.assertEqual(expected, {d.location for d in validator.validate(items, focus={forward.id})})
        for a in overlaps:
            focused = validator.validate(items, focus={a.id})
            self.assertEqual([",".join(sorted((forward.id, a.id)))], [d.location for d in focused])
        self.assertEqual([], validator.validate(items, focus={a.id for a in unrelated}))
        loop = parse_one("p(a,a)", ksf_symbol).assertion
        self.assertEqual([loop.id], [d.location for d in validator.validate({loop.id: loop})])

    def test_schema_type_checks_respect_context_and_interval(self):
        from ksys.core.errors import Severity
        from ksys.ir.terms import Interval
        from ksys.validation.schema import Schema, Validator
        validator = Validator(Schema.from_dict({
            "predicates": {"p": {"arity": 2, "domain": "cat", "range": "cat"}},
            "disjoint": [["cat", "dog"]],
        }))
        relation = parse_one("p(a,b)", ksf_symbol).assertion.with_(
            context="work", interval=Interval("2025-01-01", "2025-06-30"))
        cat_a = parse_one("is_a(a,cat)", ksf_symbol).assertion
        cat_b = parse_one("is_a(b,cat)", ksf_symbol).assertion
        dog = parse_one("is_a(a,dog)", ksf_symbol).assertion
        irrelevant = [dog.with_(context="home"),
                      dog.with_(context="work", interval=Interval("2024-01-01", "2024-12-31")),
                      dog.with_(negated=True)]
        items = {a.id: a for a in [relation, cat_a, cat_b, *irrelevant]}
        self.assertEqual([], validator.validate(items, focus={relation.id}))
        for relevant in (dog, dog.with_(context="work", interval=Interval("2025-06-30", "2025-07-01"))):
            diagnostics = validator.validate({**items, relevant.id: relevant}, focus={relation.id})
            self.assertEqual(1, len(diagnostics))
            self.assertEqual(ErrorKind.TYPE_ERROR, diagnostics[0].kind)
            self.assertEqual(Severity.ERROR, diagnostics[0].severity)
        # Non-overlapping type evidence is unknown, not false.
        unknown = cat_a.with_(context="home")
        diagnostics = validator.validate({relation.id: relation, cat_b.id: cat_b, unknown.id: unknown})
        self.assertEqual(1, len(diagnostics))
        self.assertEqual(ErrorKind.UNKNOWN_ENTITY, diagnostics[0].kind)
        self.assertEqual(Severity.INFO, diagnostics[0].severity)

    def test_reviewed_batch_rejects_new_asymmetry_with_old_fact(self):
        kb = self.kb
        kb.add_schema({"predicates": {"p": {"arity": 2, "asymmetric": True}}})
        kb.accept([parse_one("p(a,b)", ksf_symbol)])
        head = kb.journal.head
        before = (kb.auth.snapshot(), kb.full.snapshot())
        items = [{"node": parse_one(text, ksf_symbol), "role": "fact",
                  "provenance": {"source_type": "synthetic"}}
                 for text in ("p(b,a)", "f1(a)")]
        with self.assertRaisesRegex(KSError, "asymmetric"):
            kb.batch_accept_reviewed(items)
        self.assertEqual(head, kb.journal.head)
        self.assertEqual(before, (kb.auth.snapshot(), kb.full.snapshot()))
        self.assertEqual([], kb.journal.verify())

    def test_schema_indices_large_synthetic_graph(self):
        from ksys.ir.nodes import Assertion
        from ksys.ir.terms import Atom, sym
        from ksys.validation.schema import Schema, Validator
        from unittest.mock import patch
        schema = Schema.from_dict({
            "predicates": {"p": {"arity": 2, "domain": "cat", "range": "cat", "asymmetric": True}},
            "classes": {"cat": {"required": ["score"]}},
        })
        validator = Validator(schema)
        items = {}
        def add(pred, *args):
            a = Assertion(Atom(pred, tuple(sym(x) for x in args)))
            items[a.id] = a
        for i in range(5000):
            left, right = f"a{i}", f"b{i}"
            add("is_a", left, "cat")
            add("is_a", right, "cat")
            add("score", left)
            add("score", right)
            add("p", left, right)
        self.assertEqual(25_000, len(items))
        # A domain/range lookup may no longer invoke a full per-entity scan.
        with patch.object(validator, "types_of", side_effect=AssertionError("full type scan")):
            self.assertEqual([], validator.validate(items))
        reverse = Assertion(Atom("p", (sym("b0"), sym("a0"))))
        items[reverse.id] = reverse
        diagnostics = validator.validate(dict(sorted(items.items())))
        self.assertEqual(1, len(diagnostics))
        self.assertIn("asymmetric", diagnostics[0].message)

    def test_custom_constraint(self):
        self.kb.accept_text('constraint "никто не моложе нуля": :- value(X, возраст, A), A < 0.')
        pv = self.kb.preview("value(алекс, возраст, -1).")
        self.assertTrue(any("никто не моложе нуля" in d["message"] for d in pv.options[0]["diagnostics"]))

    def test_smt_numeric_contradiction_and_entailment(self):
        kb = self.kb
        kb.accept_text("Возраст Алекса больше 40.")
        kb.accept_text('attr_cmp(анна, возраст, ">", алекс, возраст).')
        r = smt.entails(kb.auth, "ан", "возраст", ">", 40)
        if smt.available():
            self.assertEqual(r["status"], "PROVEN")
            kb.accept_text("Возраст Анны равен 30.")
            c = smt.consistency(kb.auth)
            self.assertEqual(c["status"], "UNSAT")
            self.assertEqual(len(c["core"]), 3)
        else:
            self.assertEqual(r["error"], "SMT_UNAVAILABLE")


class VersioningTests(unittest.TestCase):
    def test_replay_is_deterministic_and_incremental_equals_full(self):
        t = TempKB()
        kb = t.kb
        kb.accept_text("#transitive part_of.")
        for i in range(5):
            kb.accept_text(f"part_of(n{i}, n{i + 1}).")
        kb.retract(parse_one("part_of(n2, n3)", ksf_symbol).id)
        kb.accept_text("part_of(n2, n3).")
        reopened = t.reopen()
        self.assertEqual(kb.auth.snapshot(), reopened.auth.snapshot())
        self.assertEqual(json.dumps({k: r.to_dict() for k, r in kb.state.records.items()}, sort_keys=True),
                         json.dumps({k: r.to_dict() for k, r in reopened.state.records.items()}, sort_keys=True))
        t.close()

    def test_history_at_commit(self):
        t = TempKB()
        kb = t.kb
        e1 = kb.accept_text("f(a).").entries[0]
        kb.accept_text("f(b).")
        past = t.reopen(at=e1.id)
        self.assertEqual(len(past.state.authoritative()), 1)
        with self.assertRaises(KSError):
            past.accept_text("f(c).")
        t.close()

    def test_empty_note_roundtrips_without_hash_mismatch(self):
        t = TempKB()
        self.addCleanup(t.close)
        entry = t.kb.accept_text("f(a).", note="").entries[0]
        self.assertEqual("", entry.note)
        reopened = t.reopen()
        self.assertEqual("", reopened.journal.entries()[0].note)
        self.assertEqual([], reopened.journal.verify())

    def test_malformed_journal_never_caches_partial_prefix(self):
        from ksys.store.journal import Journal
        t = TempKB()
        self.addCleanup(t.close)
        t.kb.accept_text("f(a).")
        path = t.ws.journal_path
        valid = path.read_bytes()
        for suffix in (b"{broken\n", b"[]\n", b"null\n", b"\xff\n"):
            with self.subTest(suffix=suffix):
                path.write_bytes(valid + suffix)
                journal = Journal(path, t.clock)
                for attempt in (journal.entries, journal.entries,
                                lambda: journal.append("label", {"key": "a", "label": "A"})):
                    with self.assertRaises(KSError) as exc:
                        attempt()
                    self.assertEqual(ErrorKind.JOURNAL_ERROR, exc.exception.kind)
                self.assertEqual(valid + suffix, path.read_bytes())
                path.write_bytes(valid)
                self.assertEqual(1, len(journal.entries()))
                self.assertEqual([], journal.verify())

    def test_read_only_missing_journal_can_be_initialized_before_append(self):
        from ksys.store.journal import Journal
        t = TempKB()
        self.addCleanup(t.close)
        path = t.ws.journal_path
        path.unlink()
        journal = Journal(path, t.clock)
        self.assertIsNone(journal.head)
        self.assertFalse(path.exists())
        t.ws.init()
        self.assertEqual(b"", path.read_bytes())
        event = journal.append("label", {"key": "a", "label": "A"})
        self.assertEqual(1, event.seq)
        self.assertIsNone(event.prev)
        t.ws.init()
        fresh = Journal(path, t.clock)
        self.assertEqual([event], fresh.entries())
        self.assertEqual([], fresh.verify())

    def test_missing_journal_snapshot_rejects_nonempty_creation(self):
        from ksys.store.journal import Journal
        t = TempKB()
        self.addCleanup(t.close)
        path = t.ws.journal_path
        path.unlink()
        stale = Journal(path, t.clock)
        self.assertIsNone(stale.head)
        writer = Journal(path, t.clock)
        writer.append("label", {"key": "a", "label": "A"})
        before = path.read_bytes()
        with self.assertRaisesRegex(KSError, "journal changed since read"):
            stale.append("label", {"key": "b", "label": "B"})
        self.assertEqual(before, path.read_bytes())

    def test_existing_empty_journal_snapshot_rejects_replacement(self):
        from ksys.store.journal import Journal
        t = TempKB()
        self.addCleanup(t.close)
        path = t.ws.journal_path
        journal = Journal(path, t.clock)
        self.assertIsNone(journal.head)
        replacement = path.with_name("replacement.jsonl")
        replacement.write_bytes(b"")
        replacement.replace(path)
        with self.assertRaisesRegex(KSError, "journal changed since read"):
            journal.append("label", {"key": "a", "label": "A"})
        self.assertEqual(b"", path.read_bytes())

    def test_stale_writer_rejected_without_appending(self):
        t = TempKB()
        self.addCleanup(t.close)
        stale = t.reopen()
        t.kb.accept_text("f(a).")
        before = t.ws.journal_path.read_bytes()
        with self.assertRaisesRegex(KSError, "journal changed since read"):
            stale.accept_text("f(b).")
        self.assertEqual({}, stale.state.records)
        self.assertEqual(before, t.ws.journal_path.read_bytes())
        fresh = t.reopen()
        fresh.accept_text("f(b).")
        self.assertEqual(2, len(fresh.journal.entries()))
        self.assertEqual([], t.reopen().journal.verify())

    def test_unterminated_valid_record_is_readable_but_not_appendable(self):
        t = TempKB()
        self.addCleanup(t.close)
        t.kb.accept_text("f(a).")
        path = t.ws.journal_path
        before = path.read_bytes().rstrip(b"\n")
        path.write_bytes(before)
        reopened = t.reopen()
        self.assertEqual([], reopened.journal.verify())
        with self.assertRaisesRegex(KSError, "missing final newline"):
            reopened.accept_text("f(b).")
        self.assertEqual(before, path.read_bytes())
        self.assertEqual(1, len(reopened.state.records))

    def test_tampering_is_detected(self):
        t = TempKB()
        t.kb.accept_text("f(a).")
        p = t.ws.journal_path
        p.write_text(p.read_text(encoding="utf-8").replace('"f"', '"g"'), encoding="utf-8")
        reopened = t.reopen()
        self.assertTrue(any(d.kind == ErrorKind.JOURNAL_ERROR for d in reopened.journal.verify()))
        t.close()


if __name__ == "__main__":
    unittest.main()
