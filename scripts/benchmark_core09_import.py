#!/usr/bin/env python3
"""Opt-in structural Markdown import + citation search benchmark, synthetic only."""
import argparse
from contextlib import closing
import gc
import json
from pathlib import Path
import sqlite3
import tempfile
import time
import tracemalloc

from benchmark_core09_relocation import DUPLICATE, path, quote, require, source
from ksys.core.clock import FixedClock
from ksys.export.relocation import IndexedRelocation, MAX_RELOCATION_ROWS
from ksys.importer.vault import import_vault
from ksys.store.workspace import Workspace


def measure(action, memory):
    gc.collect()
    if memory:
        tracemalloc.reset_peak()
        baseline = tracemalloc.get_traced_memory()[0]
    started = time.perf_counter()
    result = action()
    metrics = {"ms": round((time.perf_counter() - started) * 1000, 2)}
    if memory:
        current, peak = tracemalloc.get_traced_memory()
        metrics.update(python_retained_bytes=current - baseline,
                       python_peak_extra_bytes=max(0, peak - baseline))
    return result, metrics


def run(root, count, memory):
    vault = root / "vault"
    vault.mkdir()
    ws = Workspace(root / "workspace")
    ws.init(str(vault))
    for i in range(count):
        (vault / path(i)).write_text(quote(i) + "\n", encoding="utf-8")
    clock = FixedClock()
    journal_before = ws.journal_path.read_bytes()

    def do_import():
        result = import_vault(ws, vault, clock)
        totals = result.manifest["totals"]
        require(totals["files"] == count and totals["by_status"] == {"PARSED": count},
                "all synthetic notes parsed")
        require(not result.coverage_failures and not totals["documents_with_errors"],
                "lossless import")
        require(not result.manifest["truncated"] and not result.manifest["unreadable_directories"],
                "complete walk")
        return result.manifest["import_id"], totals["fragments"]

    first, initial = measure(do_import, memory)
    second, incremental = measure(do_import, memory)
    require(first == second, "unchanged import identity")

    def search():
        with closing(sqlite3.connect(ws.db_path.resolve().as_uri() + "?mode=ro", uri=True)) as con:
            con.execute("PRAGMA query_only=ON")
            finder = IndexedRelocation(con, vault)
            late = finder.find(source(quote(count - 1)))
            require(late["verified_count"] == 1 and not late["limited"] and
                    late["candidates"][0]["document"] == path(count - 1), "late match")
            require(late["import_scope"] == "full_walk" and
                    late["vault_coverage"] == "unverified", "scope not live coverage")
            duplicate = finder.find(source(DUPLICATE))
            require(duplicate["verified_count"] == MAX_RELOCATION_ROWS and duplicate["limited"],
                    "duplicate cap")
            own = finder.find(source(quote(count - 1), path(count - 1)))
            require(own["status"] == "no_index_match" and finder.queries == 2,
                    "own source exclusion and cache reuse")
            # Mutate synthetic files only, not the index; use not-yet-read paths.
            (vault / path(1)).write_text("Changed.", encoding="utf-8")
            (vault / path(2)).unlink()
            for i in (1, 2):
                hint = finder.find(source(quote(i)))
                require(hint["status"] == "no_verified_indexed_span" and hint["limited"],
                        "stale or missing source")
            require(con.total_changes == 0 and not late["navigation_authorized"], "read only")

    _, query = measure(search, memory)
    require(ws.journal_path.read_bytes() == journal_before, "journal unchanged")
    return dict(status="PASS", documents=count, fragments=first[1],
                initial_import=initial, incremental_import=incremental, search=query,
                memory_mode="tracemalloc" if memory else "disabled")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--notes", type=int, default=20_000)
    parser.add_argument("--memory", action="store_true", help="Trace Python allocations (slower)")
    args = parser.parse_args()
    if not 128 <= args.notes <= 20_000:
        parser.error("--notes must be between 128 and 20000")
    if args.memory:
        tracemalloc.start()
    with tempfile.TemporaryDirectory(prefix="dpks-core09-import-") as temp:
        print(json.dumps(run(Path(temp).resolve(), args.notes, args.memory), sort_keys=True))
