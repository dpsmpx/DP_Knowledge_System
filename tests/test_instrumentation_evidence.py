"""Synthetic acceptance reports refuse incomplete or stale test inventories."""
import tempfile
import unittest
from pathlib import Path

from scripts.ci_instrumentation_evidence import evidence


class InstrumentationEvidenceTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.src, self.results = root / "src", root / "results"
        self.src.mkdir()
        self.results.mkdir()
        (self.src / "FixtureInstrumentedTest.java").write_text(
            "package synthetic;\nclass FixtureInstrumentedTest {\n"
            "@Test public void one() {}\n@Test public void two() {}\n}")
        self.xml = self.results / "TEST-device.xml"

    def run_evidence(self, cases, status=0):
        self.xml.write_text("<testsuite>" + cases + "</testsuite>")
        return evidence("a" * 40, "35", "x86_64", self.src, self.results, status)

    @staticmethod
    def case(name, body=""):
        return '<testcase classname="synthetic.FixtureInstrumentedTest" name="' + name + '">' + body + "</testcase>"

    def test_exact_inventory(self):
        result = self.run_evidence(self.case("one") + self.case("two"))
        self.assertEqual("PASS", result["verdict"])
        self.assertEqual(2, result["expected_count"])
        self.assertEqual(2, result["executed_count"])
        self.assertFalse(result["physical_device"])

    def test_all_partial_or_failed_runs_refused(self):
        for cases, status in (
            (self.case("one"), 0),
            (self.case("one") + self.case("two", "<skipped/>"), 0),
            (self.case("one") + self.case("two", "<failure>private text</failure>"), 0),
            (self.case("one") * 2 + self.case("two"), 0),
            (self.case("one") + self.case("two") + self.case("unknown"), 0),
            (self.case("one") + self.case("two"), 1),
        ):
            with self.subTest(cases=cases, status=status):
                result = self.run_evidence(cases, status)
                self.assertEqual("FAIL", result["verdict"])
                self.assertNotIn("private text", str(result))
                self.assertNotIn("#unknown", str(result))
