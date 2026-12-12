"""Bounded cross-document citation hints from the disposable index.

Only exact indexed spans in independently checked live revisions count.
Absence or uniqueness is never asserted for the whole vault.
"""
from __future__ import annotations

import hashlib
import os
import sqlite3
from pathlib import Path, PurePosixPath

from .freshness import _span_status

MAX_RELOCATION_ROWS = 16
MAX_RELOCATION_QUERIES = 64
MAX_RELOCATION_FILES = 32
MAX_RELOCATION_BYTES = 128_000


class IndexedRelocation:
    def __init__(self, con, vault: Path | None, *, markdown_only=False, skip_hidden=False):
        self.con = con
        self.extensions = (".md", ".markdown") if markdown_only else (".md", ".markdown", ".txt", ".org")
        self.skip_hidden = skip_hidden
        self.root = None
        self.cache = {}
        self.buckets = {}
        self.queries = 0
        self.import_scope = "unknown"
        try:
            if vault is not None:
                root = vault.resolve()
                row = con.execute("SELECT value FROM meta WHERE key='vault_root'").fetchone()
                if root.is_dir() and row and row[0] == str(root):
                    self.root = root
                    scope = con.execute(
                        "SELECT value FROM meta WHERE key='citation_import_scope_v1'").fetchone()
                    if scope and scope[0] in ("partial", "filtered", "full_walk"):
                        self.import_scope = scope[0]
        except (OSError, ValueError, RuntimeError, sqlite3.Error):
            pass

    def _live(self, document):
        if document in self.cache:
            return self.cache[document]
        if len(self.cache) >= MAX_RELOCATION_FILES:
            return None
        self.cache[document] = None
        try:
            rel = PurePosixPath(document)
            if (not document or "\\" in document or rel.is_absolute() or ".." in rel.parts
                    or rel.suffix.lower() not in self.extensions
                    or (self.skip_hidden and any(part.startswith(".") for part in rel.parts))):
                return None
            path = (self.root / document).resolve()
            if (not path.is_relative_to(self.root)
                    or path.relative_to(self.root).as_posix() != document or not path.is_file()):
                return None
            with path.open("rb") as fh:
                before = os.fstat(fh.fileno())
                raw = fh.read(MAX_RELOCATION_BYTES + 1)
                after = os.fstat(fh.fileno())
            named = path.stat()
            def stamp(s):
                return s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns
            if (len(raw) > MAX_RELOCATION_BYTES or stamp(before) != stamp(after)
                    or stamp(after) != stamp(named)):
                return None
            value = (hashlib.sha256(raw).hexdigest(), raw.decode("utf-8"))
            self.cache[document] = value
            return value
        except (OSError, TypeError, ValueError, RuntimeError):
            return None

    def find(self, source: dict) -> dict:
        result = {"status": "unverified", "scope": "indexed_other_documents",
                  "limited": True, "verified_count": 0, "candidates": [],
                  "navigation_authorized": False,
                  "import_scope": self.import_scope, "vault_coverage": "unverified"}
        if self.root is None:
            return result
        try:
            quote = source.get("text")
            if (not isinstance(quote, str) or len(quote) > MAX_RELOCATION_BYTES
                    or not isinstance(source.get("document"), str)):
                return result
            literal_utf8 = quote.encode("utf-8")
            if (len(literal_utf8) > MAX_RELOCATION_BYTES
                    or _span_status("", source) == "unverified"):
                return result
            # UTF-8 bytes preserve exact literal equality without retaining
            # wide Python Unicode strings in the bucket keys. Distinct paths
            # still exclude their own document independently.
            bucket = (source["text_hash"], literal_utf8)
            if bucket not in self.buckets:
                if self.queries >= MAX_RELOCATION_QUERIES:
                    return result
                self.queries += 1
                # Bound raw rows before filtering even large duplicate groups.
                self.buckets[bucket] = self.con.execute(
                    "SELECT f.doc, f.id, f.start, f.end, d.sha256, d.status, f.text=? "
                    "FROM fragments f INDEXED BY fragments_text_hash "
                    "LEFT JOIN documents d ON d.path=f.doc WHERE f.text_hash=? "
                    "ORDER BY f.rowid LIMIT ?",
                    (source["text"], source["text_hash"], MAX_RELOCATION_ROWS + 1)).fetchall()
            rows = self.buckets[bucket]
        except (sqlite3.Error, TypeError, ValueError, OverflowError):
            return result
        limited = len(rows) > MAX_RELOCATION_ROWS
        indexed = 0
        seen = set()
        for document, fid, start, end, expected, state, exact in rows[:MAX_RELOCATION_ROWS]:
            if document == source["document"] or not exact:
                continue
            indexed += 1
            if (not isinstance(document, str) or not isinstance(fid, str)
                    or state != "PARSED" or not isinstance(expected, str)
                    or type(start) is not int or type(end) is not int
                    or start < 0 or end - start != len(source["text"])):
                limited = True
                continue
            live = self._live(document)
            if live is None or live[0] != expected or live[1][start:end] != source["text"]:
                limited = True
                continue
            key = (document, start, end)
            if key in seen:
                continue
            seen.add(key)
            result["candidates"].append({"document": document, "fragment_id": fid,
                                         "span": [start, end], "document_sha": expected})
        count = len(result["candidates"])
        result.update(verified_count=count, limited=limited,
                      status=("multiple_verified_indexed_spans" if count > 1 else
                              "one_verified_indexed_span" if count == 1 else
                              "no_verified_indexed_span" if indexed or limited else
                              "no_index_match"))
        return result
