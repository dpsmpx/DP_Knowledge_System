"""Stage 17: malformed class assertions cannot supply type evidence."""
import unittest

from ksys.core.errors import ErrorKind, Severity
from ksys.ir.nodes import Assertion
from ksys.ir.terms import Atom, num, string, sym
from ksys.validation.schema import Schema, Validator


class MembershipShapeTest(unittest.TestCase):
    def setUp(self):
        self.validator = Validator(Schema.from_dict({
            "predicates": {
                "is_a": {"arity": 2, "args": ["entity", "class"]},
                "treats": {"arity": 2, "domain": "doctor", "range": "patient"},
            },
            "classes": {"doctor": {"required": ["license"]}},
            "disjoint": [["doctor", "machine"]],
        }))
        self.alice = sym("alice")
        self.bob = sym("bob")
        self.doctor = sym("doctor")
        self.machine = sym("machine")
        self.relation = Assertion(Atom("treats", (self.alice, self.bob)))

    def member(self, *args, **kwargs):
        return Assertion(Atom("is_a", args), **kwargs)

    def validate(self, *assertions, focus=None):
        items = {a.id: a for a in assertions}
        return self.validator.validate(items, focus=focus)

    def test_types_of_skips_unary_ternary_non_symbol_and_negative(self):
        assertions = [self.member(self.alice),
                      self.member(self.alice, self.doctor, self.bob),
                      self.member(self.alice, string("doctor")),
                      self.member(self.alice, self.machine, negated=True),
                      self.member(self.alice, sym("person"))]
        self.assertEqual(self.validator.types_of(self.alice, assertions), {"person"})

    def test_invalid_type_cannot_satisfy_domain(self):
        malformed = self.member(self.alice, self.doctor, self.bob)
        findings = self.validate(self.relation, malformed, focus={self.relation.id})
        self.assertEqual(len(findings), 2)
        self.assertTrue(all(d.kind == ErrorKind.UNKNOWN_ENTITY and
                            d.severity == Severity.INFO for d in findings))

    def test_invalid_type_cannot_create_disjoint_domain_error(self):
        malformed = self.member(self.alice, self.machine, self.bob)
        findings = self.validate(self.relation, malformed, focus={self.relation.id})
        self.assertFalse(any(d.severity == Severity.ERROR for d in findings))
        valid = self.member(self.alice, self.machine)
        findings = self.validate(self.relation, valid, focus={self.relation.id})
        self.assertTrue(any(d.kind == ErrorKind.TYPE_ERROR for d in findings))

    def test_invalid_membership_keeps_own_shape_error_without_required_warning(self):
        malformed = [self.member(self.alice),
                     self.member(self.alice, self.doctor, self.bob),
                     self.member(num(1), self.doctor),
                     self.member(self.alice, string("doctor"))]
        for assertion in malformed:
            with self.subTest(assertion=assertion.key()):
                findings = self.validate(assertion)
                self.assertTrue(findings)
                self.assertTrue(all(d.severity == Severity.ERROR for d in findings))
        valid = self.member(self.alice, self.doctor)
        findings = self.validate(valid)
        self.assertEqual(len(findings), 1)
        self.assertEqual(findings[0].severity, Severity.WARNING)
        self.assertIn("INCOMPLETE", findings[0].message)


if __name__ == "__main__":
    unittest.main()
