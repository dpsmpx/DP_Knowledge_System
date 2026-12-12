"""Read-only crash diagnosis and explicit recovery-copy export.

Never modify or automatically replace the authoritative journal.
Only a syntactically torn final non-LF line can be excluded; a complete
but invalid event, or a corrupt earlier line, requires manual review.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path

from ..core.errors import ErrorKind, KSError, Severity
from .journal import OPS, Entry, Journal, entry_id


def _snapshot(path: Path, max_bytes: int | None = None) -> bytes | None:
    try:
        with path.open("rb") as source:
            stamp = Journal._stat_stamp(os.fstat(source.fileno()))
            if max_bytes is not None and stamp[2] > max_bytes:
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal exceeds recovery size limit")
            raw = source.read() if max_bytes is None else source.read(max_bytes + 1)
            if max_bytes is not None and len(raw) > max_bytes:
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal exceeds recovery size limit")
            if (stamp != Journal._stat_stamp(os.fstat(source.fileno()))
                    or stamp != Journal._stat_stamp(path.stat())):
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal changed during recovery scan; reopen")
            return raw
    except FileNotFoundError as exc:
        # Distinguish an initially absent file from removal during a scan.
        if "stamp" in locals():
            raise KSError(ErrorKind.JOURNAL_ERROR, "journal disappeared during recovery scan") from exc
        return None
    except OSError as exc:
        raise KSError(ErrorKind.JOURNAL_ERROR, "journal recovery read failed") from exc


def _analyze(raw: bytes | None) -> tuple[dict, bytes | None]:
    report = {"status": "missing", "sha256": None, "bytes": 0,
              "verified_bytes": 0, "verified_entries": 0,
              "first_bad_line": None, "candidate_bytes": None,
              "exported": False}
    if raw is None:
        return report, None
    report.update(status="ok", sha256=hashlib.sha256(raw).hexdigest(), bytes=len(raw))
    parts = raw.split(b"\n")
    offset = 0
    prev = None
    for index, line in enumerate(parts):
        terminated = index < len(parts) - 1
        length = len(line) + int(terminated)
        if not line and not terminated:
            break
        if not line.strip():
            offset += length
            report["verified_bytes"] = offset
            continue
        try:
            event = json.loads(line.decode("utf-8"))
        except (UnicodeError, json.JSONDecodeError):
            report["first_bad_line"] = index + 1
            if not terminated:
                report.update(status="torn_tail", candidate_bytes=offset)
                return report, raw[:offset]
            report["status"] = "corrupt"
            return report, None
        except (ValueError, RecursionError):
            # Parser resource/size limits are not evidence of a torn tail.
            report.update(status="corrupt", first_bad_line=index + 1)
            return report, None
        try:
            seq = report["verified_entries"] + 1
            if (not isinstance(event, dict)
                    or type(event.get("seq")) is not int or event["seq"] != seq
                    or "prev" not in event or event["prev"] != prev
                    or not isinstance(event.get("id"), str)
                    or not isinstance(event.get("ts"), str)
                    or not isinstance(event.get("actor"), str)
                    or event.get("op") not in OPS
                    or not isinstance(event.get("data"), dict)
                    or (event.get("note") is not None and not isinstance(event["note"], str))
                    or entry_id(prev, seq, event["ts"], event["actor"], event["op"],
                                event["data"], event.get("note")) != event["id"]):
                raise ValueError("invalid event")
        except (TypeError, ValueError, UnicodeError, RecursionError):
            report.update(status="corrupt", first_bad_line=index + 1)
            return report, None
        prev = event["id"]
        offset += length
        report.update(verified_bytes=offset, verified_entries=seq)
    if raw and not raw.endswith(b"\n"):
        report.update(status="missing_final_lf", candidate_bytes=len(raw) + 1)
        return report, raw + b"\n"
    return report, None


def _check_replay(raw: bytes) -> dict:
    """Replay verified bytes in memory, without workspace/cache/index writes.

    A successful result is not proof of truth or a validation of custom
    workspace schemas and source files. Provenance-only events are handled
    as in KnowledgeState; their separate consumers are not exercised here.
    """
    from .state import KnowledgeState
    from .peer_review import event_receipt, history_hasher, extend_history
    from ..inference.engine import Engine
    from ..ir.validate import check_node
    from ..validation.schema import Schema

    result = {"replay_status": "ok", "replay_entries": 0,
              "replay_errors": 0, "replay_warnings": 0,
              "replay_failed_seq": None}
    state = KnowledgeState()
    schema = Schema()
    applying_seq = None
    # Full canonical prefix binding, including equivalent JSON serialization.
    running = history_hasher()
    prefix = set()
    previous = None
    try:
        for line in raw.split(b"\n"):
            if not line.strip():
                continue
            d = json.loads(line.decode("utf-8"))
            entry = Entry(d["seq"], d["id"], d["prev"], d["ts"], d["actor"],
                          d["op"], d["data"], d.get("note"))
            applying_seq = entry.seq
            receipt = event_receipt(entry.op, entry.data)
            if receipt is not None and (receipt["local_commitment"] != previous
                    or (receipt["common_commitment"] is not None
                        and receipt["common_commitment"] not in prefix)):
                result.update(replay_status="error", replay_failed_seq=entry.seq,
                              replay_errors=result["replay_errors"] + 1)
                return result
            previous = extend_history(running, d)
            prefix.add(previous)
            before = len(state.diagnostics)
            state.apply(entry)
            if entry.op == "schema":
                # Exercise journal-owned schema extensions during replay.
                # Workspace-specific schema files are deliberately not read.
                schema.merge(entry.data["schema"])
            diagnostics = state.diagnostics[before:]
            errors = sum(x.severity == Severity.ERROR for x in diagnostics)
            result["replay_errors"] += errors
            result["replay_warnings"] += sum(x.severity == Severity.WARNING for x in diagnostics)
            if errors:
                result.update(replay_status="error", replay_failed_seq=entry.seq)
                return result
            result["replay_entries"] += 1
            applying_seq = None
        # Reject malformed IR even where historical replay accepts it.
        for record in state.records.values():
            diagnostics = check_node(record.node)
            result["replay_errors"] += sum(x.severity == Severity.ERROR for x in diagnostics)
            result["replay_warnings"] += sum(x.severity == Severity.WARNING for x in diagnostics)
        if result["replay_errors"]:
            result["replay_status"] = "error"
            return result
        rules = [(r.id, r.node) for r in state.authoritative("rule")]
        facts = [(r.node.assertion, r.id) for r in state.authoritative("fact")]
        auth = Engine()
        auth.bulk_load(rules, facts)
        del auth
        claims = state.claims()
        if claims:
            full = Engine()
            full.bulk_load(rules, facts + [(r.node.assertion, r.id) for r in claims])
    except Exception:
        # Fail closed at the diagnostic boundary; exception text may
        # contain private note text, symbols or paths and must not escape.
        result.update(replay_status="error", replay_errors=result["replay_errors"] + 1)
        result["replay_failed_seq"] = applying_seq
    return result


def _inspect_snapshot(raw: bytes | None) -> tuple[dict, bytes | None]:
    report, candidate = _analyze(raw)
    report.update(replay_status="not_run", replay_entries=0, replay_errors=0,
                  replay_warnings=0, replay_failed_seq=None)
    if raw is not None and report["status"] in ("ok", "torn_tail", "missing_final_lf"):
        report.update(_check_replay(raw if candidate is None else candidate))
        if report["replay_status"] != "ok":
            report.update(status="semantic_error", candidate_bytes=None)
            candidate = None
    return report, candidate


def inspect_journal(path: Path, max_bytes: int | None = None) -> dict:
    """Return counts/status/hash only; no note bodies, actors or paths."""
    report, _ = _inspect_snapshot(_snapshot(path, max_bytes))
    return report


def validate_complete_journal(raw: bytes) -> dict:
    """Shared gate for portable backup export/import of complete journals."""
    report, _ = _inspect_snapshot(raw)
    if report["status"] != "ok":
        raise KSError(ErrorKind.JOURNAL_ERROR, "journal is not complete and replayable")
    if report["verified_entries"] == 0:
        raise KSError(ErrorKind.JOURNAL_ERROR, "journal has no decisions")
    # The same immutable snapshot supplies both the hash and the last ID.
    head = next(json.loads(line.decode("utf-8"))["id"]
                for line in reversed(raw.split(b"\n")) if line.strip())
    return {"count": report["verified_entries"], "head": head, "sha256": report["sha256"]}


def inspect_complete_journal(path: Path, max_bytes: int | None = None) -> dict:
    raw = _snapshot(path, max_bytes)
    if not raw:
        raise KSError(ErrorKind.JOURNAL_ERROR, "journal has no decisions")
    return validate_complete_journal(raw)


def recovery_candidate(path: Path, expected_sha256: str,
                       max_bytes: int | None = None) -> tuple[dict, bytes]:
    """Revalidate the selected snapshot; return a candidate without writing."""
    report, candidate = _inspect_snapshot(_snapshot(path, max_bytes))
    if report["sha256"] != expected_sha256:
        raise KSError(ErrorKind.JOURNAL_ERROR, "journal changed after recovery inspection")
    if candidate is None:
        raise KSError(ErrorKind.JOURNAL_ERROR, "no safe recovery candidate; manual review required")
    if max_bytes is not None and len(candidate) > max_bytes:
        raise KSError(ErrorKind.JOURNAL_ERROR, "candidate exceeds recovery size limit")
    return report, candidate


def export_recovery(path: Path, destination: Path, expected_sha256: str) -> dict:
    """Write a new candidate only, never overwrite anything.

    The expected hash binds the export to the exact inspected snapshot.
    The destination is exclusively created; a failed write may leave an
    incomplete non-authoritative candidate, which must not be imported.
    """
    report, candidate = recovery_candidate(path, expected_sha256)
    try:
        # O_EXCL also rejects an existing symlink or hard link to the source.
        with destination.open("xb") as target:
            target.write(candidate)
            target.flush()
            os.fsync(target.fileno())
    except FileExistsError as exc:
        raise KSError(ErrorKind.JOURNAL_ERROR, "recovery destination already exists") from exc
    except OSError as exc:
        raise KSError(ErrorKind.JOURNAL_ERROR, "recovery export failed; discard incomplete candidate") from exc
    report.update(exported=True, candidate_sha256=hashlib.sha256(candidate).hexdigest())
    return report
