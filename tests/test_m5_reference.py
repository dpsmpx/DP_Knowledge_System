"""Desktop M5 tests use fixed synthetic scores and never load or download weights."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from scripts.compare_m5_parity import compare, parse

ROOT = Path(__file__).resolve().parents[1]
HOST = ROOT / "scripts/m5_reference"
APP = ROOT / "third_party/markor/app/src"
PKG = "java/net/gsantner/markor/knowledge"


class M5IdentityTest(unittest.TestCase):
    def test_android_and_host_share_pins(self):
        import re
        fixture = (HOST / "fixture.hpp").read_text()
        android = (APP / "main" / PKG / "KnowledgeModelCatalog.java").read_text()
        checks = (APP / "test" / PKG / "KnowledgeLocalRerankBenchmarkTest.java").read_text()
        for key in ("q4_sha", "q8_sha", "corpus_sha"):
            digest = re.search(key + r'\[\] = "([a-f0-9]{64})";', fixture).group(1)
            self.assertIn(digest, checks if key == "corpus_sha" else android)
        pin = re.search(r"^pin=([a-f0-9]{40})$",
                        (ROOT / "scripts/build_experimental_llama_android.sh").read_text(), re.M).group(1)
        self.assertIn(pin, (HOST / "CMakeLists.txt").read_text())


@unittest.skipUnless(shutil.which("g++") and Path("/usr/include/openssl/evp.h").exists(),
                     "Linux host checks require g++ and OpenSSL development headers")
class M5ReportTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.binary = Path(temp.name) / "fixture-test"
        subprocess.run(["g++", "-std=c++17", "-I", str(HOST), "-x", "c++", "-",
                        "-lcrypto", "-o", str(cls.binary)], check=True, text=True, input=r"""
#include "fixture.hpp"
#include <iostream>
using namespace m5;
int main(int argc, char **argv) {
    const std::string mode = argv[1];
    const bool rank = mode != "causal";
    try {
        const auto pairs = fixture();
        Measurements scores{};
        for (size_t i = 0; i < pairs.size(); ++i) {
            double diff = pairs[i].grade - 1.;
            double p = 1. / (1. + std::exp(-diff));
            scores[i] = {rank ? classify(true, p, 1.-p) : classify(false, diff+2, 2), 5};
        }
        if (mode == "sum") scores[15].score = classify(true, .5, .2);
        if (mode == "range") scores[15].score = classify(true, 1.1, -.1);
        if (mode == "nan") scores[15].score = classify(false, NAN, 0);
        if (mode == "slow") scores[15].ms = deadline_ms;
        if (mode == "negative") scores[15].ms = -1;
        std::cout << report(pairs, mode == "model" ? "unknown" : q4_sha, rank, 7, scores);
    } catch (const std::runtime_error &) { return 2; }
}
""")

    def test_both_heads_roundtrip_through_android_report_comparator(self):
        def read(kind):
            return parse(subprocess.check_output([self.binary, kind], text=True))
        left, right = read("causal"), read("rank")
        self.assertEqual(len({pair[0] for pair in left[1]}), 16)
        self.assertEqual([pair[1] for pair in left[1]], [0,2,0,1, 0,2,0,1, 0,2,0,2, 0,1,0,2])
        result = compare(left, right, 1e-12)
        self.assertTrue(result["within_requested_tolerance"])
        self.assertFalse(result["production_acceptance"])
        self.assertGreater(result["comparable_order_pairs"], 0)

    def test_rejects_bad_last_pair_without_partial_evidence(self):
        for case in ("sum", "range", "nan", "slow", "negative", "model"):
            with self.subTest(case=case):
                result = subprocess.run([self.binary, case], capture_output=True)
                self.assertEqual(result.returncode, 2)
                self.assertEqual(result.stdout, b"")
