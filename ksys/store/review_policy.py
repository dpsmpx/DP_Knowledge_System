"""Versioned, explicitly scoped policy-assisted batch review.

V1 is deliberately human-confirmed, claim-only and local. A policy is not an
authorization to run automatically; an eligible preview never changes state.
"""
from __future__ import annotations

import hashlib
import json
import re
import stat
from pathlib import Path, PurePosixPath

from ..core.errors import ErrorKind, KSError
from ..core.ids import canonical_json
from ..ir.nodes import Claim, Fact
from ..source.markdown import parse_document
from .kb import KnowledgeBase, convert_role

MAX_REQUEST_BYTES = 64 * 1024
MAX_NOTE_BYTES = 2_000_000
MAX_FRAGMENT_CHARS = 2048
HASH = re.compile(r"[0-9a-f]{64}")
POLICY_ID = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}")
PREDICATE = re.compile(r"[a-z][a-z0-9_]{0,63}")


def _fail(message: str):
    raise KSError(ErrorKind.QUERY_ERROR, message)


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _json_sha(value) -> str:
    return _sha(canonical_json(value).encode("utf-8"))


def _unique_pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            _fail("duplicate JSON field")
        result[key] = value
    return result


def _read_regular(path: Path, limit: int) -> bytes:
    try:
        if not stat.S_ISREG(path.stat().st_mode):
            _fail("expected a regular file")
        with path.open("rb") as stream:
            data = stream.read(limit + 1)
    except OSError as exc:
        raise KSError(ErrorKind.QUERY_ERROR, "policy input or source unavailable") from exc
    if len(data) > limit:
        _fail("policy input or source exceeds byte limit")
    return data


def load_request(path: Path) -> dict:
    try:
        result = json.loads(_read_regular(path, MAX_REQUEST_BYTES).decode("utf-8"),
                            object_pairs_hook=_unique_pairs)
    except (ValueError, UnicodeError, RecursionError) as exc:
        raise KSError(ErrorKind.QUERY_ERROR, "invalid policy request JSON") from exc
    if not isinstance(result, dict):
        _fail("policy request must be an object")
    return result


def _relative(value, *, directory=False) -> PurePosixPath:
    if (not isinstance(value, str) or not value or len(value) > 512
            or "\\" in value or ":" in value or "\x00" in value):
        _fail("invalid vault-relative policy path")
    path = PurePosixPath(value)
    if (path.is_absolute() or path.as_posix() != value or not path.parts
            or any(part.startswith(".") for part in path.parts)):
        _fail("noncanonical or hidden policy path")
    if not directory and path.suffix.lower() not in (".md", ".markdown"):
        _fail("policy sources must be Markdown")
    return path


def _validate_policy(policy, kb: KnowledgeBase):
    fields = {"version", "id", "revision", "enabled", "scope", "predicates", "max_batch"}
    if not isinstance(policy, dict) or set(policy) != fields:
        _fail("invalid policy fields")
    if (type(policy["version"]) is not int or policy["version"] != 1
            or not isinstance(policy["id"], str) or not POLICY_ID.fullmatch(policy["id"])
            or type(policy["revision"]) is not int or not 1 <= policy["revision"] <= 1_000_000
            or type(policy["enabled"]) is not bool
            or type(policy["max_batch"]) is not int or not 2 <= policy["max_batch"] <= 8):
        _fail("invalid policy version, identity or budget")
    if not policy["enabled"]:
        _fail("policy is disabled")
    scope = _relative(policy["scope"], directory=True)
    predicates = policy["predicates"]
    if (not isinstance(predicates, list) or not 1 <= len(predicates) <= 16
            or any(not isinstance(p, str) or not PREDICATE.fullmatch(p)
                   or p not in kb.schema.predicates for p in predicates)
            or len(set(predicates)) != len(predicates)):
        _fail("policy predicates must be distinct declared schema predicates")
    return scope, frozenset(predicates)


def _source_path(root: Path, relative: PurePosixPath) -> Path:
    current = root
    for part in relative.parts:
        current = current / part
        if current.is_symlink():
            _fail("symbolic links are not allowed in policy sources")
    try:
        if current.resolve(strict=True) != current:
            _fail("source path changed or escaped its scope")
    except (OSError, RuntimeError) as exc:
        raise KSError(ErrorKind.QUERY_ERROR, "policy source unavailable") from exc
    return current


def _prepare(kb: KnowledgeBase, vault: Path, request: dict):
    if not isinstance(request, dict) or set(request) != {"policy", "selections"}:
        _fail("expected policy and explicit selections")
    policy = request["policy"]
    scope, predicates = _validate_policy(policy, kb)
    selections = request["selections"]
    if not isinstance(selections, list) or not 2 <= len(selections) <= policy["max_batch"]:
        _fail("selection exceeds policy batch budget")
    if kb.readonly or kb.journal.verify() or kb.state.diagnostics:
        _fail("journal is historical, damaged or contains replay diagnostics")
    try:
        root = vault.resolve(strict=True)
    except (OSError, RuntimeError) as exc:
        raise KSError(ErrorKind.QUERY_ERROR, "vault unavailable") from exc
    if not root.is_dir():
        _fail("vault is not a directory")
    policy_sha = _json_sha(policy)
    sources = {}
    seen = set()
    items = []
    summary = []
    for selection in selections:
        if (not isinstance(selection, dict)
                or set(selection) != {"path", "sha256", "fragment_id"}
                or not isinstance(selection["sha256"], str)
                or not HASH.fullmatch(selection["sha256"])
                or not isinstance(selection["fragment_id"], str)
                or not re.fullmatch(r"f_[0-9a-f]{16}", selection["fragment_id"])):
            _fail("invalid source selection")
        relative = _relative(selection["path"])
        if scope not in relative.parents:
            _fail("source lies outside policy scope")
        name = relative.as_posix()
        if (name, selection["fragment_id"]) in seen:
            _fail("duplicate source selection")
        seen.add((name, selection["fragment_id"]))
        if name not in sources:
            raw = _read_regular(_source_path(root, relative), MAX_NOTE_BYTES)
            try:
                markdown = raw.decode("utf-8")
            except UnicodeError as exc:
                raise KSError(ErrorKind.QUERY_ERROR, "source is not valid UTF-8") from exc
            document = parse_document(name, markdown)
            if document.warnings:
                _fail("source parser reported warnings")
            sources[name] = (_sha(raw), document)
        source_sha, document = sources[name]
        if source_sha != selection["sha256"]:
            _fail("source SHA-256 changed")
        matches = [f for f in document.fragments if f.id == selection["fragment_id"]]
        if len(matches) != 1:
            _fail("fragment identity missing or ambiguous")
        fragment = matches[0]
        if (fragment.block_type not in ("paragraph", "list_item")
                or fragment.unit_role != "sentence"
                or not 0 < len(fragment.text) <= MAX_FRAGMENT_CHARS
                or not 0 < len(fragment.plain) <= MAX_FRAGMENT_CHARS
                or document.text[slice(*fragment.span)] != fragment.text):
            _fail("fragment is not a bounded ordinary sentence")
        preview = kb.preview(fragment.plain, origin=fragment.id, mode="import")
        if (preview.formalization.status != "FORMALIZED"
                or preview.formalization.syntax != "cnl"
                or len(preview.options) != 1):
            _fail("policy requires exactly one complete CNL reading")
        option = preview.options[0]
        if (len(option["nodes"]) != 1 or option["unresolved"] or option["diagnostics"]
                or option["conflicts"] or option["known"] or option["rejected_before"]):
            _fail("candidate is unresolved, known, conflicting or has diagnostics")
        node = option["nodes"][0]
        if not isinstance(node, (Claim, Fact)) or node.assertion.negated:
            _fail("policy V1 only supports positive statements as claims")
        if node.assertion.atom.predicate not in predicates:
            _fail("predicate is outside policy allowlist")
        node = convert_role(node, "claim")
        provenance = {
            "source_type": "vault_note", "document": name, "document_sha": source_sha,
            "fragment_id": fragment.id, "locator": fragment.locator,
            "span": list(fragment.span), "text": fragment.text, "text_hash": fragment.text_hash,
            "extraction": {"method": "cnl", "reading_id": option["reading_id"]},
            "review_policy": {"id": policy["id"], "revision": policy["revision"],
                              "version": 1, "sha256": policy_sha,
                              "authorization": "explicit_human_confirmation"},
        }
        items.append({"node": node, "role": "claim", "provenance": provenance})
        summary.append({"path": name, "sha256": source_sha, "fragment_id": fragment.id,
                        "span": list(fragment.span), "source": fragment.text,
                        "reading_id": option["reading_id"], "ksf": node.ksf(),
                        "node_id": node.id, "role": "claim"})
    payload = kb.prepare_reviewed_batch(items)
    for name, (source_sha, _) in sources.items():
        if _sha(_read_regular(_source_path(root, _relative(name)), MAX_NOTE_BYTES)) != source_sha:
            _fail("source changed during policy preflight")
    token = _json_sha({"protocol": "dpksys.review_policy.v1",
                       "head": kb.journal.head, "policy_sha256": policy_sha,
                       "vault": str(root), "schema": kb._schema_fingerprint(),
                       "payload": payload})
    return items, {"protocol": "dpksys.review_policy.v1", "status": "eligible",
                   "read_only": True, "automatic": False,
                   "requires_human_confirmation": True, "policy_sha256": policy_sha,
                   "policy_id": policy["id"], "revision": policy["revision"],
                   "journal_head": kb.journal.head, "preview_sha256": token,
                   "items": summary}


def preview_policy_batch(kb: KnowledgeBase, vault: Path, request: dict) -> dict:
    """Read-only; a preview hash is a review binding, not an authorization."""
    return _prepare(kb, vault, request)[1]


def apply_policy_batch(kb: KnowledgeBase, vault: Path, request: dict,
                       expected_preview_sha256: str, *, confirmed: bool = False) -> dict:
    """Revalidate all inputs and commit one existing V2 human batch event."""
    if confirmed is not True:
        _fail("explicit human confirmation required")
    if not isinstance(expected_preview_sha256, str) or not HASH.fullmatch(expected_preview_sha256):
        _fail("valid preview SHA-256 required")
    if not kb.ws.journal_path.is_file():
        _fail("initialize the workspace before applying a policy batch")
    items, report = _prepare(kb, vault, request)
    if report["preview_sha256"] != expected_preview_sha256:
        _fail("policy, source, schema or journal changed after preview")
    result = kb.batch_accept_reviewed(items, note="Explicit human policy-assisted claim batch")
    return {"protocol": report["protocol"], "status": "applied", "automatic": False,
            "policy_sha256": report["policy_sha256"], "count": len(items),
            "journal_id": result.entries[0].id, "journal_head": kb.journal.head}
