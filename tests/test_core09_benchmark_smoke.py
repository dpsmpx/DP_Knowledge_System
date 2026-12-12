"""Exercise the actual structural import benchmark at small scale in routine CI."""
import json
from pathlib import Path
import subprocess
import sys
import unittest


class Core09BenchmarkSmokeTests(unittest.TestCase):
    def test_import_and_relocation_smoke_with_memory_metrics(self):
        root = Path(__file__).resolve().parents[1]
        proc = subprocess.run(
            [sys.executable, str(root / "scripts" / "benchmark_core09_import.py"),
             "--notes", "128", "--memory"],
            cwd=root, capture_output=True, text=True, timeout=120,
        )
        self.assertEqual(0, proc.returncode, proc.stderr)
        result = json.loads(proc.stdout)
        self.assertEqual("PASS", result["status"])
        self.assertEqual(128, result["documents"])
        self.assertGreaterEqual(result["fragments"], 128)
        self.assertEqual("tracemalloc", result["memory_mode"])
        for phase in ("initial_import", "incremental_import", "search"):
            metrics = result[phase]
            self.assertGreaterEqual(metrics["ms"], 0)
            self.assertGreaterEqual(metrics["python_peak_extra_bytes"], 0)
            self.assertIsInstance(metrics["python_retained_bytes"], int)
