"""Stage 21 synthetic 20k-event journal stress: no vaults, keys or API calls.

Correctness/load smoke test only, NOT Android low-storage, SAF or battery QA.
No wall-clock performance threshold is asserted across CI hardware.
"""
from __future__ import annotations

import json
import sys
import tempfile
from pathlib import Path
import unittest

from ksys.core.ids import canonical_json
from ksys.store.journal import entry_id
from ksys.store.workspace import Workspace

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/python"))
from ksys_android_bridge import MAX_JOURNAL_BYTES, peer_journal_compare
from hashlib import sha256


class LargeOfflineBranchTests(unittest.TestCase):
    @staticmethod
    def event(previous, seq, op, data):
        timestamp = "2026-11-20T00:00:00Z"
        actor = "human:synthetic-test-only"
        eid = entry_id(previous, seq, timestamp, actor, op, data, None)
        obj = {"seq": seq, "prev": previous, "id": eid, "ts": timestamp,
               "actor": actor, "op": op, "data": data}
        return canonical_json(obj) + "\n", eid

    def test_twenty_thousand_events_diverge_safely_without_mutation(self):
        prefix = []
        head = None
        for seq in range(1, 20_000):
            line, head = self.event(head, seq, "defer", {"candidates": [f"synthetic-{seq}"]})
            prefix.append(line)
        shared = "".join(prefix)
        local_last, local_head = self.event(head, 20_000, "reject", {
            "targets": ["F:synthetic-local"], "candidates": []})
        foreign_last, foreign_head = self.event(head, 20_000, "reject", {
            "targets": ["F:synthetic-foreign"], "candidates": []})
        local = shared + local_last
        foreign = shared + foreign_last
        self.assertLess(len(local.encode()), MAX_JOURNAL_BYTES)
        self.assertLess(len(foreign.encode()), MAX_JOURNAL_BYTES)
        with tempfile.TemporaryDirectory() as tmp:
            workspace = Path(tmp).resolve() / "notebook"
            path = Workspace(workspace).journal_path
            path.parent.mkdir(parents=True)
            path.write_bytes(local.encode())

            def compare(remote):
                return json.loads(peer_journal_compare(
                    str(workspace), remote, sha256(remote.encode()).hexdigest(),
                    sha256(local.encode()).hexdigest()))

            report = compare(foreign)
            self.assertEqual("diverged", report["relation"])
            self.assertEqual(19_999, report["common_events"])
            self.assertEqual(1, report["local_only"])
            self.assertEqual(1, report["remote_only"])
            self.assertEqual(local_head, report["local_head"])
            self.assertEqual(foreign_head, report["remote_head"])
            self.assertEqual(20_000, report["events"][0]["seq"])
            self.assertTrue(report["read_only"])
            self.assertFalse(report["automatic_merge"])
            with self.assertRaises(ValueError):
                compare(foreign.replace("F:synthetic-foreign", "F:tampered", 1))
            with self.assertRaises(ValueError):
                compare("x" * (MAX_JOURNAL_BYTES + 1))
            self.assertEqual(local.encode(), path.read_bytes())
