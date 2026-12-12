"""SQLITE-46 diagnostic checks must remain isolated from live indexes."""
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from contextlib import closing

from scripts import diagnose_sqlite_fts4 as probe


class FtsDiagnosticTest(unittest.TestCase):
    def test_synthetic_comparison_and_unchanged_existing_file(self):
        with tempfile.TemporaryDirectory() as parent:
            existing = Path(parent) / "fixture.sqlite"
            existing.write_bytes(b"untouched")
            result = probe.run(Path(parent))
            self.assertEqual(existing.read_bytes(), b"untouched")
            self.assertEqual(list(Path(parent).iterdir()), [existing])
            self.assertNotIn(parent, json.dumps(result))

        self.assertTrue(result["row_count_unchanged"])
        self.assertTrue(result["stale_term_matched"])
        self.assertTrue(result["read_only_db_bytes_unchanged"])
        self.assertEqual(result["healthy_integrity"], "ok")
        self.assertEqual(result["corrupt_integrity"], "rejected")
        self.assertEqual(result["healthy_read_write"]["global"], "ok")
        self.assertEqual(result["mode_discrepancy"],
                         result["healthy_read_only"] != result["healthy_read_write"])
        for phase in ("healthy", "corrupt"):
            events = result["fts_insert_requests"][phase]
            self.assertEqual(set(events), {"read_only", "read_write", "query_only"})
            for mode in events:
                self.assertLessEqual(set(events[mode]), {"global", "fts"})
        for key in ("healthy_read_only", "healthy_query_only", "healthy_read_write",
                    "corrupt_read_only", "corrupt_query_only", "corrupt_quick_checks"):
            self.assertEqual(set(result[key]), set(probe.PROBES))
            self.assertEqual(result[key]["notes"], "ok")

    def test_missing_table_does_not_count_as_detected_corruption(self):
        with closing(sqlite3.connect(":memory:")) as con:
            with self.assertRaises(sqlite3.OperationalError):
                probe.require_fts_rejection(con)
