"""Stage 17: stable and focused functional-property diagnostics."""
import unittest
from unittest.mock import patch

from ksys.ir.nodes import Assertion
from ksys.ir.terms import Atom, Interval, num, sym
from ksys.validation import schema
from ksys.validation.schema import Schema, Validator


class FunctionalDiagnosticsTest(unittest.TestCase):
    def setUp(self):
        self.validator = Validator(Schema.from_dict({
            "attributes": {"age": {"datatype": "number", "functional": True}},
        }))

    def age(self, value, **kwargs):
        return Assertion(Atom("value", (sym("alice"), sym("age"), num(value))), **kwargs)

    def errors(self, assertions, focus=None):
        items = {a.id: a for a in assertions}
        return sorted((d.location, d.message) for d in self.validator.validate(items, focus=focus))

    def test_insertion_order_and_both_focus_endpoints(self):
        first, second = self.age(30), self.age(31)
        expected = self.errors([first, second])
        self.assertEqual(len(expected), 1)
        self.assertEqual(expected[0][0], ",".join(sorted([first.id, second.id])))
        for focus in (None, {first.id}, {second.id}, {first.id, second.id}):
            self.assertEqual(self.errors([second, first], focus), expected)

    def test_focused_pairs_match_full_subset_without_duplicates(self):
        assertions = [self.age(i) for i in range(5)]
        focus = {assertions[0].id, assertions[3].id}
        full = self.errors(assertions)
        expected = [entry for entry in full if set(entry[0].split(",")) & focus]
        self.assertEqual(len(expected), 7)
        self.assertEqual(self.errors(list(reversed(assertions)), focus), expected)
        self.assertEqual(self.errors(assertions, set()), [])

    def test_focus_avoids_unrelated_overlap_comparisons(self):
        assertions = [self.age(i) for i in range(1000)]
        with patch.object(schema, "_overlap", wraps=schema._overlap) as overlap:
            result = self.errors(assertions, {assertions[0].id})
            self.assertEqual(len(result), 999)
            self.assertEqual(overlap.call_count, 999)

    def test_nonoverlapping_equal_and_negative_values_do_not_conflict(self):
        first = self.age(30, context="work", interval=Interval("2026-01-01", "2026-01-31"))
        others = [self.age(31, context="home"),
                  self.age(31, interval=Interval("2026-02-01", None)),
                  self.age(30), self.age(32, negated=True)]
        self.assertEqual(self.errors([first, *others], {first.id}), [])


if __name__ == "__main__":
    unittest.main()
