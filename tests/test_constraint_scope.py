"""Stage 17: denial constraints require a common premise scope."""
import unittest

from ksys.core.errors import Severity
from ksys.inference.engine import Engine
from ksys.ir.nodes import Assertion
from ksys.ir.terms import Atom, Interval, sym
from ksys.validation.schema import Schema, Validator, constraint_violations


class ConstraintScopeTest(unittest.TestCase):
    def setUp(self):
        self.schema = Schema.from_dict({
            "constraints": ['constraint "exclusive": :- active(X), blocked(X).'],
        })
        self.constraint = self.schema.constraints[0]

    def fact(self, predicate, **kwargs):
        return Assertion(Atom(predicate, (sym("alice"),)), **kwargs)

    def errors(self, assertions, focus=None):
        items = {a.id: a for a in assertions}
        engine = Engine.from_items(items)
        return constraint_violations(self.constraint, engine, focus)

    def test_incompatible_contexts_do_not_violate(self):
        first = self.fact("active", context="work")
        second = self.fact("blocked", context="home")
        self.assertEqual(self.errors([first, second]), [])
        self.assertEqual(self.errors([first, second], {second.id}), [])

    def test_disjoint_intervals_do_not_violate(self):
        first = self.fact("active", interval=Interval(None, "2026-01-30"))
        second = self.fact("blocked", interval=Interval("2026-01-31", None))
        self.assertEqual(self.errors([first, second]), [])

    def test_global_context_and_closed_interval_boundary(self):
        first = self.fact("active", interval=Interval(None, "2026-01-31"))
        second = self.fact("blocked", context="work", interval=Interval("2026-01-31", None))
        expected = self.errors([first, second])
        self.assertEqual(len(expected), 1)
        self.assertEqual(expected[0].severity, Severity.ERROR)
        self.assertEqual(expected[0].location, first.id + "," + second.id)
        self.assertEqual(self.errors([second, first], {second.id}), expected)
        self.assertEqual(self.errors([first, second], set()), [])
        items = {a.id: a for a in (first, second)}
        self.assertEqual(Validator(self.schema).validate(items, Engine.from_items(items)), expected)

    def test_three_premises_must_share_one_scope(self):
        constraint = Schema.from_dict({
            "constraints": ['constraint "three": :- active(X), blocked(X), ready(X).'],
        }).constraints[0]
        first = self.fact("active", context="work")
        second = self.fact("blocked")
        third = self.fact("ready", context="home")
        items = {a.id: a for a in (first, second, third)}
        self.assertEqual(constraint_violations(constraint, Engine.from_items(items)), [])
        third = self.fact("ready", context="work")
        items = {a.id: a for a in (first, second, third)}
        self.assertEqual(len(constraint_violations(constraint, Engine.from_items(items))), 1)


if __name__ == "__main__":
    unittest.main()
