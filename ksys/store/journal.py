"""Журнал решений человека — единственный авторитетный артефакт (append-only JSONL).

Каждая строка — knowledge commit:
    {"seq", "id": "J:…", "prev", "ts", "actor", "op", "data", "note"}
id = J:hash(prev, seq, ts, actor, op, data, note) — цепочка хешей: любая правка
задним числом обнаруживается проверкой ``verify``.
"""
from __future__ import annotations

import errno
import json
import os
import shutil
import tempfile
import time
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path

from ..core.clock import Clock
from ..core.errors import Diagnostic, ErrorKind, KSError
from ..core.ids import canonical_json, digest

OPS = {"accept", "batch_accept", "reject", "defer", "retract", "revise", "split", "merge", "resolve", "bind", "label", "alias", "unalias", "source_link", "source_unlink", "source_assess", "source_unassess", "version_review", "version_unreview", "schema", "policy_grant", "policy_revoke", "peer_review"}


@dataclass(frozen=True)
class Entry:
    seq: int
    id: str
    prev: str | None
    ts: str
    actor: str
    op: str
    data: dict
    note: str | None = None

    def to_dict(self) -> dict:
        d = {"seq": self.seq, "id": self.id, "prev": self.prev, "ts": self.ts, "actor": self.actor,
             "op": self.op, "data": self.data}
        if self.note is not None:
            d["note"] = self.note
        return d


def entry_id(prev: str | None, seq: int, ts: str, actor: str, op: str, data: dict, note: str | None) -> str:
    return "J:" + digest(canonical_json({"prev": prev, "seq": seq, "ts": ts, "actor": actor, "op": op,
                                         "data": data, "note": note}))


@contextmanager
def journal_write_lock(path: Path, timeout: float = 5.0):
    """Serialize cooperating writers via a stable, empty sidecar.

    Never create the sidecar on reads or unlink it on release: another
    writer may already hold an open descriptor to that same inode.
    Lock release is automatic when the descriptor closes (also on exit).
    """
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        handle = path.with_name("." + path.name + ".lock").open("a+b")
    except OSError as exc:
        raise KSError(ErrorKind.JOURNAL_ERROR, "cannot open journal write lock") from exc
    with handle:
        if os.name == "nt":
            import msvcrt

            def acquire():
                handle.seek(0)
                # Windows permits locking a byte beyond EOF.
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            try:
                import fcntl
            except ImportError as exc:
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal write locking unavailable") from exc

            def acquire():
                fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)

        deadline = time.monotonic() + timeout
        while True:
            try:
                acquire()
                break
            except OSError as exc:
                if exc.errno not in (errno.EACCES, errno.EAGAIN, errno.EDEADLK):
                    raise KSError(ErrorKind.JOURNAL_ERROR, "cannot acquire journal write lock") from exc
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise KSError(ErrorKind.JOURNAL_ERROR, "journal write lock busy; retry") from exc
                time.sleep(min(0.05, remaining))
        yield


class Journal:
    def __init__(self, path: Path, clock: Clock, actor: str = "human:me"):
        self.path = path
        self.clock = clock
        self.actor = actor
        self._entries: list[Entry] | None = None
        self._stamp: tuple | None = None
        self._terminated = True
        self._write_uncertain = False

    @staticmethod
    def _stat_stamp(s) -> tuple:
        return (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns)

    def _file_stamp(self) -> tuple | None:
        try:
            s = self.path.stat()
        except FileNotFoundError:
            return None
        return self._stat_stamp(s)

    def entries(self) -> list[Entry]:
        if self._write_uncertain:
            raise KSError(ErrorKind.JOURNAL_ERROR, "journal write outcome uncertain; reopen and verify")
        if self._entries is None:
            # Publish the cache only after the entire file was read and
            # parsed. A failed read must never masquerade as a valid prefix.
            entries = []
            stamp = self._file_stamp()
            terminated = True
            if stamp is not None:
                try:
                    raw = self.path.read_bytes().decode("utf-8")
                except UnicodeError as exc:
                    raise KSError(ErrorKind.JOURNAL_ERROR, "invalid journal encoding") from exc
                terminated = not raw or raw.endswith("\n")
                for n, line in enumerate(raw.split("\n"), 1):
                    if not line.strip():
                        continue
                    try:
                        d = json.loads(line)
                        entries.append(Entry(d["seq"], d["id"], d.get("prev"), d["ts"], d["actor"], d["op"],
                                             d["data"], d.get("note")))
                    except (ValueError, KeyError, TypeError, AttributeError) as exc:
                        raise KSError(ErrorKind.JOURNAL_ERROR, f"malformed journal line {n}") from exc
            if self._file_stamp() != stamp:
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal changed during read; reopen")
            self._entries = entries
            self._stamp = stamp
            self._terminated = terminated
        return self._entries

    @property
    def head(self) -> str | None:
        e = self.entries()
        return e[-1].id if e else None

    def append(self, op: str, data: dict, note: str | None = None, actor: str | None = None) -> Entry:
        return self.append_many(op, [data], note, actor)[0]

    def append_many(self, op: str, payloads, note: str | None = None,
                    actor: str | None = None) -> list[Entry]:
        """Append a sequence under one writer lock, preserving JSONL history.

        Validate/encode every event before writing the first byte. Groups
        publish a complete new file by atomic replacement; single events
        retain the inexpensive append path.
        """
        if op not in OPS:
            raise KSError(ErrorKind.JOURNAL_ERROR, f"unknown journal op {op!r}")
        payloads = list(payloads)
        if not payloads:
            return []
        entries = self.entries()
        with journal_write_lock(self.path):
            # Recheck the snapshot only after obtaining the writer lock.
            current = self._file_stamp()
            if current != self._stamp:
                # Android confirmation initializes the workspace only after a
                # read-only preview. Missing -> empty is the same journal head;
                # no existing journal replacement or nonempty creation is allowed.
                initialized_empty = (self._stamp is None and not entries
                                     and current is not None and current[2] == 0)
                if not initialized_empty:
                    raise KSError(ErrorKind.JOURNAL_ERROR, "journal changed since read; reopen")
            if not self._terminated:
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal missing final newline; repair before append")
            seq = entries[-1].seq + 1 if entries else 1
            prev = entries[-1].id if entries else None
            actor = actor or self.actor
            pending = []
            lines = []
            for payload in payloads:
                ts = self.clock.now()
                data = json.loads(canonical_json(payload))
                e = Entry(seq, entry_id(prev, seq, ts, actor, op, data, note),
                          prev, ts, actor, op, data, note)
                lines.append((canonical_json(e.to_dict()) + "\n").encode("utf-8"))
                pending.append(e)
                seq += 1
                prev = e.id
            # No further serialization can fail after the first write.
            content = b"".join(lines)
            if len(pending) > 1:
                self._publish_group(content, current)
            else:
                self._append_synced(content, current)
            self._stamp = self._file_stamp()
            entries.extend(pending)
            return pending

    def _append_synced(self, content: bytes, expected_stamp: tuple | None) -> None:
        """Fast single-event append with sync and best-effort I/O rollback.

        Only cooperating writers are serialized. A crash or failed rollback
        can still leave an uncertain journal; never silently retry it.
        """
        try:
            # Unbuffered I/O makes partial writes observable and avoids a
            # pending Python buffer being flushed after a rollback.
            with self.path.open("ab", buffering=0) as target:
                fd = target.fileno()
                opened = self._stat_stamp(os.fstat(fd))
                if ((expected_stamp is not None and opened != expected_stamp)
                        or (expected_stamp is None and opened[2] != 0)
                        or self._file_stamp() != opened):
                    raise KSError(ErrorKind.JOURNAL_ERROR, "journal changed before append; reopen")
                original_size = opened[2]
                try:
                    written = 0
                    while written < len(content):
                        count = os.write(fd, content[written:])
                        if count <= 0:
                            raise OSError("short journal write")
                        written += count
                    os.fsync(fd)
                except OSError as exc:
                    try:
                        actual = self._stat_stamp(os.fstat(fd))
                        # Never truncate a replaced pathname or unexpected
                        # tail, even when reporting a failed append.
                        if (self._file_stamp() != actual or actual[:2] != opened[:2]
                                or not original_size <= actual[2] <= original_size + len(content)):
                            raise OSError("journal changed during failed append")
                        os.ftruncate(fd, original_size)
                        os.fsync(fd)
                        self._stamp = self._file_stamp()
                    except OSError as rollback:
                        self._write_uncertain = True
                        raise KSError(ErrorKind.JOURNAL_ERROR,
                                      "journal append rollback failed; reopen and verify") from rollback
                    raise KSError(ErrorKind.JOURNAL_ERROR,
                                  "journal append failed; original length restored") from exc
        except OSError as exc:
            # Opening or closing the descriptor may fail too. In that case
            # we cannot safely claim that the durable state is unchanged.
            self._write_uncertain = True
            raise KSError(ErrorKind.JOURNAL_ERROR,
                          "journal append I/O outcome uncertain; reopen and verify") from exc

    def _publish_group(self, content: bytes, expected_stamp: tuple | None) -> None:
        """Copy the exact historical bytes, sync, then atomically publish.

        Called only with the stable writer sidecar locked. An interrupted
        preparation may leave an orphan temporary file but not a partial
        group in the authoritative journal. Do not auto-promote such files.
        """
        temporary = None
        try:
            # Replacing a symlink would change its meaning rather than
            # appending to its target. Refuse instead of silently doing so.
            if self.path.is_symlink():
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal group cannot replace symlink")
            with tempfile.NamedTemporaryFile(
                    mode="wb", dir=self.path.parent, prefix=".journal-group-",
                    delete=False) as target:
                temporary = Path(target.name)
                if expected_stamp is not None:
                    with self.path.open("rb") as source:
                        shutil.copyfileobj(source, target, length=1024 * 1024)
                target.write(content)
                target.flush()
                os.fsync(target.fileno())
            if self._file_stamp() != expected_stamp:
                raise KSError(ErrorKind.JOURNAL_ERROR, "journal changed during group preparation; reopen")
            os.replace(temporary, self.path)
            temporary = None
        except OSError as exc:
            raise KSError(ErrorKind.JOURNAL_ERROR, "journal group publication failed; reopen") from exc
        finally:
            if temporary is not None:
                try:
                    temporary.unlink(missing_ok=True)
                except OSError:
                    # Never mask the original publication error.
                    pass

    def verify(self) -> list[Diagnostic]:
        out = []
        prev = None
        for i, e in enumerate(self.entries(), 1):
            if e.seq != i:
                out.append(Diagnostic(ErrorKind.JOURNAL_ERROR, f"sequence gap at {e.id}: {e.seq} != {i}"))
            if e.prev != prev:
                out.append(Diagnostic(ErrorKind.JOURNAL_ERROR, f"broken chain at seq {e.seq}"))
            if entry_id(e.prev, e.seq, e.ts, e.actor, e.op, e.data, e.note) != e.id:
                out.append(Diagnostic(ErrorKind.JOURNAL_ERROR, f"hash mismatch at seq {e.seq} (edited entry?)"))
            prev = e.id
        return out

    def upto(self, commit: str | None) -> list[Entry]:
        """Префикс журнала до коммита включительно (по полному или сокращённому ID / номеру)."""
        if commit is None:
            return list(self.entries())
        out = []
        for e in self.entries():
            out.append(e)
            if e.id == commit or e.id.startswith(commit) or str(e.seq) == commit.lstrip("#"):
                return out
        raise KSError(ErrorKind.JOURNAL_ERROR, f"unknown knowledge commit {commit!r}")
