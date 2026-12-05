"""Native ELF validation and independent experimental packaging policy."""
import struct
import unittest
from pathlib import Path

from scripts.ci_verify_experimental_llama import elf_loads, PAGE, SYMBOLS

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "third_party/markor/app"


def elf(align=PAGE, machine=183, flags=5, offset=0, addr=0, phnum=1):
    raw = bytearray(256)
    raw[:7] = b"\x7fELF\x02\x01\x01"
    struct.pack_into("<HHI", raw, 16, 3, machine, 1)
    struct.pack_into("<Q", raw, 32, 64)
    struct.pack_into("<HHH", raw, 52, 64, 56, phnum)
    struct.pack_into("<IIQQQQQQ", raw, 64, 1, flags, offset, addr, 128, 128, align)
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
        self.assertIn("maybeCreate('flavorAtestDebug')", gradle)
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

    def test_rank_head_distinct_from_causal_logits(self):
        native = (APP / "src/flavorAtest/cpp/llama/generation.cpp").read_text()
        for marker in ("llama_model_n_cls_out", "llama_model_cls_label", "qwen3.pooling_type",
                       "LLAMA_POOLING_TYPE_RANK", "llama_get_embeddings_seq(context.get(), 0)",
                       "rank_head ? 0x44505232 : 0x44505231", "llama_get_logits_ith(context.get(), -1)"):
            self.assertIn(marker, native)
        self.assertEqual(2, len(SYMBOLS))
