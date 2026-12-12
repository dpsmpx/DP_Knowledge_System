"""Stage 17: required properties respect the scope of positive evidence."""
import unittest

from ksys.core.errors import Severity
from ksys.ir.nodes import Assertion
from ksys.ir.terms import Atom, Interval, sym, num
from ksys.validation.schema import Schema, Validator


class RequiredPropertyScopeTest(unittest.TestCase):
    def setUp(self):
        self.validator = Validator(Schema.from_dict({
            "classes": {"person": {"required": ["age", "works_with"]}},
            "predicates": {"works_with": {"arity": 2}},
        }))
        self.membership = Assertion(Atom("is_a", (sym("alice"), sym("person"))),
                                    context="work",
                                    interval=Interval("2026-01-01", "2026-01-31"))

    def age(self, **kwargs):
        return Assertion(Atom("value", (sym("alice"), sym("age"), num(30))), **kwargs)

    def works(self, **kwargs):
        return Assertion(Atom("works_with", (sym("alice"), sym("bob"))), **kwargs)

    def incomplete(self, *properties):
        items = {a.id: a for a in (self.membership, *properties)}
        diagnostics = self.validator.validate(items, focus={self.membership.id})
        self.assertTrue(all(d.severity == Severity.WARNING for d in diagnostics))
        return {d.message.split(" has no ")[1].split(" ")[0] for d in diagnostics}

    def test_unrelated_context_and_disjoint_time_do_not_satisfy(self):
        self.assertEqual(self.incomplete(
            self.age(context="home"),
            self.works(context="work", interval=Interval("2026-02-01", None)),
        ), {"age", "works_with"})

    def test_global_and_touching_boundary_satisfy(self):
        self.assertEqual(self.incomplete(
            self.age(),
            self.works(context="work", interval=Interval("2026-01-31", "2026-02-01")),
        ), set())

    def test_negated_properties_do_not_satisfy(self):
        self.assertEqual(self.incomplete(
            self.age(negated=True), self.works(negated=True),
        ), {"age", "works_with"})

    def test_focus_still_uses_all_evidence_and_no_stale_index(self):
        self.assertEqual(self.incomplete(self.age(), self.works()), set())
        self.assertEqual(self.incomplete(self.age()), {"works_with"})
        self.assertEqual(self.incomplete(), {"age", "works_with"})


if __name__ == "__main__":
    unittest.main()
