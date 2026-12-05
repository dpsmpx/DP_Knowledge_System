"""Experimental M4 must not alter normal APK packaging or expose user evidence."""
from pathlib import Path
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "third_party/markor/app"
PKG = "java/net/gsantner/markor/knowledge"
MAIN = APP / "src/main" / PKG
NATIVE = APP / "src/flavorAtest"

class LocalGenerationContractTest(unittest.TestCase):
    def test_opt_in_and_isolated_service(self):
        gradle = (APP / "build.gradle").read_text()
        self.assertIn("project.findProperty('dpksLocalGeneration') == 'true'", gradle)
        self.assertIn('"DPKS_LOCAL_GENERATION", "false"', gradle)
        self.assertIn("if (dpksLocalGeneration) {", gradle)
        manifest = ET.parse(NATIVE / "AndroidManifest.xml").getroot()
        ns = "{http://schemas.android.com/apk/res/android}"
        service, = [s for s in manifest.iter("service") if s.get(ns + "name", "").endswith("KnowledgeLocalGenerationService")]
        self.assertEqual("false", service.get(ns + "exported"))
        self.assertEqual("true", service.get(ns + "isolatedProcess"))
        self.assertEqual("${dpksGenerationEnabled}", service.get(ns + "enabled"))
        client = (MAIN / "KnowledgeLocalGenerationClient.java").read_text()
        worker = (NATIVE / PKG / "KnowledgeLocalGenerationService.java").read_text()
        self.assertIn("BuildConfig.DPKS_LOCAL_GENERATION", client)
        self.assertIn("service.linkToDeath(died, 0)", client)
        self.assertIn("KnowledgeLocalGenerationContract.CANCEL", client)
        self.assertIn("verify(input, sha, size)", worker)
        self.assertLess(worker.index("verify(input, sha, size)"), worker.index('System.loadLibrary("dpks_llama")'))
        self.assertIn("KnowledgeOnnxProcessIdentity.isWorker()", worker)
        self.assertIn("Process.killProcess(Process.myPid())", worker)
        self.assertIn("KnowledgeLocalGenerationContract.prompt(fixture)", worker)
        for forbidden in ("getFilesDir(", "getSharedPreferences(", "KnowledgePythonBridge", "HttpURLConnection"):
            self.assertNotIn(forbidden, worker)
        native = (NATIVE / "cpp/llama/generation.cpp").read_text()
        for marker in ("llama_model_load_from_file_ptr", "llama_decode", "llama_sampler_sample",
                       "llama_vocab_is_eog", "llama_token_to_piece", "mp.n_gpu_layers = 0"):
            self.assertIn(marker, native)
        self.assertNotIn("llama_model_load_from_file(", native)
        script = (ROOT / "scripts/build_experimental_llama_android.sh").read_text()
        self.assertIn("d3146f2b56c2db4711ac8391871c9e529d1946d7", script)
        self.assertIn('git -C "$src" rev-parse HEAD', script)
        self.assertIn('cp "$src/LICENSE"', script)
        hub = (MAIN / "KnowledgeHubActivity.java").read_text()
        self.assertIn("this::runLocalGenerationFixture", hub)
        self.assertIn("if (localGenerationActive) cancelModelImport();", hub)
        self.assertIn("modelGeneration.get() != operation", hub)
        for folder in ("values", "values-ru"):
            names = {node.get("name") for node in ET.parse(APP / "src/main/res" / folder / "knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_models_generation_experimental", "knowledge_models_generation_report",
                             "knowledge_models_generation_case_injection"} <= names)
