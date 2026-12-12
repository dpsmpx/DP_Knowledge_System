import unittest
from scripts.compare_m5_parity import parse, compare, probability


def report(scores, kind="causal-yes-minus-no-logit", model="a"*64):
    lines = ["DPKS-M5-PARITY-V1","model_sha256="+model,"corpus_sha256="+"b"*64,
             "score_kind="+kind,"load_ms=100","query,document,prompt_sha256,grade,score,ms"]
    for i in range(16):
        lines.append(f"{i//4},{i%4},{i:064x},{i%2},{scores[i%4]},25")
    return "\n".join(lines)+"\n"


class M5ParityTest(unittest.TestCase):
    def test_two_score_kinds_and_stable_extremes(self):
        a = [-10,2,-2,10]
        b = [probability(x,"causal-yes-minus-no-logit") for x in a]
        result = compare(parse(report(a)),parse(report(b,"qwen3-rank-pooling-p-yes")),1e-8)
        self.assertTrue(result["within_requested_tolerance"])
        self.assertFalse(result["production_acceptance"])
        self.assertEqual(0,result["order_disagreements"])
        self.assertEqual(0,probability(-1000,"causal-yes-minus-no-logit"))
        self.assertEqual(1,probability(1000,"causal-yes-minus-no-logit"))

    def test_regression_and_identity(self):
        a = parse(report([-2,2,-2,2]))
        b = parse(report([2,-2,2,-2]))
        self.assertFalse(compare(a,b,.01)["within_requested_tolerance"])
        self.assertGreater(compare(a,b,.01)["order_disagreements"],0)
        with self.assertRaises(ValueError):
            compare(a,parse(report([-2,2,-2,2],model="c"*64)),.01)
        with self.assertRaises(ValueError):
            compare(a,b,float("nan"))

    def test_malformed_reports(self):
        for invalid in (report([float("nan"),0,0,0]),report([2,0,0,0],"qwen3-rank-pooling-p-yes"),
                        report([0,0,0,0]).replace("0,0,","0,1,",1),
                        report([0,0,0,0]).replace("load_ms=100","load_ms=180001"),
                        report([0,0,0,0]).rsplit("\n",2)[0]):
            with self.assertRaises(ValueError):
                parse(invalid)
