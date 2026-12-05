"""Human-directed causal receipts. No trust inference or automatic replay."""
from __future__ import annotations

import json
import re
import unicodedata

ADOPTIONS = {"adopt_label": "label", "adopt_statement": "accept", "adopt_retract": "retract",
             "adopt_revise": "revise", "adopt_split": "split", "adopt_merge": "merge",
             "adopt_batch": "batch_accept"}
VERDICTS = {"hold", "reject", "keep_local"} | set(ADOPTIONS)
FIELDS = {"peer_fingerprint", "remote_event_commitment", "remote_branch_commitment",
          "local_commitment", "common_commitment", "local_sha256", "remote_sha256",
          "remote_seq", "verdict"}


def _hash(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def validate_receipt(value):
    if (not isinstance(value, dict) or set(value) != FIELDS
            or value["verdict"] not in VERDICTS
            or type(value["remote_seq"]) is not int or not 1 <= value["remote_seq"] <= 100_000
            or not all(_hash(value[key]) for key in
                       ("peer_fingerprint", "remote_event_commitment", "remote_branch_commitment",
                        "local_sha256", "remote_sha256"))
            or any(value[key] is not None and not _hash(value[key])
                   for key in ("local_commitment", "common_commitment"))):
        raise ValueError("Invalid causal review receipt")
    return value


def _events(text):
    return [json.loads(line) for line in text.split("\n") if line.strip()]


def _receipts(events, actor, fingerprint):
    latest = {}
    for e in events:
        if e["actor"] != actor:
            continue
        data = e["data"]
        receipt = data if e["op"] == "peer_review" else data.get("peer_review") if e["op"] in ADOPTIONS.values() else None
        if receipt is None:
            continue
        try:
            validate_receipt(receipt)
        except (ValueError, TypeError, KeyError):
            continue
        expected_op = ADOPTIONS.get(receipt["verdict"], "peer_review")
        if receipt["peer_fingerprint"] != fingerprint or e["op"] != expected_op:
            continue
        key = receipt["remote_event_commitment"]
        if key not in latest or latest[key][0] == "hold":
            latest[key] = (receipt["verdict"], e["id"])
    return latest


def _bounded(value, limit):
    return (isinstance(value, str) and 0 < len(value) <= limit
            and not any(unicodedata.category(c) in {"Cc", "Cf", "Cs"} for c in value))


def _label(local, remote, seq):
    event = remote[seq - 1]
    data = event["data"]
    if (event["op"] != "label" or set(data) != {"key", "label"}
            or not _bounded(data["key"], 128) or not _bounded(data["label"], 256)):
        return None
    key = data["key"]
    if any(e["op"] == "label" and e["data"].get("key") == key for e in remote[seq:]):
        return None
    current = None
    for e in local:
        if e["op"] == "label" and e["data"].get("key") == key:
            current = e["data"].get("label")
    if current is not None and not _bounded(current, 256):
        return None
    return {"label_key": key, "local_label": current, "incoming_label": data["label"]}


def annotate_review(result, local_text, remote_text, remote_commits, fingerprint, actor, seq):
    if not _hash(fingerprint):
        raise ValueError("Invalid authenticated peer")
    local, remote = _events(local_text), _events(remote_text)
    receipts = _receipts(local, actor, fingerprint)
    remaining = remote_commits[result["common_events"]:]
    counts = {"unreviewed": 0, "hold": 0, "terminal": 0}
    for commitment in remaining:
        verdict = receipts.get(commitment, ("", ""))[0]
        counts["hold" if verdict == "hold" else "terminal" if verdict else "unreviewed"] += 1
    result["review_counts"] = counts
    for row in result["events"]:
        row["review_state"] = receipts.get(remote_commits[row["seq"] - 1], ("", ""))[0]
    if seq >= 0:
        detail = result["detail"]
        state = receipts.get(remote_commits[seq - 1], ("", ""))[0]
        detail["review_state"] = state
        label = _label(local, remote, seq)
        detail["can_adopt_label"] = label is not None and state in ("", "hold")
        if detail["can_adopt_label"]:
            detail.update(label)


def prepare_review(local_text, remote_text, local_commits, remote_commits,
                   local_sha, remote_sha, fingerprint, seq, verdict, actor):
    """Caller verified both snapshots and pinned the signature/peer grant."""
    from .peer_comparison import compare_histories
    if verdict not in VERDICTS or not all(_hash(v) for v in (fingerprint, local_sha, remote_sha)):
        raise ValueError("Invalid peer approval")
    if type(seq) is not int or seq < 1:
        raise ValueError("Invalid selected sequence")
    comparison = compare_histories(local_text, remote_text, local_commits,
                                   remote_commits, detail_seq=seq)
    local, remote = _events(local_text), _events(remote_text)
    commitment = remote_commits[seq - 1]
    previous = _receipts(local, actor, fingerprint).get(commitment)
    if previous:
        if previous[0] == verdict:
            return None, None, previous[1]
        if previous[0] != "hold":
            raise ValueError("Peer event has a terminal review")
    common = comparison["common_events"]
    receipt = validate_receipt({
        "peer_fingerprint": fingerprint, "remote_event_commitment": commitment,
        "remote_branch_commitment": remote_commits[-1],
        "local_commitment": local_commits[-1] if local_commits else None,
        "common_commitment": local_commits[common - 1] if common else None,
        "local_sha256": local_sha, "remote_sha256": remote_sha,
        "remote_seq": seq, "verdict": verdict,
    })
    if verdict == "adopt_label":
        label = _label(local, remote, seq)
        if label is None:
            raise ValueError("Only a bounded current foreign label can be adopted")
        return "label", {"key": label["label_key"], "label": label["incoming_label"],
                         "peer_review": receipt}, None
    if verdict == "adopt_statement":
        # The Android bridge must independently reconstruct and validate the
        # source-bound payload before appending. Never replay foreign data.
        return "accept", receipt, None
    if verdict in ADOPTIONS:
        return ADOPTIONS[verdict], receipt, None
    return "peer_review", receipt, None
