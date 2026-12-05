"""Synthetic verification of the resolved-dependency evidence contract."""
import copy
import unittest
from scripts.ci_dependency_evidence import bind, DEBUG, RELEASE


class DependencyEvidenceTests(unittest.TestCase):
    def setUp(self):
        def variant(module, notices):
            return {"components": [{"id": "project :app"},
                    {"id": module, "group": "example", "module": module.split(":")[1], "version": "1"}],
                    "edges": [{"from": "project :app", "selected": module, "requested": module, "constraint": False}],
                    "artifacts": [{"component": module, "filename": "fixture.aar", "bytes": 42,
                                   "sha256": "a" * 64, "notice_candidates": notices,
                                   "nested_libraries": ["classes.jar"]}]}
        self.gradle = {"format": "dpks.gradle-runtime-evidence.v1", "source_commit": "b" * 40,
                       "variants": {DEBUG: variant("example:debug:1", ["META-INF/NOTICE"]),
                                    RELEASE: variant("example:release:1", [])}}
        self.apk = {"format": "dpks.apk-evidence.v1", "artifact_kind": "integration-debug",
                    "source_commit": "b" * 40, "apk_sha256": "c" * 64}

    def test_exact_binding_and_review_queues(self):
        result = bind(self.gradle, self.apk)
        self.assertEqual(self.apk["apk_sha256"], result["apk_sha256"])
        self.assertEqual(self.apk["source_commit"], result["source_commit"])
        self.assertEqual(["example:debug:1"], result["debug_only_modules"])
        self.assertEqual(["example:release:1"], result["release_only_modules"])
        self.assertEqual(1, len(result["summaries"][RELEASE]["archives_without_notice_candidates"]))
        self.assertEqual([], result["summaries"][DEBUG]["archives_without_notice_candidates"])
        self.assertFalse(result["license_signoff"])
        self.assertFalse(result["release_assembled"])
        self.assertFalse(result["complete_sbom"])
        self.assertEqual(result, bind(self.gradle, self.apk))

    def test_invalid_inputs(self):
        for mutation in ("edge", "hash", "duplicate", "filename", "missing_variant", "empty"):
            with self.subTest(mutation=mutation):
                g = copy.deepcopy(self.gradle)
                d = g["variants"][DEBUG]
                if mutation == "edge":
                    d["edges"][0]["selected"] = "unresolved"
                elif mutation == "hash":
                    d["artifacts"][0]["sha256"] = "bad"
                elif mutation == "duplicate":
                    d["artifacts"].append(d["artifacts"][0])
                elif mutation == "filename":
                    d["artifacts"][0]["filename"] = "/cache/fixture.aar"
                elif mutation == "missing_variant":
                    del g["variants"][RELEASE]
                else:
                    d["artifacts"] = []
                with self.assertRaises(ValueError):
                    bind(g, self.apk)

    def test_artifact_only_is_not_a_module(self):
        d = self.gradle["variants"][DEBUG]
        identity = "file:runtime.jar:" + "d" * 64
        d["components"].append({"id": identity, "kind": "artifact_only"})
        d["artifacts"].append({"component": identity, "filename": "runtime.jar", "bytes": 7,
                               "sha256": "d" * 64, "notice_candidates": [], "nested_libraries": []})
        result = bind(self.gradle, self.apk)
        self.assertEqual([identity], result["summaries"][DEBUG]["artifact_only_components"])
        self.assertEqual(1, result["summaries"][DEBUG]["module_count"])
        self.assertEqual(2, result["summaries"][DEBUG]["artifact_count"])
        d["artifacts"][-1]["sha256"] = "e" * 64
        with self.assertRaisesRegex(ValueError, "Artifact-only identity mismatch"):
            bind(self.gradle, self.apk)

    def test_report_commit_mismatch(self):
        self.gradle["source_commit"] = "e" * 40
        with self.assertRaisesRegex(ValueError, "Invalid evidence identity"):
            bind(self.gradle, self.apk)

    def test_variant_diagnostic(self):
        self.gradle["variants"][RELEASE]["edges"][0]["selected"] = "missing"
        with self.assertRaisesRegex(ValueError, RELEASE + ": Unresolved or invalid edge"):
            bind(self.gradle, self.apk)
