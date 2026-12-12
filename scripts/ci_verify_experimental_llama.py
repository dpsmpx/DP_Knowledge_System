#!/usr/bin/env python3
"""Separate experimental ARM64 adapter gate; ordinary APK inventory unchanged."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import struct
import subprocess
import tempfile
import zipfile
from pathlib import Path

if __package__:
    from .ci_verify_apk_packaging import EXPECTED_JNI
else:
    from ci_verify_apk_packaging import EXPECTED_JNI

PIN = "d3146f2b56c2db4711ac8391871c9e529d1946d7"
LIBRARY = "lib/arm64-v8a/libdpks_llama.so"
MAX_ELF = 64 * 1024 * 1024
MAX_APK = 192 * 1024 * 1024
PAGE = 16384
ALLOWED_NEEDED = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so"}
SYMBOLS = {
    "Java_net_gsantner_markor_knowledge_KnowledgeLocalGenerationService_generate",
    "Java_net_gsantner_markor_knowledge_KnowledgeLocalGenerationService_scorePairs",
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def elf_loads(data: bytes):
    """ELF64 little-endian AArch64 ET_DYN; every LOAD must allow 16 KiB pages."""
    require(64 <= len(data) <= MAX_ELF, "Invalid native byte count")
    require(data[:7] == b"\x7fELF\x02\x01\x01", "Not ELF64 little-endian")
    require(struct.unpack_from("<HHI", data, 16) == (3, 183, 1), "Not AArch64 shared ELF")
    phoff = struct.unpack_from("<Q", data, 32)[0]
    ehsize, phentsize, phnum = struct.unpack_from("<HHH", data, 52)
    require(ehsize == 64 and phentsize == 56 and 1 <= phnum <= 256
            and 64 <= phoff <= len(data) and phoff + phentsize * phnum <= len(data),
            "Invalid program headers")
    alignments = []
    for i in range(phnum):
        kind, flags, offset, addr, _, filesz, memsz, align = struct.unpack_from(
            "<IIQQQQQQ", data, phoff + i * phentsize)
        if kind != 1:
            continue
        require(filesz <= memsz and offset <= len(data) and filesz <= len(data) - offset,
                "Invalid LOAD size")
        require(align >= PAGE and align & (align - 1) == 0
                and (addr - offset) % align == 0, "LOAD not 16 KiB compatible")
        require(flags & 3 != 3, "Writable executable LOAD")
        alignments.append(align)
    require(bool(alignments), "No LOAD segments")
    return alignments


def inspect_elf(path: Path, readelf: Path):
    require(path.is_file() and 64 <= path.stat().st_size <= MAX_ELF, "Missing or oversized ELF")
    data = path.read_bytes()
    alignments = elf_loads(data)
    result = subprocess.run([str(readelf), "--wide", "--dynamic", "--dyn-syms", str(path)],
                            check=True, capture_output=True, text=True, timeout=30)
    text = result.stdout
    needed = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", text))
    require("libc.so" in needed and needed <= ALLOWED_NEEDED, "Unexpected dynamic dependency")
    require(not re.search(r"\((?:TEXTREL|RPATH|RUNPATH)\)", text), "Unsafe dynamic tag")
    exports = set()
    for line in text.splitlines():
        # llvm-readelf uses: Num Value Size Type Bind Vis Ndx Name
        fields = line.split()
        if len(fields) >= 8 and fields[0].endswith(":") and fields[3] == "FUNC":
            if fields[4] in ("GLOBAL", "WEAK") and fields[5] == "DEFAULT" and fields[6].isdigit():
                exports.add(fields[7])
    require(SYMBOLS <= exports, "Missing exported JNI entry point")
    return {"sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data),
            "abi": "arm64-v8a", "load_alignments": alignments,
            "needed": sorted(needed), "jni": sorted(SYMBOLS), "upstream_revision": PIN}


def inspect_apk(path: Path, readelf: Path):
    require(path.is_file() and 0 < path.stat().st_size <= MAX_APK, "Experimental APK size budget")
    with zipfile.ZipFile(path) as archive:
        infos = archive.infolist()
        names = [item.filename for item in infos]
        require(len(names) == len(set(names)), "Duplicate APK path")
        native = [item for item in infos if item.filename.startswith("lib/") and item.filename.endswith(".so")]
        actual = {item.filename for item in native}
        expected = EXPECTED_JNI | {LIBRARY}
        require(actual == expected,
                f"Experimental JNI inventory: missing={sorted(expected - actual)}; extra={sorted(actual - expected)}")
        require(all(item.compress_type == zipfile.ZIP_DEFLATED and item.file_size > 0 for item in native),
                "Experimental native compression")
        require(0 < archive.getinfo("assets/dpks-llama-revision.txt").file_size <= 128,
                "Invalid revision notice size")
        require(archive.read("assets/dpks-llama-revision.txt").decode("ascii").strip() == PIN,
                "Wrong revision notice")
        license_info = archive.getinfo("assets/dpks-llama-LICENSE.txt")
        require(0 < license_info.file_size <= 16_384, "Missing license")
        require(b"MIT License" in archive.read(license_info), "Unexpected license")
        require(0 < archive.getinfo("assets/dpks-llama-sha256.txt").file_size <= 128,
                "Invalid input stamp size")
        stamp = archive.read("assets/dpks-llama-sha256.txt").decode("ascii").strip()
        require(bool(re.fullmatch(r"[a-f0-9]{64}", stamp)), "Invalid input ELF stamp")
        require(64 <= archive.getinfo(LIBRARY).file_size <= MAX_ELF, "Invalid packaged ELF size")
        with tempfile.TemporaryDirectory(prefix="dpks-llama-apk-") as directory:
            elf = Path(directory) / "libdpks_llama.so"
            elf.write_bytes(archive.read(LIBRARY))
            report = inspect_elf(elf, readelf)
        require(report["sha256"] == stamp, "Packaged ELF differs from verified input bytes")
        report.update({"apk_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                       "apk_bytes": path.stat().st_size, "native_count": len(native),
                       "input_elf_sha256": stamp})
        return report


def verify_ordinary_exclusion(path: Path):
    with zipfile.ZipFile(path) as archive:
        unexpected = [name for name in archive.namelist()
                      if name.endswith("/libdpks_llama.so") or name.startswith("assets/dpks-llama-")]
        require(not unexpected, "Experimental payload in ordinary APK: " + repr(unexpected))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--elf", type=Path)
    source.add_argument("--apk", type=Path)
    source.add_argument("--ordinary-apk", type=Path)
    parser.add_argument("--readelf", type=Path)
    args = parser.parse_args()
    if args.ordinary_apk:
        verify_ordinary_exclusion(args.ordinary_apk)
        print("Ordinary APK: experimental payload absent")
        return
    if args.readelf is None:
        parser.error("--readelf is required for native inspection")
    result = inspect_elf(args.elf, args.readelf) if args.elf else inspect_apk(args.apk, args.readelf)
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
