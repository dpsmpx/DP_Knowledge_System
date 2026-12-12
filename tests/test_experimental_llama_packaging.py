"""Native ELF validation and independent experimental packaging policy."""
import struct
import tempfile
import unittest
import zipfile
from unittest.mock import patch
from pathlib import Path

from scripts.ci_verify_experimental_llama import (elf_loads, PAGE, SYMBOLS, PIN, LIBRARY,
    inspect_apk, verify_ordinary_exclusion, EXPECTED_JNI)
import hashlib

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "third_party/markor/app"


def elf(align=PAGE, machine=183, flags=5, offset=0, addr=0, phnum=1):
    raw = bytearray(256)
    raw[:7] = b"\x7fELF\x02\x01\x01"
    struct.pack_into("<HHI", raw, 16, 3, machine, 1)
    struct.pack_into("<Q", raw, 32, 64)
    struct.pack_into("<HHH", raw, 52, 64, 56, phnum)
    struct.pack_into("<IIQQQQQQ", raw, 64, 1, flags, offset, addr, addr, 128, 128, align)
    return bytes(raw)


class ExperimentalLlamaPackagingTest(unittest.TestCase):
    def test_elf64_arm64_page_alignment(self):
        self.assertEqual([PAGE], elf_loads(elf()))
        self.assertEqual([2 * PAGE], elf_loads(elf(align=2 * PAGE)))
        for raw in (elf(align=4096), elf(machine=62), elf(flags=7), elf(addr=4096),
                    elf(offset=200), elf(phnum=256), b"bad", elf(align=PAGE+1)):
            with self.assertRaises(ValueError):
                elf_loads(raw)

    def test_debug_only_and_same_workflow_native_smoke(self):
        gradle = (APP / "build.gradle").read_text()
        sources = gradle.split("sourceSets {", 1)[1].split("buildTypes {", 1)[0]
        self.assertIn("flavorAtest {", sources)
        self.assertIn("beforeVariants(selector().withBuildType('release'))", gradle)
        self.assertIn("if (dpksLocalGeneration) variantBuilder.enable = false", gradle)
        self.assertIn("keepDebugSymbols += ['**/libdpks_llama.so']", gradle)
        self.assertIn("adapter changed after native verification", gradle)
        release = gradle.split("buildTypes {", 1)[1].split("buildFeatures", 1)[0]
        self.assertIn('"DPKS_LOCAL_GENERATION", "false"', release)
        self.assertIn("dpksGenerationEnabled: 'false'", release)
        flow = (ROOT / ".github/workflows/android-knowledge-ci.yml").read_text()
        self.assertIn("git diff --quiet HEAD^ HEAD --", flow)
        self.assertIn("experimental_llama:", flow)
        self.assertIn("ndk;28.2.13676358", flow)
        self.assertLess(flow.index("Upload verified debug QA candidate"), flow.index("Select optional native smoke"))
        self.assertIn("ci_verify_experimental_llama.py --apk", flow)
        self.assertIn("dpks-experimental-arm64-debug.apk", flow)

    def test_packaged_bytes_and_ordinary_exclusion(self):
        payload = elf()
        digest = hashlib.sha256(payload).hexdigest()
        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder) / "fixture.apk"
            def write(stamp=digest, missing=False):
                with zipfile.ZipFile(apk, "w", compression=zipfile.ZIP_DEFLATED) as z:
                    for name in sorted(EXPECTED_JNI):
                        z.writestr(name, b"fixture")
                    if not missing:
                        z.writestr(LIBRARY, payload)
                    z.writestr("assets/dpks-llama-revision.txt", PIN)
                    z.writestr("assets/dpks-llama-LICENSE.txt", "MIT License")
                    z.writestr("assets/dpks-llama-sha256.txt", stamp)
            write()
            with patch("scripts.ci_verify_experimental_llama.inspect_elf",
                       return_value={"sha256": digest}):
                self.assertEqual(digest, inspect_apk(apk, Path("readelf"))["input_elf_sha256"])
                write("0" * 64)
                with self.assertRaisesRegex(ValueError, "differs from verified"):
                    inspect_apk(apk, Path("readelf"))
                write(missing=True)
                with self.assertRaisesRegex(ValueError, "missing=.*libdpks_llama"):
                    inspect_apk(apk, Path("readelf"))
            with self.assertRaisesRegex(ValueError, "Experimental payload"):
                verify_ordinary_exclusion(apk)
            with zipfile.ZipFile(apk, "w") as z:
                z.writestr("AndroidManifest.xml", b"fixture")
            verify_ordinary_exclusion(apk)

    def test_rank_head_distinct_from_causal_logits(self):
        native = (APP / "src/flavorAtest/cpp/llama/generation.cpp").read_text()
        for marker in ("llama_model_n_cls_out", "llama_model_cls_label", "qwen3.pooling_type",
                       "LLAMA_POOLING_TYPE_RANK", "llama_get_embeddings_seq(context.get(), 0)",
                       "rank_head ? 0x44505232 : 0x44505231", "llama_get_logits_ith(context.get(), -1)"):
            self.assertIn(marker, native)
        self.assertEqual(2, len(SYMBOLS))
