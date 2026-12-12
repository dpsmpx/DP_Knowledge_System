"""Replayable local policy grants; no automatic execution capability.

Pure transition validation is shared by the human management API and replay.
The journal is the authority; the registry is just a projection of its prefix.
"""
from __future__ import annotations

import copy
import hashlib
import re
from pathlib import PurePosixPath

from ..core.errors import ErrorKind, KSError
from ..core.ids import canonical_json

HASH = re.compile(r"[0-9a-f]{64}")
POLICY_ID = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}")
PREDICATE = re.compile(r"[a-z][a-z0-9_]{0,63}")
MAX_POLICIES = 128


def fail(message):
    raise KSError(ErrorKind.QUERY_ERROR, message)


def json_sha(value):
    return hashlib.sha256(canonical_json(value).encode("utf-8")).hexdigest()


def relative_path(value, *, directory=False):
    if (not isinstance(value, str) or not value or len(value) > 512
            or "\\" in value or ":" in value or "\x00" in value):
        fail("invalid vault-relative policy path")
    path = PurePosixPath(value)
    if (path.is_absolute() or path.as_posix() != value or not path.parts
            or any(part.startswith(".") for part in path.parts)):
        fail("noncanonical or hidden policy path")
    if not directory and path.suffix.lower() not in (".md", ".markdown"):
        fail("policy sources must be Markdown")
    return path


def validate_policy_shape(policy):
    fields = {"version", "id", "revision", "enabled", "scope", "predicates", "max_batch"}
    if not isinstance(policy, dict) or set(policy) != fields:
        fail("invalid policy fields")
    if (type(policy["version"]) is not int or policy["version"] != 1
            or not isinstance(policy["id"], str) or not POLICY_ID.fullmatch(policy["id"])
            or type(policy["revision"]) is not int or not 1 <= policy["revision"] <= 1_000_000
            or type(policy["enabled"]) is not bool
            or type(policy["max_batch"]) is not int or not 2 <= policy["max_batch"] <= 8):
        fail("invalid policy version, identity or budget")
    if not policy["enabled"]:
        fail("policy is disabled")
    scope = relative_path(policy["scope"], directory=True)
    predicates = policy["predicates"]
    if (not isinstance(predicates, list) or not 1 <= len(predicates) <= 16
            or any(not isinstance(p, str) or not PREDICATE.fullmatch(p) for p in predicates)
            or len(set(predicates)) != len(predicates)):
        fail("policy predicates must be distinct valid identifiers")
    return scope, frozenset(predicates)


def transition(registry, op, data, actor, event_id):
    """Return one replacement record or raise, without changing registry."""
    if not isinstance(actor, str) or not actor or not isinstance(data, dict):
        fail("invalid policy event")
    if op == "policy_grant":
        if set(data) != {"version", "policy", "vault_sha256", "previous_grant"}:
            fail("invalid policy grant fields")
        if type(data["version"]) is not int or data["version"] != 1:
            fail("unsupported policy grant version")
        policy = data["policy"]
        validate_policy_shape(policy)
        vault_sha = data["vault_sha256"]
        if not isinstance(vault_sha, str) or not HASH.fullmatch(vault_sha):
            fail("invalid vault identity")
        prior = registry.get(policy["id"])
        if prior is None:
            if len(registry) >= MAX_POLICIES or policy["revision"] != 1 or data["previous_grant"] is not None:
                fail("new policy requires revision one and available registry capacity")
        elif (prior["actor"] != actor or prior["vault_sha256"] != vault_sha
              or policy["revision"] != prior["policy"]["revision"] + 1
              or data["previous_grant"] != prior["grant_id"]):
            fail("policy revision, actor, vault or predecessor mismatch")
        return {"policy": copy.deepcopy(policy), "policy_sha256": json_sha(policy),
                "vault_sha256": vault_sha, "actor": actor,
                "grant_id": event_id, "revoked_by": None}
    if op == "policy_revoke":
        if (set(data) != {"version", "policy_id", "grant_id"}
                or type(data["version"]) is not int or data["version"] != 1
                or not isinstance(data["policy_id"], str)
                or not POLICY_ID.fullmatch(data["policy_id"])):
            fail("invalid policy revocation fields")
        prior = registry.get(data["policy_id"])
        if (prior is None or prior["revoked_by"] is not None or prior["actor"] != actor
                or prior["grant_id"] != data["grant_id"]):
            fail("policy grant is absent, revoked or owned by another actor")
        return {**copy.deepcopy(prior), "revoked_by": event_id}
    fail("unknown policy registry operation")


def verify_registered_item(registry, item, node, actor):
    """Validate historical registered provenance at its journal position.

    Existing ad-hoc V1 events with no grant_id remain readable. Registered
    claims require the exact active grant, scope and predicate.
    """
    provenance = item["provenance"]
    meta = provenance.get("review_policy")
    if not isinstance(meta, dict):
        return
    policy_id = meta.get("id")
    if "grant_id" not in meta:
        if isinstance(policy_id, str) and policy_id in registry:
            fail("registered policy requires grant provenance")
        return
    if not isinstance(policy_id, str):
        fail("invalid registered policy provenance")
    grant = registry.get(policy_id)
    if (grant is None or grant["revoked_by"] is not None or grant["actor"] != actor
            or meta.get("grant_id") != grant["grant_id"]
            or meta.get("sha256") != grant["policy_sha256"]
            or type(meta.get("version")) is not int or meta["version"] != 1
            or type(meta.get("revision")) is not int
            or meta["revision"] != grant["policy"]["revision"]
            or meta.get("authorization") != "explicit_human_confirmation"):
        fail("registered policy provenance is stale or invalid")
    policy = grant["policy"]
    path = relative_path(provenance.get("document"))
    if (node.TYPE != "claim" or node.assertion.negated
            or node.assertion.atom.predicate not in policy["predicates"]
            or relative_path(policy["scope"], directory=True) not in path.parents
            or provenance.get("source_type") != "vault_note"
            or not isinstance(provenance.get("document_sha"), str)
            or not HASH.fullmatch(provenance["document_sha"])):
        fail("registered policy item exceeds grant scope")
