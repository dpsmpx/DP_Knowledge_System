"""Conservative live source revision check; never change accepted knowledge."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path, PurePosixPath

MAX_SOURCE_BYTES = 8_000_000


def source_freshness(kb, vault: Path | None = None, *, record_ids=None) -> dict:
    """Check original document bytes once per path, independently of the index.

    A changed document is stale even if its fragment might survive. No
    automatic relocation, no reacceptance, no freshness claim for inference.
    """
    if vault is None:
        configured = kb.ws.config().get("vault")
        if isinstance(configured, str) and configured:
            vault = kb.ws.root / configured
    root = Path(vault).resolve() if vault is not None else None
    cache = {}

    def live(document):
        if root is None:
            return ("unverified", None)
        if not isinstance(document, str) or not document or "\\" in document:
            return ("unverified", None)
        rel = PurePosixPath(document)
        if rel.is_absolute() or ".." in rel.parts:
            return ("unverified", None)
        if document in cache:
            return cache[document]
        try:
            path = (root / document).resolve()
            if not path.is_relative_to(root) or not path.is_file():
                value = ("missing" if path.is_relative_to(root) and not path.exists()
                         else "unverified", None)
            else:
                with path.open("rb") as fh:
                    before = os.fstat(fh.fileno())
                    raw = fh.read(MAX_SOURCE_BYTES + 1)
                    after = os.fstat(fh.fileno())
                    named = path.stat()
                def stamp(s):
                    return (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns)
                if len(raw) > MAX_SOURCE_BYTES or stamp(before) != stamp(after) or stamp(after) != stamp(named):
                    value = ("unverified", None)
                else:
                    value = ("read", hashlib.sha256(raw).hexdigest())
        except (OSError, ValueError, RuntimeError):
            value = ("unverified", None)
        cache[document] = value
        return value

    def sources(provenance):
        for item in provenance:
            if not isinstance(item, dict):
                continue
            if item.get("source_type") in ("vault_note", "human_interpretation"):
                yield item
            merged = item.get("merged_sources")
            if isinstance(merged, list):
                yield from sources(merged)

    records = {}
    counts = {"current": 0, "stale": 0, "missing": 0, "unverified": 0, "not_applicable": 0}
    selected = (kb.state.records if record_ids is None else
                {rid: kb.state.records[rid] for rid in set(record_ids) if rid in kb.state.records})
    for rid, record in sorted(selected.items()):
        checks = []
        for source in sources(record.provenance):
            expected = source.get("document_sha")
            state, actual = live(source.get("document"))
            if not isinstance(expected, str) or len(expected) != 64:
                state = "unverified"
            elif state == "read":
                state = "current" if actual == expected else "stale"
            checks.append({"status": state, "expected_sha256": expected if isinstance(expected, str) else None,
                           "actual_sha256": actual})
        statuses = {check["status"] for check in checks}
        status = next((s for s in ("missing", "stale", "unverified", "current") if s in statuses),
                      "not_applicable")
        counts[status] += 1
        records[rid] = {"status": status, "sources": checks}
    return {"version": 1, "scope": "document_revision", "derived": "not_evaluated",
            "counts": counts, "records": records,
            "needs_review": any(counts[s] for s in ("stale", "missing", "unverified"))}
