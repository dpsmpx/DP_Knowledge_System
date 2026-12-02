#!/usr/bin/env python3
"""Synthetic SQLite FTS4 diagnostics; no existing database is accepted."""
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
    results = {}
    for key, query in PROBES.items():
        try:
            rows = con.execute(query).fetchall()
            results[key] = "ok" if rows == [("ok",)] else "not-ok"
        except sqlite3.DatabaseError:
            results[key] = "unavailable"
    return results


def file_hash(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(root):
    file = root / "fixture.sqlite"
    uri = file.as_uri()
    with closing(sqlite3.connect(file)) as con:
        con.executescript("""
            CREATE TABLE notes(id INTEGER PRIMARY KEY, path TEXT NOT NULL);
            CREATE VIRTUAL TABLE documents_fts USING fts4(path,title,body,tokenize=unicode61);
            INSERT INTO notes VALUES(1,'qa.md');
            INSERT INTO documents_fts(docid,path,title,body)
                VALUES(1,'qa.md','Synthetic','amber otter');
        """)
        con.commit()
    before = file_hash(file)
    with closing(sqlite3.connect(uri + "?mode=ro", uri=True)) as con:
        readonly = quick_checks(con)
    require(file_hash(file) == before, "read-only fixture database bytes changed")
    with closing(sqlite3.connect(uri + "?mode=rw", uri=True)) as con:
        readwrite = quick_checks(con)
        con.execute(INTEGRITY)
        con.commit()
        require(con.execute("SELECT COUNT(*) FROM documents_fts").fetchone()[0] == 1,
                "healthy fixture row count")
        # Only the disposable fixture's shadow content is deliberately damaged.
        con.execute("UPDATE documents_fts_content SET c2body='violet fox'")
        con.commit()
        require(con.execute("SELECT COUNT(*) FROM documents_fts").fetchone()[0] == 1,
                "corrupt fixture row count")
        corrupt = quick_checks(con)
        try:
            con.execute(INTEGRITY)
        except sqlite3.DatabaseError as exc:
            # Some supported Python versions lack extended SQLite attributes.
            error = getattr(exc, "sqlite_errorname", "DatabaseError")
        else:
            raise AssertionError("FTS integrity-check accepted inconsistent fixture")
    return {"status": "PASS", "sqlite_version": sqlite3.sqlite_version,
            "healthy_read_only": readonly, "healthy_read_write": readwrite,
            "mode_discrepancy": readonly != readwrite,
            "read_only_db_bytes_unchanged": True,
            "healthy_integrity": "ok", "corrupt_quick_checks": corrupt,
            "corrupt_integrity": "rejected", "corrupt_error": error,
            "row_count_unchanged": True}


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="dpks-sqlite46-") as temp:
        print(json.dumps(run(Path(temp).resolve()), sort_keys=True))
