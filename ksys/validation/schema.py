"""SHACL-подобная проверка структуры знаний.

Схема (JSON) описывает предикаты и атрибуты:
    predicates: {p: {arity, args: [тип…], domain, range, functional, irreflexive, asymmetric, symmetric}}
    attributes: {атрибут: {datatype, min, max, functional, enum}}      # для value(s, атрибут, v)
    classes:    {класс: {required: [атрибут/предикат…]}}
    disjoint:   [[класс, класс], …]
    constraints: ["constraint \"сообщение\": :- тело.", …]             # пользовательские запреты (KSF)
Типы аргументов: entity | class | number | date | string | literal | any.

Открытый мир: отсутствие сведений — не ошибка. «Обязательное свойство отсутствует»
и «тип сущности неизвестен» — предупреждения (INCOMPLETE/UNKNOWN_ENTITY), а не нарушения.
Нарушение — только при наличии противоречащих сведений (лишнее значение, тип из
непересекающегося класса, значение вне диапазона…).
"""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path

from ..core.errors import Diagnostic, ErrorKind, Severity
from ..ir.ksf import parse_ksf
from ..ir.nodes import Assertion, Constraint
from ..ir.terms import DATE, NUM, STR, SYM, Const
from ..semantics.normalize import ksf_symbol

TYPE_OK = {
    "entity": lambda c: c.kind == SYM, "class": lambda c: c.kind == SYM, "number": lambda c: c.kind == NUM,
    "date": lambda c: c.kind == DATE, "string": lambda c: c.kind == STR,
    "literal": lambda c: c.kind in (NUM, DATE, STR), "any": lambda c: True,
}


@dataclass
class Schema:
    predicates: dict = field(default_factory=dict)
    attributes: dict = field(default_factory=dict)
    classes: dict = field(default_factory=dict)
    disjoint: list = field(default_factory=list)
    constraints: list = field(default_factory=list)

    @staticmethod
    def from_dict(d: dict) -> "Schema":
        s = Schema()
        s.merge(d)
        return s

    def merge(self, d: dict) -> "Schema":
        for p, spec in (d.get("predicates") or {}).items():
            self.predicates.setdefault(p, {}).update(spec)
        for a, spec in (d.get("attributes") or {}).items():
            spec = dict(spec)
            if "enum" in spec:
                spec["enum"] = [ksf_symbol(v) if isinstance(v, str) else v for v in spec["enum"]]
            self.attributes.setdefault(ksf_symbol(a), {}).update(spec)
        for c, spec in (d.get("classes") or {}).items():
            spec = dict(spec)
            spec["required"] = [ksf_symbol(x) if x not in self.predicates else x for x in spec.get("required", [])]
            self.classes.setdefault(ksf_symbol(c), {}).update(spec)
        for a, b in d.get("disjoint") or []:
            self.disjoint.append((ksf_symbol(a), ksf_symbol(b)))
        for src in d.get("constraints") or []:
            for item in parse_ksf(src, ksf_symbol):
                if isinstance(item, Constraint):
                    self.constraints.append(item)
        return self

    @staticmethod
    def load(paths) -> "Schema":
        s = Schema()
        for p in paths:
            s.merge(json.loads(Path(p).read_text(encoding="utf-8")))
        return s


def _overlap(a: Assertion, b: Assertion) -> bool:
    ctx_ok = a.context is None or b.context is None or a.context == b.context
    return ctx_ok and a.interval.intersect(b.interval) is not None


def _positive_membership(a: Assertion) -> bool:
    """Only a well-formed positive binary is_a can supply class evidence."""
    args = a.atom.args
    return (not a.negated and a.atom.predicate == "is_a" and len(args) == 2
            and args[0].kind == SYM and args[1].kind == SYM)


class Validator:
    def __init__(self, schema: Schema):
        self.schema = schema

    def types_of(self, entity: Const, items) -> set:
        return {a.atom.args[1].value for a in items
                if _positive_membership(a) and a.atom.args[0] == entity}

    def _disjoint(self, c1: str, c2: str) -> bool:
        return (c1, c2) in self.schema.disjoint or (c2, c1) in self.schema.disjoint

    def validate(self, items: dict, engine=None, focus: set | None = None) -> list[Diagnostic]:
        """items: aid → Assertion. focus: проверять только эти aid (кандидаты), но с учётом всех items."""
        out: list[Diagnostic] = []
        sch = self.schema
        all_items = list(items.items())
        check = [(aid, a) for aid, a in all_items if focus is None or aid in focus]
        # Invalid shapes still receive their own diagnostics below, but
        # must not supply evidence or participate in relational constraints.
        def structurally_valid(a):
            p, args = a.atom.predicate, a.atom.args
            spec = sch.predicates.get(p, {})
            if "arity" in spec and len(args) != spec["arity"]:
                return False
            if any(not TYPE_OK.get(t, TYPE_OK["any"])(arg)
                   for t, arg in zip(spec.get("args", ()), args)):
                return False
            if p == "is_a":
                return len(args) == 2 and all(arg.kind == SYM for arg in args)
            if p == "value":
                return len(args) == 3 and args[0].kind == SYM and args[1].kind == SYM
            return True

        positive = [(aid, a) for aid, a in all_items
                    if not a.negated and structurally_valid(a)]
        positive_check = [(aid, a) for aid, a in positive if focus is None or aid in focus]
        # Ephemeral indices over ALL items, not just focus: old facts must
        # still participate in candidate checks. Do not cache across calls.
        needs_types = any(spec.get("domain") or spec.get("range")
                          for spec in sch.predicates.values())
        required = {req for spec in sch.classes.values()
                    for req in spec.get("required", [])}
        asymmetric = {p for p, spec in sch.predicates.items() if spec.get("asymmetric")}
        disjoint_classes: dict[str, set[str]] = {}
        for left, right in sch.disjoint:
            disjoint_classes.setdefault(left, set()).add(right)
            disjoint_classes.setdefault(right, set()).add(left)
        memberships: dict[tuple[Const, str], list[tuple[str, Assertion]]] = {}
        types: dict[Const, list[Assertion]] = {}
        properties: dict[tuple[Const, str], list[Assertion]] = {}
        edges: dict[tuple, list] = {}
        for aid, a in positive:
            p, args = a.atom.predicate, a.atom.args
            if (needs_types or disjoint_classes) and _positive_membership(a):
                if needs_types:
                    types.setdefault(args[0], []).append(a)
                if args[1].value in disjoint_classes:
                    memberships.setdefault((args[0], args[1].value), []).append((aid, a))
            if p in required:
                properties.setdefault((args[0], p), []).append(a)
            if p == "value" and len(args) == 3 and args[1].value in required:
                properties.setdefault((args[0], args[1].value), []).append(a)
            if p in asymmetric and len(args) == 2:
                edges.setdefault((p, args), []).append((aid, a))
        for aid, a in check:
            p = a.atom.predicate
            spec = sch.predicates.get(p)
            if spec:
                if "arity" in spec and spec["arity"] != a.atom.arity:
                    out.append(Diagnostic(ErrorKind.SCHEMA_ERROR,
                                          f"{p} expects {spec['arity']} arguments, got {a.atom.arity}", location=aid))
                    continue
                for i, (t, arg) in enumerate(zip(spec.get("args", []), a.atom.args)):
                    if not TYPE_OK.get(t, TYPE_OK["any"])(arg):
                        out.append(Diagnostic(ErrorKind.TYPE_ERROR,
                                              f"{p}: argument {i + 1} must be {t}, got {arg.kind} {arg.key()}",
                                              location=aid))
                if not a.negated and structurally_valid(a):
                    for role, idx in (("domain", 0), ("range", 1)):
                        cls = spec.get(role)
                        if cls and idx < a.atom.arity and a.atom.args[idx].kind == SYM:
                            # A type is relevant only where its scope overlaps
                            # the relation; absence of evidence stays open-world.
                            known = {t.atom.args[1].value
                                     for t in types.get(a.atom.args[idx], ())
                                     if _overlap(a, t)}
                            incompatible = sorted(k for k in known if self._disjoint(k, cls))
                            if incompatible:
                                # Keep the error tied to the incompatible evidence.
                                # Unrelated type additions must not turn a historical
                                # diagnostic into a new error in batch preflight.
                                out.append(Diagnostic(ErrorKind.TYPE_ERROR,
                                                      f"{p}: {role} must be {cls}, but {a.atom.args[idx].key()} "
                                                      f"is {incompatible}", location=aid))
                            elif cls not in known:
                                out.append(Diagnostic(ErrorKind.UNKNOWN_ENTITY,
                                                      f"{p}: {role} {cls} expected; type of {a.atom.args[idx].key()} unknown",
                                                      Severity.INFO, aid))
                    if spec.get("irreflexive") and a.atom.arity == 2 and a.atom.args[0] == a.atom.args[1]:
                        out.append(Diagnostic(ErrorKind.SCHEMA_ERROR, f"{p} is irreflexive", location=aid))
            if p == "value" and not a.negated and structurally_valid(a):
                attr = a.atom.args[1].value
                aspec = sch.attributes.get(attr)
                if aspec:
                    v = a.atom.args[2]
                    dt = aspec.get("datatype")
                    if dt and not TYPE_OK.get(dt, TYPE_OK["any"])(v):
                        out.append(Diagnostic(ErrorKind.TYPE_ERROR, f"attribute {attr} must be {dt}, got {v.key()}",
                                              location=aid))
                    elif v.kind == NUM:
                        if "min" in aspec and v.number < aspec["min"] or "max" in aspec and v.number > aspec["max"]:
                            out.append(Diagnostic(ErrorKind.SCHEMA_ERROR,
                                                  f"attribute {attr}={v.key()} outside [{aspec.get('min')}, {aspec.get('max')}]",
                                                  location=aid))
                    if "enum" in aspec and v.value not in aspec["enum"]:
                        out.append(Diagnostic(ErrorKind.SCHEMA_ERROR,
                                              f"attribute {attr}={v.key()} not in {aspec['enum']}", location=aid))
        # кардинальность / асимметрия — попарно в группе (предикат, субъект)
        groups: dict = {}
        for aid, a in positive:
            p = a.atom.predicate
            if p == "value" and a.atom.arity == 3:
                key = (p, a.atom.args[0], a.atom.args[1].value)
                functional = sch.attributes.get(a.atom.args[1].value, {}).get("functional")
            else:
                key = (p, a.atom.args[0], None)
                functional = sch.predicates.get(p, {}).get("functional")
            if functional:
                groups.setdefault(key, []).append((aid, a))
        for key, members in sorted(groups.items(), key=lambda kv: str(kv[0])):
            members.sort(key=lambda member: member[0])
            # Compare only pairs touching focus, if present. Canonicalize
            # orientation so focused and complete checks agree independently
            # of insertion order, including when only the larger ID is focused.
            if focus is None:
                pairs = ((left, right) for i, left in enumerate(members)
                         for right in members[i + 1:])
            else:
                focused = [member for member in members if member[0] in focus]
                pairs = ((left, right) if left[0] < right[0] else (right, left)
                         for left in focused for right in members
                         if left[0] != right[0]
                         and (right[0] not in focus or left[0] < right[0]))
            for (aid1, a1), (aid2, a2) in pairs:
                if a1.atom.args[-1] != a2.atom.args[-1] and _overlap(a1, a2):
                    out.append(Diagnostic(ErrorKind.SCHEMA_ERROR,
                                          f"{key[0]}{'/' + key[2] if key[2] else ''} is functional: "
                                          f"{a1.key()} vs {a2.key()}", location=f"{aid1},{aid2}"))
        # Every overlapping reverse pair is a violation, including a self
        # edge (asymmetry implies irreflexivity). A focused check may contain
        # either endpoint, so canonicalize the pair instead of skipping IDs
        # on one side. Sort independently of input/insertion order.
        asymmetric_pairs: set[tuple[str, str, str]] = set()
        for aid, a in positive_check:
            if a.atom.predicate in asymmetric and a.atom.arity == 2:
                reverse = edges.get((a.atom.predicate, (a.atom.args[1], a.atom.args[0])), ())
                for other, b in reverse:
                    if _overlap(a, b):
                        lo, hi = sorted((aid, other))
                        asymmetric_pairs.add((a.atom.predicate, lo, hi))
        for predicate, lo, hi in sorted(asymmetric_pairs):
            out.append(Diagnostic(ErrorKind.SCHEMA_ERROR, f"{predicate} is asymmetric",
                                  location=lo if lo == hi else f"{lo},{hi}"))
        # Direct memberships in explicitly disjoint classes are inconsistent
        # only in a common scope. Index by entity/class and canonicalize
        # pairs so either focused endpoint yields the same diagnostic.
        disjoint_pairs: dict[tuple[str, str], tuple[str, str]] = {}
        for aid, a in positive_check:
            args = a.atom.args
            if not _positive_membership(a):
                continue
            cls = args[1].value
            for other_cls in disjoint_classes.get(cls, ()):
                for other, b in memberships.get((args[0], other_cls), ()):
                    if _overlap(a, b):
                        lo, hi = sorted((aid, other))
                        disjoint_pairs[(lo, hi)] = tuple(sorted((cls, other_cls)))
        for (lo, hi), (left, right) in sorted(disjoint_pairs.items()):
            out.append(Diagnostic(ErrorKind.SCHEMA_ERROR,
                                  f"disjoint classes: {left} and {right}",
                                  location=lo if lo == hi else f"{lo},{hi}"))
        # обязательные свойства (открытый мир → предупреждение)
        for cls, cspec in sorted(sch.classes.items()):
            for aid, a in positive_check:
                if _positive_membership(a) and a.atom.args[1] == Const(SYM, cls):
                    ent = a.atom.args[0]
                    for req in cspec.get("required", []):
                        # A positive property in an unrelated context or time
                        # interval is not evidence for this class assertion.
                        # Overlap is sufficient for this warning-only check;
                        # it does not prove coverage of the entire interval.
                        present = any(_overlap(a, prop)
                                      for prop in properties.get((ent, req), ()))
                        if not present:
                            out.append(Diagnostic(ErrorKind.SCHEMA_ERROR,
                                                  f"INCOMPLETE: {ent.key()} is {cls} but has no {req} (unknown, not false)",
                                                  Severity.WARNING, aid))
        # пользовательские ограничения-запреты
        if engine is not None:
            for c in self.schema.constraints:
                out.extend(constraint_violations(c, engine, focus))
        return out


def constraint_violations(c: Constraint, engine, focus: set | None = None) -> list[Diagnostic]:
    from ..ir.terms import ALWAYS, Literal
    lits = [b for b in c.body if isinstance(b, Literal)]
    cmps = [b for b in c.body if not isinstance(b, Literal)]
    out = []
    seen = set()
    for binding, chosen in engine._join(lits, -1, {}, {}):
        if not all(x.evaluate(binding) for x in cmps):
            continue
        prem = tuple(chosen[i] for i in range(len(chosen)))
        if prem in seen or (focus is not None and not set(prem) & focus):
            continue
        # A denial constraint is a conjunction: all of its premises must
        # coexist in a common scope, just as in an annotated Datalog rule.
        context = None
        interval = ALWAYS
        for aid in prem:
            assertion = engine.items[aid]
            if assertion.context is not None:
                if context is not None and context != assertion.context:
                    break
                context = assertion.context
            interval = interval.intersect(assertion.interval)
            if interval is None:
                break
        else:
            seen.add(prem)
            msg = c.message or c.ksf()
            out.append(Diagnostic(ErrorKind.SCHEMA_ERROR, f"constraint violated: {msg}", location=",".join(prem),
                                  details=(("constraint", c.id),)))
    return sorted(out, key=lambda d: (d.location or "", d.message))  # порядок не зависит от обхода множеств
