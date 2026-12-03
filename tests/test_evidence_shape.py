"""Stage 17: invalid predicate shapes cannot act as relational evidence."""
import unittest

from ksys.core.errors import Severity
from ksys.ir.nodes import Assertion
from ksys.ir.terms import Atom, num, string, sym
from ksys.validation.schema import Schema, Validator


class EvidenceShapeTest(unittest.TestCase):
    def setUp(self):
        self.validator = Validator(Schema.from_dict({
            "predicates": {
                "is_a": {"arity": 2, "args": ["entity", "class"]},
                "license": {"arity": 2, "args": ["entity", "entity"]},
                "parent": {"arity": 2, "args": ["entity", "entity"], "functional": True},
                "precedes": {"arity": 2, "args": ["entity", "entity"], "asymmetric": True},
                "value": {"arity": 3, "args": ["entity", "class", "any"]},
            },
            "attributes": {"age": {"functional": True, "datatype": "number"}},
            "classes": {"doctor": {"required": ["license", "age"]}},
        }))
        self.alice, self.bob, self.carol = map(sym, ("alice", "bob", "carol"))

    def fact(self, predicate, *args):
        return Assertion(Atom(predicate, args))

    def findings(self, *assertions, focus=None):
        items = {a.id: a for a in assertions}
        return self.validator.validate(items, focus=focus)

    def test_invalid_license_does_not_satisfy_requirement(self):
        cls = self.fact("is_a", self.alice, sym("doctor"))
        malformed = self.fact("license", self.alice)
        invalid_type = self.fact("license", self.alice, num(1))
        age = self.fact("value", self.alice, sym("age"), num(30))
        findings = self.findings(cls, malformed, invalid_type, age, focus={cls.id})
        self.assertEqual(len(findings), 1)
        self.assertEqual(findings[0].severity, Severity.WARNING)
        self.assertIn("no license", findings[0].message)
        valid = self.fact("license", self.alice, self.bob)
        self.assertEqual(self.findings(cls, valid, age, focus={cls.id}), [])

    def test_string_attribute_does_not_supply_symbolic_property(self):
        cls = self.fact("is_a", self.alice, sym("doctor"))
        bad = self.fact("value", self.alice, string("age"), num(30))
        license = self.fact("license", self.alice, self.bob)
        findings = self.findings(cls, bad, license, focus={cls.id})
        self.assertEqual(len(findings), 1)
        self.assertIn("no age", findings[0].message)

    def test_malformed_functional_relation_does_not_conflict(self):
        valid = self.fact("parent", self.alice, self.bob)
        for malformed in (self.fact("parent", self.alice),
                          self.fact("parent", self.alice, num(2)),
                          self.fact("parent", self.alice, self.bob, self.carol)):
            with self.subTest(assertion=malformed.key()):
                self.assertEqual(self.findings(valid, malformed, focus={valid.id}), [])
                findings = self.findings(valid, malformed)
                self.assertEqual(len(findings), 1)
                self.assertEqual(findings[0].location, malformed.id)
        conflict = self.fact("parent", self.alice, self.carol)
        self.assertEqual(len(self.findings(valid, conflict)), 1)

    def test_invalid_reverse_edges_do_not_create_asymmetry_error(self):
        a = self.fact("precedes", self.alice, num(1))
        b = self.fact("precedes", num(1), self.alice)
        findings = self.findings(a, b)
        self.assertEqual(len(findings), 2)
        self.assertEqual({d.location for d in findings}, {a.id, b.id})
        self.assertTrue(all(d.severity == Severity.ERROR for d in findings))
        c = self.fact("precedes", self.alice, self.bob)
        d = self.fact("precedes", self.bob, self.alice)
        self.assertEqual(len(self.findings(c, d)), 1)


if __name__ == "__main__":
    unittest.main()
