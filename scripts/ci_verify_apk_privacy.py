#!/usr/bin/env python3
"""Bounded APK archive gate: reject known private data and bundled model weights.

Checks visible ZIP entries and CRCs, not arbitrary secret strings or nested archives.
Never prints an offending filename, which could itself be private information.
"""

from __future__ import annotations

import stat
import sys
import zipfile
from pathlib import Path


MAX_APK_BYTES = 512 * 1024 * 1024
MAX_UNPACKED_BYTES = 768 * 1024 * 1024
MAX_ENTRIES = 50_000
MODEL_SUFFIXES = (".onnx", ".gguf", ".safetensors", ".tflite", ".ckpt", ".pth")
PRIVATE_SUFFIXES = (".dpksn", ".dpksm", ".jks", ".keystore", ".pem", ".key")
PRIVATE_PARTS = {
    "dpks-models-v1", "dpks-trained-models-v1", "dpks-books-v1",
    "dpks-private-notes-v1", "knowledge_workspace_v1", ".obsidian",
    "personal-vault", "private-vault",
}
PRIVATE_NAMES = {"ks.json", ".env", "id_rsa", "id_ed25519", "credentials.json"}
REQUIRED = {"AndroidManifest.xml", "classes.dex", "resources.arsc"}
CA_BUNDLE = "assets/chaquopy/cacert.pem"
MAX_CA_BUNDLE_BYTES = 512 * 1024


class ApkPrivacyError(ValueError):
    """A privacy-sensitive archive contract was violated."""


def verify_apk(apk: Path) -> tuple[int, int]:
    try:
        if not apk.is_file() or not 0 < apk.stat().st_size <= MAX_APK_BYTES:
            raise ApkPrivacyError("APK missing, empty or outside size budget")
    except OSError as error:
        raise ApkPrivacyError("APK not accessible") from error
    try:
        with zipfile.ZipFile(apk, "r") as archive:
            items = archive.infolist()
            if not items or len(items) > MAX_ENTRIES:
                raise ApkPrivacyError("APK entry budget exceeded")
            names: set[str] = set()
            total = 0
            for item in items:
                name = item.filename
                if not name or name.startswith("/") or "\\" in name or "\x00" in name:
                    raise ApkPrivacyError("Unsafe APK entry name")
                parts = name.rstrip("/").split("/")
                if any(part in ("", ".", "..") for part in parts) or ":" in parts[0]:
                    raise ApkPrivacyError("Unsafe APK entry path")
                if name in names:
                    raise ApkPrivacyError("Duplicate APK entry")
                names.add(name)
                if stat.S_ISLNK(item.external_attr >> 16):
                    raise ApkPrivacyError("Symlink inside APK")
                lower = [part.casefold() for part in parts]
                if any(part in PRIVATE_PARTS for part in lower):
                    raise ApkPrivacyError("User-storage directory bundled in APK")
                basename = lower[-1]
                if name == CA_BUNDLE:
                    if item.file_size > MAX_CA_BUNDLE_BYTES:
                        raise ApkPrivacyError("Oversized Python CA bundle")
                    certificates = archive.read(item)
                    if b"-----BEGIN CERTIFICATE-----" not in certificates or b"PRIVATE KEY" in certificates:
                        raise ApkPrivacyError("Invalid Python CA bundle")
                elif basename in PRIVATE_NAMES or basename.endswith(PRIVATE_SUFFIXES):
                    raise ApkPrivacyError("Private archive or key bundled in APK")
                if basename.endswith(MODEL_SUFFIXES):
                    raise ApkPrivacyError("Downloadable model weights bundled in APK")
                total += item.file_size
                if total > MAX_UNPACKED_BYTES:
                    raise ApkPrivacyError("APK uncompressed size budget exceeded")
            if not REQUIRED.issubset(names):
                raise ApkPrivacyError("Incomplete Android APK structure")
            if archive.testzip() is not None:
                raise ApkPrivacyError("APK checksum verification failed")
            return len(items), total
    except ApkPrivacyError:
        raise
    except Exception as error:
        raise ApkPrivacyError("APK archive could not be verified") from error


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("Usage: ci_verify_apk_privacy.py APK-or-directory", file=sys.stderr)
        return 2
    path = Path(argv[1])
    if path.is_dir():
        candidates = list(path.glob("*.apk"))
        if len(candidates) != 1:
            print("Privacy gate failed: expected exactly one APK", file=sys.stderr)
            return 1
        path = candidates[0]
    try:
        entries, total = verify_apk(path)
    except ApkPrivacyError as error:
        print(f"Privacy gate failed: {error}", file=sys.stderr)
        return 1
    print(f"APK privacy inventory: PASS ({entries} entries, {total} unpacked bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
