"""Conservative live source revision check; never change accepted knowledge."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path, PurePosixPath

from ..core.ids import digest, nfc

MAX_SOURCE_BYTES = 8_000_000
# At most this many document characters charged for literal searches per document.
MAX_LOCATION_SCAN_CHARS = 32_000_000
# Parsing is optional diagnostics, with a tighter cap than hashing the file.
MAX_FRAGMENT_PARSE_CHARS = 128_000


def _span_status(text: str, source: dict) -> str:
    """Exact historical character coordinates, not semantic or fragment identity."""
    span = source.get("span")
    expected = source.get("text")
    if (not isinstance(span, (list, tuple)) or len(span) != 2 or
            any(type(n) is not int for n in span) or
            not isinstance(expected, str) or not expected.strip() or
            source.get("text_hash") != digest(nfc(expected).strip())):
        return "unverified"
    start, end = span
    if start < 0 or end <= start or end - start != len(expected):
        return "unverified"
    return "same_span" if end <= len(text) and text[start:end] == expected else "different_span"


def _citation_locations(text: str, sources) -> dict:
    """Locate unique literal occurrences in one document, not fragment identity.

    Cache repeated quotes and cap the total charged search work. Overlapping
    occurrences also count as ambiguous; never select the first of several.
    """
    budget = MAX_LOCATION_SCAN_CHARS
    matches = {}
    checks = {}
    for source in sources:
        span_status = _span_status(text, source)
        location_status, candidate = "unverified", None
        if span_status != "unverified":
            quote = source["text"]
            if quote not in matches:
                cost = 2 * len(text) + len(quote)
                if cost <= budget:
                    budget -= cost
                    first = text.find(quote)
                    if first < 0:
                        matches[quote] = ("absent", None)
                    elif text.find(quote, first + 1) >= 0:
                        matches[quote] = ("ambiguous", None)
                    else:
                        matches[quote] = ("unique", first)
            location_status, first = matches.get(quote, ("unverified", None))
            if location_status == "unique":
                candidate = [first, first + len(quote)]
                location_status = ("unique_same_span" if span_status == "same_span"
                                   else "unique_elsewhere")
        checks[id(source)] = {"span_status": span_status,
                              "location_status": location_status,
                              "candidate_span": candidate}
    return checks


def _check_fragment_boundaries(document: str, text: str, sources, checks: dict,
                               indexed_context=None) -> None:
    """Compare unique literal matches with current importer leaf boundaries.

    A matching ID is a structural diagnostic, never evidence of unchanged context.
    No candidate is promoted if literal search was ambiguous or incomplete.
    """
    for check in checks.values():
        check["fragment_status"] = "unverified"
        check["candidate_fragment_id"] = None
        check["indexed_context_status"] = "unverified"
        check["saved_context_status"] = "unverified"
    if len(text) > MAX_FRAGMENT_PARSE_CHARS:
        return
    suffix = PurePosixPath(document).suffix.lower()
    if suffix not in (".md", ".markdown", ".txt", ".org"):
        return
    pending = [s for s in sources if checks[id(s)]["candidate_span"] is not None
               and isinstance(s.get("fragment_id"), str) and s["fragment_id"].startswith("f_")]
    if not pending:
        return
    from ..source.markdown import parse_document, parse_plain_text
    parser = parse_document if suffix in (".md", ".markdown") else parse_plain_text
    try:
        parsed = parser(document, text)
    except (ValueError, RuntimeError, OverflowError):
        return
    wanted = {tuple(checks[id(s)]["candidate_span"]) for s in pending}
    leaves = {}
    for fragment in parsed.fragments:
        if fragment.span in wanted:
            leaves.setdefault(fragment.span, []).append(fragment)
    for source in pending:
        check = checks[id(source)]
        found = leaves.get(tuple(check["candidate_span"]), ())
        if len(found) != 1 or found[0].text != source["text"]:
            check["fragment_status"] = "not_exact_leaf"
            continue
        fragment = found[0]
        check["candidate_fragment_id"] = fragment.id
        check["fragment_status"] = ("same_fragment_id" if fragment.id == source["fragment_id"]
                                    else "different_fragment_id")
        from ..source.context import compare_context
        check["saved_context_status"] = compare_context(source, fragment)
        if indexed_context is not None:
            historical = indexed_context(source)
            if historical is not None:
                current = (fragment.block_type, fragment.unit_role, fragment.depth,
                           tuple(fragment.heading_path))
                check["indexed_context_status"] = ("same_indexed_context" if historical == current
                                                   else "changed_indexed_context")


def source_freshness(kb, vault: Path | None = None, *, record_ids=None, include_spans=False,
                     indexed_context=None, indexed_relocation=None) -> dict:
    """Check original document bytes once per path, independently of the index.

    A changed document is stale even if its fragment might survive. No
    automatic relocation, no reacceptance, no freshness claim for inference.
    Optional span checks compare exact UTF-8-decoded character coordinates
    and look for a unique literal occurrence within a bounded search budget.
    They never upgrade document freshness or establish semantic identity.
    An optional historical-index lookup supplies only a structural comparison,
    not an authoritative historical record.
    """
    if vault is None:
        configured = kb.ws.config().get("vault")
        if isinstance(configured, str) and configured:
            vault = kb.ws.root / configured
    root = Path(vault).resolve() if vault is not None else None
    cache = {}
    span_checks = {}
    by_document = {}

    def sources(provenance):
        for item in provenance:
            if not isinstance(item, dict):
                continue
            if item.get("source_type") in ("vault_note", "human_interpretation"):
                yield item
            merged = item.get("merged_sources")
            if isinstance(merged, list):
                yield from sources(merged)

    selected = (kb.state.records if record_ids is None else
                {rid: kb.state.records[rid] for rid in set(record_ids) if rid in kb.state.records})
    if include_spans:
        for rid in sorted(selected):
            for source in sources(selected[rid].provenance):
                document = source.get("document")
                if isinstance(document, str):
                    by_document.setdefault(document, []).append(source)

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
                    if include_spans:
                        try:
                            text = raw.decode("utf-8")
                        except UnicodeDecodeError:
                            pass  # Document bytes can be checked; coordinates cannot.
                        else:
                            sources_here = by_document.get(document, ())
                            checks = _citation_locations(text, sources_here)
                            _check_fragment_boundaries(document, text, sources_here, checks,
                                                       indexed_context=indexed_context)
                            span_checks.update(checks)
        except (OSError, ValueError, RuntimeError):
            value = ("unverified", None)
        cache[document] = value
        return value

    records = {}
    counts = {"current": 0, "stale": 0, "missing": 0, "unverified": 0, "not_applicable": 0}
    for rid, record in sorted(selected.items()):
        checks = []
        for source in sources(record.provenance):
            expected = source.get("document_sha")
            state, actual = live(source.get("document"))
            if not isinstance(expected, str) or len(expected) != 64:
                state = "unverified"
            elif state == "read":
                state = "current" if actual == expected else "stale"
            check = {"status": state, "expected_sha256": expected if isinstance(expected, str) else None,
                     "actual_sha256": actual}
            if include_spans:
                check.update(span_checks.get(id(source), {"span_status": "unverified",
                                                          "location_status": "unverified",
                                                          "candidate_span": None,
                                                          "fragment_status": "unverified",
                                                          "candidate_fragment_id": None,
                                                          "indexed_context_status": "unverified",
                                                          "saved_context_status": "unverified"}))
            if indexed_relocation is not None:
                check["cross_document"] = (indexed_relocation(source) if state in ("stale", "missing")
                                           else {"status": "not_requested"})
            checks.append(check)
        statuses = {check["status"] for check in checks}
        status = next((s for s in ("missing", "stale", "unverified", "current") if s in statuses),
                      "not_applicable")
        counts[status] += 1
        records[rid] = {"status": status, "sources": checks}
    return {"version": 1, "scope": "document_revision", "derived": "not_evaluated",
            "counts": counts, "records": records,
            "needs_review": any(counts[s] for s in ("stale", "missing", "unverified"))}
