"""Read-only causal review adapted from the Stage 21 comparison design.

The caller supplies full prefix commitments from independently replay-validated
journals. This module cannot authorize a merge, mutation, or peer trust.
"""
from __future__ import annotations

import json

PAGE = 40
MAX_EVENTS = 100_000
MAX_DETAIL_BYTES = 16_384


def _events(content):
    result = [json.loads(line) for line in content.split("\n") if line.strip()]
    if len(result) > MAX_EVENTS:
        raise ValueError("Peer history too large")
    return result


def _targets(event):
    """Known explicit targets only; unknown/global effects stay conservative."""
    data = event["data"]
    op = event["op"]
    targets = set()

    def add(namespace, value):
        if not isinstance(value, str) or not value:
            raise ValueError("Unknown event target")
        targets.add((namespace, value))

    def many(namespace, values):
        if not isinstance(values, list):
            raise ValueError("Unknown event targets")
        for value in values:
            add(namespace, value)

    def node(value):
        if not isinstance(value, dict):
            raise ValueError("Unknown node")
        add("node", value.get("id"))

    try:
        if op == "peer_review":
            return targets, True  # Audit receipt, no knowledge effects.
        if op == "retract":
            add("node", data.get("target"))
        elif op == "reject":
            many("node", data.get("targets", []))
            many("candidate", data.get("candidates", []))
        elif op == "defer":
            many("candidate", data.get("candidates", []))
        elif op == "label":
            add("label", data.get("key"))
        elif op == "accept":
            node(data.get("node"))
            # Acceptance may also update readings, labels, policy or inference.
            return targets, False
        elif op == "batch_accept":
            for item in data["items"]:
                node(item["node"])
            return targets, False
        elif op in ("revise", "split", "merge"):
            if op == "merge":
                many("node", data.get("targets"))
            else:
                add("node", data.get("target"))
            if op == "split":
                for item in data["nodes"]:
                    node(item)
            else:
                node(data.get("node"))
            return targets, False
        else:
            return targets, False
        return targets, bool(targets)
    except (ValueError, KeyError, TypeError, AttributeError):
        return targets, False


def compare_histories(local_content, remote_content, local_commits, remote_commits,
                      offset=0, detail_seq=-1):
    if (type(offset) is not int or offset < 0 or offset > MAX_EVENTS
            or type(detail_seq) is not int or not -1 <= detail_seq <= MAX_EVENTS):
        raise ValueError("Invalid peer review page")
    local, remote = _events(local_content), _events(remote_content)
    if len(local) != len(local_commits) or len(remote) != len(remote_commits):
        raise ValueError("History commitment inventory differs")
    common = 0
    while common < min(len(local), len(remote)) and local_commits[common] == remote_commits[common]:
        common += 1
    if common == len(local) == len(remote):
        relation = "identical"
    elif common == len(local):
        relation = "local_prefix"
    elif common == len(remote):
        relation = "remote_prefix"
    elif common == 0:
        relation = "unrelated"
    else:
        relation = "diverged"
    local_targets = set()
    local_unknown = False
    for event in local[common:]:
        targets, known = _targets(event)
        local_targets.update(targets)
        local_unknown |= not known
    remote_only = remote[common:]
    rows = []
    possible = 0
    unknown = local_unknown
    detail = None
    for i, event in enumerate(remote_only):
        targets, known = _targets(event)
        unknown |= not known
        conflict = (relation == "unrelated" or local_unknown or not known
                    or bool(targets & local_targets))
        possible += int(conflict)
        if offset <= i < offset + PAGE:
            rows.append({"seq": event["seq"], "operation": event["op"],
                         "possible_conflict": conflict})
        if detail_seq == event["seq"]:
            encoded = json.dumps(event, ensure_ascii=False, sort_keys=True)
            raw = encoded.encode("utf-8")
            detail = {"seq": event["seq"], "operation": event["op"],
                      "possible_conflict": conflict, "truncated": len(raw) > MAX_DETAIL_BYTES,
                      "event_json": raw[:MAX_DETAIL_BYTES].decode("utf-8", errors="ignore")}
    if detail_seq >= 0 and detail is None:
        raise ValueError("Selected event is not a foreign-only event")
    result = {"relation": relation, "common_events": common,
              "local_only": len(local) - common, "remote_only": len(remote_only),
              "possible_conflict_events": possible,
              "has_unclassified_operations": unknown, "events": rows,
              "has_more": offset + len(rows) < len(remote_only),
              "read_only": True, "automatic_merge": False}
    if detail is not None:
        result["detail"] = detail
    return result
