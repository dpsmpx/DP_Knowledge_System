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

from ..core.errors import ErrorKind, KSError
from .journal import OPS, Journal, entry_id


def _snapshot(path: Path) -> bytes | None:
    try:
        with path.open("rb") as source:
            stamp = Journal._stat_stamp(os.fstat(source.fileno()))
            raw = source.read()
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


def inspect_journal(path: Path) -> dict:
    """Return counts/status/hash only; no note bodies, actors or paths."""
    report, _ = _analyze(_snapshot(path))
    return report


def export_recovery(path: Path, destination: Path, expected_sha256: str) -> dict:
    """Write a new candidate only, never overwrite anything.

    The expected hash binds the export to the exact inspected snapshot.
    The destination is exclusively created; a failed write may leave an
    incomplete non-authoritative candidate, which must not be imported.
    """
    report, candidate = _analyze(_snapshot(path))
    if report["sha256"] != expected_sha256:
        raise KSError(ErrorKind.JOURNAL_ERROR, "journal changed after recovery inspection")
    if candidate is None:
        raise KSError(ErrorKind.JOURNAL_ERROR, "no safe recovery candidate; manual review required")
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
