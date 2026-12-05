#!/usr/bin/env python3
"""Compare two copied DPKS M5 synthetic parity reports, never personal notes."""
from __future__ import annotations

import argparse
import csv
import io
import json
import math
import re
from pathlib import Path

MARKER = "DPKS-M5-PARITY-V1"
KINDS = {"causal-yes-minus-no-logit", "qwen3-rank-pooling-p-yes"}
HEADER = "query,document,prompt_sha256,grade,score,ms"
SHA = re.compile(r"[0-9a-f]{64}")


def parse(text):
    if len(text) > 32768 or text.count(MARKER) != 1:
        raise ValueError("Missing or repeated parity marker")
    lines = text.split(MARKER, 1)[1].strip().splitlines()
    if len(lines) != 21 or lines[4] != HEADER:
        raise ValueError("Incomplete parity report")
    metadata = {}
    for line, key in zip(lines[:4], ("model_sha256", "corpus_sha256", "score_kind", "load_ms")):
        name, sep, value = line.partition("=")
        if not sep or name != key:
            raise ValueError("Unexpected metadata")
        metadata[key] = value
    if not SHA.fullmatch(metadata["model_sha256"]) or not SHA.fullmatch(metadata["corpus_sha256"]):
        raise ValueError("Invalid identity")
    if metadata["score_kind"] not in KINDS:
        raise ValueError("Unknown score kind")
    total = int(metadata["load_ms"])
    if not 0 <= total <= 180000:
        raise ValueError("Invalid load timing")
    pairs = []
    for i, row in enumerate(csv.reader(io.StringIO("\n".join(lines[5:])))):
        if len(row) != 6:
            raise ValueError("Invalid pair row")
        q,d,prompt,grade,score,ms = row
        if (q,d) != (str(i//4),str(i%4)) or not SHA.fullmatch(prompt) or grade not in ("0","1","2"):
            raise ValueError("Unexpected pair identity")
        score,ms = float(score),int(ms)
        if not math.isfinite(score) or ms < 0:
            raise ValueError("Invalid score or timing")
        if metadata["score_kind"] == "qwen3-rank-pooling-p-yes" and not 0 <= score <= 1:
            raise ValueError("Probability outside bounds")
        total += ms
        pairs.append((prompt,int(grade),score))
    if len(pairs) != 16 or total > 180000:
        raise ValueError("Invalid pair count or watchdog")
    return metadata,pairs


def probability(score, kind):
    if kind == "qwen3-rank-pooling-p-yes":
        return score
    # Stable conversion, including extreme finite logits.
    if score >= 0:
        return 1/(1+math.exp(-score))
    e = math.exp(score)
    return e/(1+e)


def compare(left, right, tolerance):
    if not math.isfinite(tolerance) or not 0 <= tolerance <= 1:
        raise ValueError("Invalid probability tolerance")
    lm, lp = left
    rm, rp = right
    for key in ("model_sha256", "corpus_sha256"):
        if lm[key] != rm[key]:
            raise ValueError("Different model or corpus identity")
    if [p[:2] for p in lp] != [p[:2] for p in rp]:
        raise ValueError("Different prompt identities or grades")
    a = [probability(p[2],lm["score_kind"]) for p in lp]
    b = [probability(p[2],rm["score_kind"]) for p in rp]
    diffs = [abs(x-y) for x,y in zip(a,b)]
    disagreements = 0
    comparable = 0
    for q in range(4):
        for i in range(4):
            for j in range(i+1,4):
                x = a[q*4+i]-a[q*4+j]
                y = b[q*4+i]-b[q*4+j]
                if abs(x) <= tolerance or abs(y) <= tolerance:
                    continue
                comparable += 1
                disagreements += (x>0) != (y>0)
    return {"model_sha256": lm["model_sha256"],"corpus_sha256": lm["corpus_sha256"],
            "pairs":16,"left_score_kind":lm["score_kind"],"right_score_kind":rm["score_kind"],
            "probability_tolerance":tolerance,"max_abs_error":max(diffs),
            "mean_abs_error":sum(diffs)/16,"pairs_outside_tolerance":sum(d>tolerance for d in diffs),
            "comparable_order_pairs":comparable,"order_disagreements":disagreements,
            "within_requested_tolerance":max(diffs)<=tolerance and disagreements==0,
            "production_acceptance":False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("left", type=Path)
    parser.add_argument("right", type=Path)
    parser.add_argument("--tolerance", type=float, required=True,
                        help="Explicit absolute probability tolerance, not an acceptance threshold")
    args = parser.parse_args()
    for path in (args.left,args.right):
        if not path.is_file() or path.stat().st_size>32768:
            parser.error("Expected a bounded copied text report")
    result = compare(parse(args.left.read_text(encoding="utf-8")),
                     parse(args.right.read_text(encoding="utf-8")),args.tolerance)
    print(json.dumps(result,indent=2,sort_keys=True))
    return 0 if result["within_requested_tolerance"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
