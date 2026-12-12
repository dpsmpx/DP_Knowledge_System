#!/usr/bin/env python3
"""Count-only exact-source synthetic instrumentation acceptance."""
from __future__ import annotations

import collections
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def declared_tests(source: Path):
    tests = set()
    for path in sorted(source.rglob("*InstrumentedTest.java")):
        code = path.read_text(encoding="utf-8")
        package = re.search(r"^package\s+([\w.]+);", code, re.M)
        if not package:
            raise ValueError("Missing test package")
        names = re.findall(r"@Test\s+public\s+void\s+(\w+)\s*\(", code)
        if not names or len(set(names)) != len(names):
            raise ValueError("Missing or repeated declared test")
        tests.update(package.group(1) + "." + path.stem + "#" + name for name in names)
    if not tests:
        raise ValueError("No instrumentation test inventory")
    return tests


def evidence(sha, api, abi, source, results, gradle_status):
    if not re.fullmatch(r"[a-f0-9]{40}", sha) or api not in ("24", "27", "28", "35") or abi != "x86_64":
        raise ValueError("Unexpected emulator evidence identity")
    expected = declared_tests(source)
    counts = collections.Counter()
    failed, skipped = set(), set()
    malformed = 0
    for path in sorted(results.rglob("TEST-*.xml")):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            malformed += 1
            continue
        for case in root.iter("testcase"):
            identity = case.get("classname", "") + "#" + case.get("name", "")
            # Only known source test names are exposed; untrusted XML text
            # or runner paths are never included in the exported report.
            if identity not in expected:
                counts["<unexpected>"] += 1
                continue
            counts[identity] += 1
            if case.find("failure") is not None or case.find("error") is not None:
                failed.add(identity)
            if case.find("skipped") is not None:
                skipped.add(identity)
    missing = expected - counts.keys()
    duplicates = sorted(name for name in expected if counts[name] > 1)
    passed = not (gradle_status or malformed or missing or duplicates or failed or skipped or counts["<unexpected>"])
    return {"format": "dpks.instrumentation-evidence.v1", "source_commit": sha,
            "android_api": int(api), "abi": abi, "synthetic_only": True, "physical_device": False,
            "gradle_success": gradle_status == 0, "verdict": "PASS" if passed else "FAIL",
            "expected_count": len(expected), "executed_count": sum(counts.values()),
            "expected_tests": sorted(expected), "missing_tests": sorted(missing),
            "duplicate_tests": duplicates, "failed_tests": sorted(failed), "skipped_tests": sorted(skipped),
            "unexpected_count": counts["<unexpected>"], "malformed_xml_count": malformed}


def failure_signals(log):
    """Report observed markers only, never raw lines or inferred root causes."""
    patterns = {
        "dependency_rate_limit": r"Received status code 429|HTTP.*429|status code: 429",
        "dependency_resolution": r"Could not (?:resolve|download|GET|HEAD)|Could not find .*:",
        "sdk": r"SDK location not found|Failed to install .*SDK|License for package|Build Tools revision",
        "compile": r"Compilation failed|error: cannot find symbol|compile\w+JavaWithJavac FAILED",
        "disk_space": r"No space left on device|not enough disk space",
        "heap": r"OutOfMemoryError|Java heap space",
        "daemon_lost": r"daemon disappeared|DaemonDisappearedException",
        "install": r"INSTALL_FAILED|InstallException|Failed to install APK",
        "device": r"DeviceException|device offline|No connected devices|DeviceNotFoundException",
        "instrumentation": r"INSTRUMENTATION_FAILED|Instrumentation run failed|Tests on .* failed",
        "timeout": r"timed out|TimeoutException",
    }
    found = set()
    for line in log:
        for name, pattern in patterns.items():
            if name not in found and re.search(pattern, line, re.I):
                found.add(name)
    return sorted(found) or ["unclassified"]


def main(argv):
    if len(argv) not in (8, 9):
        print("Usage: ci_instrumentation_evidence.py SHA API ABI SOURCE RESULTS OUTPUT GRADLE_STATUS [FAILURE_LOG]", file=sys.stderr)
        return 2
    try:
        result = evidence(argv[1], argv[2], argv[3], Path(argv[4]), Path(argv[5]), int(argv[7]))
        if len(argv) == 9 and not result["gradle_success"]:
            with Path(argv[8]).open(encoding="utf-8", errors="replace") as log:
                result["gradle_failure_signals"] = failure_signals(log)
            result["gradle_exit_code"] = int(argv[7])
            print("::error::Gradle failed: " + ", ".join(result["gradle_failure_signals"]))
        Path(argv[6]).write_text(json.dumps(result, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    except (OSError, ValueError):
        print("Instrumentation evidence invalid", file=sys.stderr)
        return 1
    print("Synthetic instrumentation: " + result["verdict"] + " (" + str(result["executed_count"]) +
          "/" + str(result["expected_count"]) + " cases)")
    return 0 if result["verdict"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
