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

    def test_gradle_failure_records_only_fixed_signals(self):
        import contextlib
        import io
        import json
        from scripts.ci_instrumentation_evidence import main
        log = self.results / "gradle.log"
        report = self.results / "evidence.json"
        log.write_text("Could not resolve private-dependency\n"
                       "Received status code 429 from server: private-url\n")
        args = ["runner", "a" * 40, "35", "x86_64", str(self.src),
                str(self.results), str(report), "7", str(log)]
        stdout = io.StringIO()
        with contextlib.redirect_stdout(stdout):
            self.assertEqual(main(args), 1)
        result = json.loads(report.read_text())
        self.assertEqual(result["verdict"], "FAIL")
        self.assertEqual(result["executed_count"], 0)
        self.assertEqual(result["gradle_exit_code"], 7)
        self.assertEqual(result["gradle_failure_signals"],
                         ["dependency_rate_limit", "dependency_resolution"])
        self.assertNotIn("private", report.read_text() + stdout.getvalue())

    def test_gradle_failure_cannot_override_failed_status_or_leak_details(self):
        from scripts.ci_instrumentation_evidence import failure_signals
        self.assertEqual(["unclassified"], failure_signals(["private diagnostic"]))
        self.assertEqual(["disk_space", "install"],
                         failure_signals(["INSTALL_FAILED: No space left on device"]))
        self.assertEqual(["daemon_lost", "heap"], failure_signals(
            ["Gradle daemon disappeared", "OutOfMemoryError: Java heap space"]))
        self.assertEqual("FAIL", self.run_evidence(self.case("one") + self.case("two"), 9)["verdict"])
