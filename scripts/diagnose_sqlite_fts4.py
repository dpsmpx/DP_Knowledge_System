#!/usr/bin/env python3
"""SQLITE-46: compare SQLite modes on a disposable FTS4 fixture only."""
from contextlib import closing
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile


PROBES = {
    "global": "PRAGMA quick_check(1)",
    "notes": "PRAGMA quick_check(notes)",
    "fts": "PRAGMA quick_check(documents_fts)",
}
INTEGRITY = "INSERT INTO documents_fts(documents_fts) VALUES('integrity-check')"


def require(condition, label):
    if not condition:
        raise AssertionError(label)


def quick_checks(con):
    """Report only fixed probe names. An authorization request is not a write."""
    results = {}
    insert_requests = []

    def observe(action, table, column, database, trigger):
        if action == sqlite3.SQLITE_INSERT and table == "documents_fts":
            if key not in insert_requests:
                insert_requests.append(key)
        return sqlite3.SQLITE_OK

    con.set_authorizer(observe)
    try:
        for key, query in PROBES.items():
            try:
                rows = con.execute(query).fetchall()
                results[key] = "ok" if rows == [("ok",)] else "not-ok"
            except sqlite3.DatabaseError:
                results[key] = "unavailable"
    finally:
        con.set_authorizer(None)
    return results, insert_requests


def file_hash(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def compare_modes(file):
    """Reopen each mode on the same bytes, outside any write transaction."""
    checks, requests = {}, {}
    before = file_hash(file)
    for name in ("read_only", "query_only", "read_write"):
        mode = "ro" if name == "read_only" else "rw"
        with closing(sqlite3.connect(file.as_uri() + "?mode=" + mode, uri=True)) as con:
            if name == "query_only":
                con.execute("PRAGMA query_only=ON")
                require(con.execute("PRAGMA query_only").fetchone() == (1,), "query_only unavailable")
            checks[name], requests[name] = quick_checks(con)
        require(file_hash(file) == before, "quick_check changed fixture bytes")
    return checks, requests


def require_fts_rejection(con):
    try:
        con.execute(INTEGRITY)
    except sqlite3.DatabaseError as exc:
        # A locked database, missing module or arbitrary SQL failure cannot
        # substitute for observing SQLite's own corruption result.
        if getattr(exc, "sqlite_errorcode", 0) & 0xff != sqlite3.SQLITE_CORRUPT:
            raise
        return exc.sqlite_errorname
    raise AssertionError("FTS integrity-check accepted inconsistent fixture")


def run(root=None):
    # Even callers supplying a parent directory cannot select a database file.
    with tempfile.TemporaryDirectory(prefix="dpks-sqlite46-", dir=root) as temp:
        file = Path(temp).resolve() / "fixture.sqlite"
        with closing(sqlite3.connect(file)) as con:
            con.executescript("""
                CREATE TABLE notes(id INTEGER PRIMARY KEY, path TEXT NOT NULL);
                CREATE VIRTUAL TABLE documents_fts USING fts4(path,title,body,tokenize=unicode61);
                INSERT INTO notes VALUES(1,'qa.md');
                INSERT INTO documents_fts(docid,path,title,body)
                    VALUES(1,'qa.md','Synthetic','amber otter');
            """)
        healthy, healthy_requests = compare_modes(file)
        with closing(sqlite3.connect(file.as_uri() + "?mode=rw", uri=True)) as con:
            con.execute(INTEGRITY)
            con.commit()
            require(con.execute("SELECT COUNT(*) FROM documents_fts").fetchone()[0] == 1,
                    "healthy fixture row count")
            # Deliberately change the test content without updating the inverted index.
            con.execute("UPDATE documents_fts_content SET c2body='violet fox'")
            con.commit()
        corrupt, corrupt_requests = compare_modes(file)
        with closing(sqlite3.connect(file.as_uri() + "?mode=rw", uri=True)) as con:
            require(con.execute("SELECT COUNT(*) FROM documents_fts").fetchone()[0] == 1,
                    "corrupt fixture row count")
            stale = con.execute("SELECT body FROM documents_fts WHERE documents_fts MATCH 'amber'").fetchall()
            require(stale == [("violet fox",)], "expected stale term still matched")
            error = require_fts_rejection(con)

    return {"status": "PASS", "sqlite_version": sqlite3.sqlite_version,
            "healthy_read_only": healthy["read_only"], "healthy_read_write": healthy["read_write"],
            "healthy_query_only": healthy["query_only"],
            "mode_discrepancy": healthy["read_only"] != healthy["read_write"],
            "read_only_db_bytes_unchanged": True, "healthy_integrity": "ok",
            "corrupt_quick_checks": corrupt["read_write"], "corrupt_read_only": corrupt["read_only"],
            "corrupt_query_only": corrupt["query_only"], "corrupt_integrity": "rejected",
            "corrupt_error": error, "row_count_unchanged": True, "stale_term_matched": True,
            "fts_insert_requests": {"healthy": healthy_requests, "corrupt": corrupt_requests}}


if __name__ == "__main__":
    print(json.dumps(run(), sort_keys=True))
