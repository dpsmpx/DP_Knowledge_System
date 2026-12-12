#!/usr/bin/env python3
"""Verify lossless universal-APK native compression without private data.

The expected JNI inventory is the public, exact set in the last uncompressed
DPKS integration debug APK. Explicitly guard all supported Android ABIs and
the ONNX/Chaquopy runtime: reducing size must not silently drop libraries.
The separate privacy gate validates the rest of the archive and CRCs.
"""

from __future__ import annotations

import sys
import zipfile
from pathlib import Path


MAX_APK_BYTES = 160 * 1024 * 1024
ABIS = ("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
JNI_LIBRARIES = (
    "libchaquopy_java.so",
    "libcrypto_chaquopy.so",
    "libcrypto_python.so",
    "libonnxruntime.so",
    "libonnxruntime4j_jni.so",
    "libpython3.10.so",
    "libpython3.so",
    "libsqlite3_chaquopy.so",
    "libsqlite3_python.so",
    "libssl_chaquopy.so",
    "libssl_python.so",
)
EXPECTED_JNI = {f"lib/{abi}/{name}" for abi in ABIS for name in JNI_LIBRARIES}


class ApkPackagingError(ValueError):
    """The APK no longer preserves the compressed JNI inventory."""


def verify_apk_packaging(apk: Path) -> tuple[int, int, int]:
    try:
        size = apk.stat().st_size
        if not apk.is_file() or not 0 < size <= MAX_APK_BYTES:
            raise ApkPackagingError("APK missing or exceeds the compressed size budget")
        with zipfile.ZipFile(apk) as archive:
            native = [item for item in archive.infolist()
                      if item.filename.startswith("lib/") and item.filename.endswith(".so")]
            if len(native) != len(EXPECTED_JNI) or {i.filename for i in native} != EXPECTED_JNI:
                raise ApkPackagingError("Native library / ABI inventory changed")
            if any(item.compress_type != zipfile.ZIP_DEFLATED for item in native):
                raise ApkPackagingError("Native libraries must use lossless ZIP compression")
            if any(item.file_size <= 0 or item.compress_size <= 0 for item in native):
                raise ApkPackagingError("Empty native library")
            return size, sum(i.file_size for i in native), sum(i.compress_size for i in native)
    except ApkPackagingError:
        raise
    except (OSError, zipfile.BadZipFile, ValueError) as error:
        raise ApkPackagingError("APK cannot be inspected") from error


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("Usage: ci_verify_apk_packaging.py APK-or-directory", file=sys.stderr)
        return 2
    path = Path(argv[1])
    if path.is_dir():
        candidates = list(path.glob("*.apk"))
        if len(candidates) != 1:
            print("APK packaging gate failed: expected exactly one APK", file=sys.stderr)
            return 1
        path = candidates[0]
    try:
        size, raw, compressed = verify_apk_packaging(path)
    except ApkPackagingError as error:
        print(f"APK packaging gate failed: {error}", file=sys.stderr)
        return 1
    print(f"APK compression: PASS ({size} APK bytes, {len(EXPECTED_JNI)} native libraries, "
          f"{raw} raw JNI bytes -> {compressed} compressed JNI bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
