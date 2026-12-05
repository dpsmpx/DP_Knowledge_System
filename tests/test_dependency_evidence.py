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
        self.gradle = {"format": "dpks.gradle-runtime-evidence.v1",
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
