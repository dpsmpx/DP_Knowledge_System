#!/usr/bin/env python3
"""Metadata-only exact-candidate APK evidence, not an SBOM or license verdict."""
from __future__ import annotations

import hashlib
import io
import json
import re
import sys
import zipfile
from pathlib import Path


def inventory(apk: Path, source_commit: str) -> dict:
    if not re.fullmatch(r"[0-9a-f]{40}", source_commit):
        raise ValueError("Invalid source commit")
    digest = hashlib.sha256()
    with apk.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    with zipfile.ZipFile(apk) as archive:
        entries = [item for item in archive.infolist() if not item.is_dir()]
        if not entries or len({item.filename for item in entries}) != len(entries):
            raise ValueError("Empty or duplicate APK inventory")
        abis = {}
        python = []
        notices = []
        python_archives = []
        for item in entries:
            parts = item.filename.split("/")
            if len(parts) == 3 and parts[0] == "lib" and parts[2].endswith(".so"):
                abi = abis.setdefault(parts[1], {"libraries": [], "raw_bytes": 0, "compressed_bytes": 0})
                abi["libraries"].append(parts[2])
                abi["raw_bytes"] += item.file_size
                abi["compressed_bytes"] += item.compress_size
            if item.filename.startswith("assets/chaquopy/"):
                python.append(item)
                if item.filename.endswith((".imy", ".zip", ".whl")):
                    info = {"entry": item.filename, "status": "not_inspected", "distribution_metadata": [],
                            "notice_candidates": [], "native_members": 0}
                    # Bound decompression; never extract to disk or interpret
                    # archive contents as code. Some .imy payloads are not ZIP.
                    if item.file_size > 64 * 1024 * 1024:
                        info["status"] = "size_limit"
                    else:
                        try:
                            with zipfile.ZipFile(io.BytesIO(archive.read(item))) as embedded:
                                members = embedded.namelist()
                                if len(members) > 100_000:
                                    info["status"] = "entry_limit"
                                else:
                                    info["status"] = "zip_metadata_only"
                                    info["distribution_metadata"] = sorted({
                                        name for name in members
                                        if ".dist-info/" in name and name.endswith(("/METADATA", "/WHEEL", "/RECORD"))})
                                    info["notice_candidates"] = sorted({
                                        name for name in members if re.search(
                                            r"(^|[_.-])(licen[cs]es?|notice|copyright)([_.-]|$)",
                                            name.rsplit("/", 1)[-1], re.IGNORECASE)})
                                    info["native_members"] = sum(name.endswith(".so") for name in members)
                        except (zipfile.BadZipFile, RuntimeError, NotImplementedError):
                            info["status"] = "not_zip_or_unreadable"
                    python_archives.append(info)
            # Candidate filenames only, not a claim that the legal text is present or sufficient.
            if re.search(r"(^|[_.-])(licen[cs]es?|notice|thirdpartynotices|copyright)([_.-]|$)",
                         parts[-1], re.IGNORECASE):
                notices.append(item.filename)
        for abi in abis.values():
            abi["libraries"].sort()
        return {"format": "dpks.apk-evidence.v1", "source_commit": source_commit,
                "apk_sha256": digest.hexdigest(), "apk_bytes": apk.stat().st_size,
                "entry_count": len(entries),
                "entry_raw_bytes": sum(item.file_size for item in entries),
                "entry_compressed_bytes": sum(item.compress_size for item in entries),
                "native_abis": abis,
                "python_payload": {"entries": len(python), "raw_bytes": sum(item.file_size for item in python),
                                   "compressed_bytes": sum(item.compress_size for item in python)},
                "python_archives": sorted(python_archives, key=lambda x: x["entry"]),
                "notice_candidates": sorted(notices), "license_signoff": False,
                "signature_verified": False, "artifact_kind": "integration-debug"}


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print("Usage: ci_apk_evidence_inventory.py APK SOURCE_COMMIT", file=sys.stderr)
        return 2
    try:
        result = inventory(Path(argv[1]), argv[2])
    except (OSError, ValueError, zipfile.BadZipFile):
        print("APK evidence inventory failed", file=sys.stderr)
        return 1
    print(json.dumps(result, sort_keys=True, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
