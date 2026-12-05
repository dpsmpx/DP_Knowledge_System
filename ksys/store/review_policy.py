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
from .policy_registry import (HASH, POLICY_ID, relative_path as _relative,
                              transition, validate_policy_shape)

MAX_REQUEST_BYTES = 64 * 1024
MAX_NOTE_BYTES = 2_000_000
MAX_FRAGMENT_CHARS = 2048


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


def _validate_policy(policy, kb: KnowledgeBase):
    scope, predicates = validate_policy_shape(policy)
    if not predicates <= kb.schema.predicates.keys():
        _fail("policy predicates must be declared in schema")
    return scope, predicates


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


def _prepare(kb: KnowledgeBase, vault: Path, request: dict, *, individual=False):
    if not isinstance(request, dict) or set(request) not in (
            {"policy", "selections"}, {"policy_id", "selections"}):
        _fail("expected policy or registered policy ID and explicit selections")
    _check_journal(kb)
    root = _vault_root(vault)
    grant = None
    if "policy_id" in request:
        policy_id = request["policy_id"]
        if not isinstance(policy_id, str) or not POLICY_ID.fullmatch(policy_id):
            _fail("invalid registered policy ID")
        grant = kb.state.review_policies.get(policy_id)
        if (grant is None or grant["revoked_by"] is not None
                or grant["actor"] != kb.journal.actor
                or grant["vault_sha256"] != _json_sha(str(root))):
            _fail("registered policy is absent, revoked, or bound to another actor or vault")
        policy = grant["policy"]
    else:
        policy = request["policy"]
    scope, predicates = _validate_policy(policy, kb)
    if grant is None and policy["id"] in kb.state.review_policies:
        _fail("use registered policy ID; ad-hoc policy cannot replace a registered grant")
    selections = request["selections"]
    minimum = 1 if individual else 2
    if not isinstance(selections, list) or not minimum <= len(selections) <= policy["max_batch"] or (
            individual and len(selections) != 1):
        _fail("selection exceeds policy batch budget")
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
        if grant is not None:
            provenance["review_policy"]["grant_id"] = grant["grant_id"]
        items.append({"node": node, "role": "claim", "provenance": provenance})
        summary.append({"path": name, "sha256": source_sha, "fragment_id": fragment.id,
                        "span": list(fragment.span), "source": fragment.text,
                        "reading_id": option["reading_id"], "ksf": node.ksf(),
                        "node_id": node.id, "role": "claim"})
    payload = None if individual else kb.prepare_reviewed_batch(items)
    for name, (source_sha, _) in sources.items():
        if _sha(_read_regular(_source_path(root, _relative(name)), MAX_NOTE_BYTES)) != source_sha:
            _fail("source changed during policy preflight")
    if individual:
        # Diagnostic only, never issue a confirmation token for a singleton.
        return items, {"items": summary}
    token = _json_sha({"protocol": "dpksys.review_policy.v1",
                       "head": kb.journal.head, "policy_sha256": policy_sha,
                       "vault": str(root), "schema": kb._schema_fingerprint(),
                       "grant_id": grant["grant_id"] if grant else None,
                       "payload": payload})
    return items, {"protocol": "dpksys.review_policy.v1", "status": "eligible",
                   "read_only": True, "automatic": False,
                   "requires_human_confirmation": True, "policy_sha256": policy_sha,
                   "policy_id": policy["id"], "revision": policy["revision"],
                   "grant_id": grant["grant_id"] if grant else None,
                   "journal_head": kb.journal.head, "preview_sha256": token,
                   "items": summary}


def preview_policy_batch(kb: KnowledgeBase, vault: Path, request: dict) -> dict:
    """Read-only; a preview hash is a review binding, not an authorization."""
    return _prepare(kb, vault, request)[1]


def diagnose_registered_batch(kb: KnowledgeBase, vault: Path, request: dict) -> dict:
    """All-or-nothing preview, with per-row diagnostics on a rejected batch.
    Individually eligible rows do not imply that the combination is eligible.
    This endpoint never issues a token for a rejected or singleton batch.
    """
    if not isinstance(request, dict) or set(request) != {"policy_id", "selections"}:
        _fail("registered policy required")
    selections = request["selections"]
    if not isinstance(selections, list) or not 2 <= len(selections) <= 8:
        _fail("invalid batch size")
    try:
        return preview_policy_batch(kb, vault, request)
    except KSError:
        rows = []
        for selection in selections:
            try:
                _prepare(kb, vault, {"policy_id": request["policy_id"],
                                     "selections": [selection]}, individual=True)
                rows.append({"eligible": True})
            except KSError:
                rows.append({"eligible": False})
        return {"protocol": "dpksys.review_policy.v1", "status": "rejected",
                "read_only": True, "automatic": False,
                "requires_human_confirmation": True, "items": rows}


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
            "policy_sha256": report["policy_sha256"], "grant_id": report["grant_id"],
            "count": len(items),
            "journal_id": result.entries[0].id, "journal_head": kb.journal.head}


def _check_journal(kb):
    if kb.readonly or kb.journal.verify() or kb.state.diagnostics:
        _fail("journal is historical, damaged or contains replay diagnostics")


def _vault_root(vault: Path):
    try:
        root = vault.resolve(strict=True)
    except (OSError, RuntimeError) as exc:
        raise KSError(ErrorKind.QUERY_ERROR, "vault unavailable") from exc
    if not root.is_dir():
        _fail("vault is not a directory")
    return root


def list_policy_grants(kb):
    """Local read-only view, including revoked tombstones."""
    import copy
    _check_journal(kb)
    return {"protocol": "dpksys.policy_registry.v1", "journal_head": kb.journal.head,
            "policies": [copy.deepcopy(kb.state.review_policies[key])
                         for key in sorted(kb.state.review_policies)]}


def _prepare_registry(kb, op, *, policy=None, vault=None, policy_id=None):
    _check_journal(kb)
    if op == "policy_grant":
        scope, _ = _validate_policy(policy, kb)
        root = _vault_root(vault)
        if not _source_path(root, scope).is_dir():
            _fail("policy scope must be an existing directory")
        prior = kb.state.review_policies.get(policy["id"])
        data = {"version": 1, "policy": policy, "vault_sha256": _json_sha(str(root)),
                "previous_grant": prior["grant_id"] if prior else None}
    elif op == "policy_revoke":
        if not isinstance(policy_id, str) or not POLICY_ID.fullmatch(policy_id):
            _fail("invalid registered policy ID")
        prior = kb.state.review_policies.get(policy_id)
        data = {"version": 1, "policy_id": policy_id,
                "grant_id": prior["grant_id"] if prior else None}
    else:
        _fail("unknown policy registry operation")
    transition(kb.state.review_policies, op, data, kb.journal.actor, "preview")
    token = _json_sha({"protocol": "dpksys.policy_registry.v1", "op": op,
                       "head": kb.journal.head, "actor": kb.journal.actor,
                       "schema": kb._schema_fingerprint(), "data": data})
    return data, {"protocol": "dpksys.policy_registry.v1", "operation": op,
                  "read_only": True, "requires_human_confirmation": True,
                  "journal_head": kb.journal.head, "preview_sha256": token,
                  "data": data}


def preview_registry_change(kb, op, **kwargs):
    return _prepare_registry(kb, op, **kwargs)[1]


def apply_registry_change(kb, op, expected_preview_sha256, *, confirmed=False, **kwargs):
    if confirmed is not True:
        _fail("explicit human confirmation required")
    if not kb.ws.journal_path.is_file():
        _fail("initialize the workspace before changing policy grants")
    data, report = _prepare_registry(kb, op, **kwargs)
    if report["preview_sha256"] != expected_preview_sha256:
        _fail("policy registry preview is stale")
    event, _, _ = kb._commit(op, data, note="Explicit human policy registry decision")
    return {"protocol": report["protocol"], "operation": op, "status": "applied",
            "journal_id": event.id, "journal_head": kb.journal.head}
