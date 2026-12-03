#!/usr/bin/env python3
"""Opt-in synthetic 20k indexed citation benchmark; not importer/device QA."""
import hashlib
import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ksys.core.ids import digest, nfc
from ksys.export.relocation import (IndexedRelocation, MAX_RELOCATION_FILES,
                                    MAX_RELOCATION_QUERIES, MAX_RELOCATION_ROWS)
from ksys.store.db import DDL

N = 20_000
DUPLICATE = "Повторяющаяся цитата."


def require(condition, label):
    if not condition:
        raise AssertionError(label)


def quote(i):
    return DUPLICATE if 100 <= i < 120 else f"Синтетическая цитата {i}."


def path(i):
    return f"note-{i:05d}.md"


def source(text, document="historical.md"):
    return dict(document=document, text=text, span=[0, len(text)],
                text_hash=digest(nfc(text).strip()))


def run(root, con):
    start = time.perf_counter()
    con.executescript(DDL)
    con.executemany("INSERT INTO meta VALUES (?, ?)",
                    [("vault_root", str(root)), ("citation_import_scope_v1", "full_walk")])
    docs, fragments = [], []
    for i in range(N):
        name, text = path(i), quote(i)
        raw = (text + "\n").encode("utf-8")
        (root / name).write_bytes(raw)
        docs.append((name, hashlib.sha256(raw).hexdigest(), len(raw), "PARSED", "markdown"))
        fragments.append((f"f{i}", name, "1", 0, "paragraph", 0, "leaf", 0, len(text),
                          text, text, 0, "[]", "[]", "{}", digest(nfc(text).strip()),
                          "statement", "unknown", "[]", 0))
    con.executemany("INSERT INTO documents(path,sha256,size,status,kind) VALUES (?,?,?,?,?)", docs)
    con.executemany("INSERT INTO fragments VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", fragments)
    con.commit()
    setup_ms = round((time.perf_counter() - start) * 1000, 2)
    con.execute("PRAGMA query_only=ON")
    before = con.total_changes
    start = time.perf_counter()
    finder = IndexedRelocation(con, root)
    unique = finder.find(source(quote(N - 1)))
    require(unique["status"] == "one_verified_indexed_span" and
            unique["candidates"][0]["document"] == path(N - 1), "late indexed match")
    require(not unique["limited"] and unique["import_scope"] == "full_walk" and
            unique["vault_coverage"] == "unverified", "coverage is not guaranteed")
    same = finder.find(source(quote(N - 1), path(N - 1)))
    require(same["status"] == "no_index_match" and finder.queries == 1, "cache and self exclusion")
    repeated = finder.find(source(DUPLICATE))
    require(repeated["verified_count"] == MAX_RELOCATION_ROWS and repeated["limited"], "row cap")
    require(len(finder.buckets[(source(DUPLICATE)["text_hash"], DUPLICATE.encode("utf-8"))]) == MAX_RELOCATION_ROWS + 1,
            "bounded raw bucket")
    (root / path(1)).write_text("Changed.", encoding="utf-8")
    (root / path(2)).unlink()
    for i in (1, 2):
        result = finder.find(source(quote(i)))
        require(result["status"] == "no_verified_indexed_span" and result["limited"], "stale or absent")
    files = IndexedRelocation(con, root)
    for i in range(3, 3 + MAX_RELOCATION_FILES):
        require(files.find(source(quote(i)))["verified_count"] == 1, "within file cap")
    overflow = files.find(source(quote(3 + MAX_RELOCATION_FILES)))
    require(overflow["limited"] and overflow["verified_count"] == 0 and
            len(files.cache) == MAX_RELOCATION_FILES, "file cap")
    queries = IndexedRelocation(con, root)
    for i in range(MAX_RELOCATION_QUERIES):
        require(queries.find(source(f"Absent {i}."))["status"] == "no_index_match", "absent bucket")
    require(queries.find(source("Overflow."))["status"] == "unverified", "query cap")
    require(queries.find(source("Absent 0."))["status"] == "no_index_match" and
            queries.queries == MAX_RELOCATION_QUERIES, "cached query after cap")
    require(not unique["navigation_authorized"] and not repeated["navigation_authorized"], "display only")
    require(con.total_changes == before, "read-only index")
    return dict(status="PASS", documents=N, setup_ms=setup_ms,
                search_ms=round((time.perf_counter() - start) * 1000, 2),
                row_cap=MAX_RELOCATION_ROWS, file_cap=MAX_RELOCATION_FILES,
                query_cap=MAX_RELOCATION_QUERIES)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="dpks-core09-") as temp:
        root = Path(temp).resolve() / "vault"
        root.mkdir()
        con = sqlite3.connect(Path(temp) / "index.sqlite")
        try:
            print(json.dumps(run(root, con), sort_keys=True))
        finally:
            con.close()
