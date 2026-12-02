"""Versioned structural citation snapshots from a verified live revision."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path, PurePosixPath

from .. import FRAGMENTER_VERSION
from ..core.ids import canonical_json, digest, nfc
from .markdown import parse_document, parse_plain_text

MAX_CONTEXT_BYTES = 128_000


def context_digest(source: dict, fragment) -> str:
    """Bind the structural digest to the historical source identity."""
    payload = [1, FRAGMENTER_VERSION, source["document"], source["document_sha"],
               source["fragment_id"], list(source["span"]), source["text_hash"],
               fragment.block_type, fragment.unit_role, fragment.depth,
               list(fragment.heading_path)]
    return hashlib.sha256(canonical_json(payload).encode("utf-8")).hexdigest()


def snapshot_for_fragment(source: dict, fragment) -> dict | None:
    """Snapshot an already parsed fragment of a caller-verified source revision.

    The caller must bind the document hash to the exact parsed input. This
    helper checks fragment identity, not filesystem or document freshness.
    """
    try:
        if (fragment.doc != source["document"] or fragment.id != source["fragment_id"]
                or list(fragment.span) != source["span"] or fragment.text != source["text"]
                or fragment.text_hash != source["text_hash"]):
            return None
        return {"version": 1, "fragmenter": FRAGMENTER_VERSION,
                "sha256": context_digest(source, fragment)}
    except (KeyError, TypeError, ValueError, OverflowError):
        return None


def capture_context(vault: Path, source: dict) -> dict | None:
    """Capture only from the actual accepted bytes, not a mutable index row."""
    try:
        document = source["document"]
        rel = PurePosixPath(document)
        if not document or "\\" in document or rel.is_absolute() or ".." in rel.parts:
            return None
        suffix = rel.suffix.lower()
        if suffix not in (".md", ".markdown", ".txt", ".org"):
            return None
        root = vault.resolve()
        path = (root / document).resolve()
        if not path.is_relative_to(root) or not path.is_file():
            return None
        with path.open("rb") as fh:
            before = os.fstat(fh.fileno())
            raw = fh.read(MAX_CONTEXT_BYTES + 1)
            after = os.fstat(fh.fileno())
            named = path.stat()
        def stamp(s):
            return s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns
        if (len(raw) > MAX_CONTEXT_BYTES or stamp(before) != stamp(after)
                or stamp(after) != stamp(named)
                or hashlib.sha256(raw).hexdigest() != source["document_sha"]):
            return None
        text = raw.decode("utf-8")
        parser = parse_document if suffix in (".md", ".markdown") else parse_plain_text
        matches = [f for f in parser(document, text).fragments
                   if f.id == source["fragment_id"] and list(f.span) == source["span"]
                   and f.text == source["text"] and f.text_hash == source["text_hash"]]
        if len(matches) != 1:
            return None
        return snapshot_for_fragment(source, matches[0])
    except (OSError, KeyError, TypeError, ValueError, RuntimeError, OverflowError):
        return None


def compare_context(source: dict, fragment) -> str:
    snapshot = source.get("context_snapshot")
    if (not isinstance(snapshot, dict) or type(snapshot.get("version")) is not int
            or snapshot["version"] != 1 or snapshot.get("fragmenter") != FRAGMENTER_VERSION):
        return "unverified"
    expected = snapshot.get("sha256")
    if (not isinstance(expected, str) or len(expected) != 64
            or any(c not in "0123456789abcdef" for c in expected)):
        return "unverified"
    try:
        return ("same_saved_context" if context_digest(source, fragment) == expected
                else "changed_saved_context")
    except (KeyError, TypeError, ValueError, OverflowError):
        return "unverified"
