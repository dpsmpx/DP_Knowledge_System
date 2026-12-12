"""Stage 17: explicitly disjoint classes cannot coexist in one scope."""
import unittest
from unittest.mock import patch

from ksys.core.errors import ErrorKind, Severity
from ksys.ir.nodes import Assertion
from ksys.ir.terms import Atom, Interval, sym
from ksys.validation import schema
from ksys.validation.schema import Schema, Validator


class DisjointMembershipTest(unittest.TestCase):
    def setUp(self):
        self.validator = Validator(Schema.from_dict({
            "disjoint": [["cat", "dog"], ["dog", "cat"]],
        }))

    def member(self, cls, entity="alice", **kwargs):
        return Assertion(Atom("is_a", (sym(entity), sym(cls))), **kwargs)

    def errors(self, assertions, focus=None):
        items = {a.id: a for a in assertions}
        return self.validator.validate(items, focus=focus)

    def test_direct_conflict_without_domain_range_rules(self):
        a, b = self.member("cat"), self.member("dog")
        expected = self.errors([a, b])
        self.assertEqual(len(expected), 1)
        self.assertEqual(expected[0].kind, ErrorKind.SCHEMA_ERROR)
        self.assertEqual(expected[0].severity, Severity.ERROR)
        self.assertEqual(expected[0].location, ",".join(sorted((a.id, b.id))))
        for focus in (None, {a.id}, {b.id}, {a.id, b.id}):
            self.assertEqual(self.errors([b, a], focus), expected)
        self.assertEqual(self.errors([a, b], set()), [])

    def test_different_entities_contexts_dates_and_negative_memberships(self):
        a = self.member("cat", context="work", interval=Interval("2026-01-01", "2026-01-31"))
        others = [self.member("dog", entity="bob"),
                  self.member("dog", context="home"),
                  self.member("dog", interval=Interval("2026-02-01", None)),
                  self.member("dog", negated=True),
                  self.member("bird")]
        self.assertEqual(self.errors([a, *others], {a.id}), [])

    def test_global_context_and_inclusive_boundary(self):
        a = self.member("cat", interval=Interval(None, "2026-01-31"))
        b = self.member("dog", context="work", interval=Interval("2026-01-31", None))
        self.assertEqual(len(self.errors([a, b])), 1)

    def test_index_does_not_compare_unrelated_entities(self):
        a = self.member("cat")
        b = self.member("dog")
        unrelated = [self.member("dog", entity=f"entity_{i}") for i in range(1000)]
        with patch.object(schema, "_overlap", wraps=schema._overlap) as overlap:
            self.assertEqual(len(self.errors([a, b, *unrelated], {a.id})), 1)
            self.assertEqual(overlap.call_count, 1)


if __name__ == "__main__":
    unittest.main()
