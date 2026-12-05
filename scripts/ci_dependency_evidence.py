#!/usr/bin/env python3
"""Bind resolved Gradle metadata to an exact APK; never infer license clearance."""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

DEBUG = "flavorAtestDebugRuntimeClasspath"
RELEASE = "flavorAtestReleaseRuntimeClasspath"


class EvidenceError(ValueError):
    def __init__(self, variant, reason):
        super().__init__(variant + ": " + reason)


def valid_hash(value, length=64):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{%d}" % length, value) is not None


def text(value):
    return isinstance(value, str) and bool(value) and len(value) <= 4096 and not any(ord(ch) < 32 for ch in value)


def checked_variant(data):
    if not isinstance(data, dict) or set(data) != {"components", "edges", "artifacts"}:
        raise ValueError("Invalid runtime inventory")
    if not all(isinstance(data[k], list) for k in data):
        raise ValueError("Invalid runtime arrays")
    ids = set()
    modules = set()
    for component in data["components"]:
        identifier = component["id"]
        if not text(identifier) or identifier in ids:
            raise ValueError("Duplicate or invalid component")
        ids.add(identifier)
        if "group" in component:
            if not all(text(component.get(k)) for k in ("group", "module", "version")):
                raise ValueError("Invalid module coordinate")
            modules.add(identifier)
    if not modules or not data["artifacts"]:
        raise ValueError("Empty runtime inventory")
    for edge in data["edges"]:
        if (edge["from"] not in ids or edge["selected"] not in ids
                or not text(edge["requested"]) or type(edge["constraint"]) is not bool):
            raise ValueError("Unresolved or invalid edge")
    artifact_only = {component["id"] for component in data["components"]
                     if component.get("kind") == "artifact_only"}
    if any(not identifier.startswith("file:") for identifier in artifact_only):
        raise ValueError("Invalid artifact-only identifier")
    if modules & artifact_only:
        raise ValueError("Artifact-only identifier declares module coordinates")
    if any(edge["from"] in artifact_only or edge["selected"] in artifact_only for edge in data["edges"]):
        raise ValueError("Artifact-only identifier used as graph node")
    represented = set()
    no_notice = []
    seen = set()
    for artifact in data["artifacts"]:
        component, filename, digest = (artifact[k] for k in ("component", "filename", "sha256"))
        if (component not in ids or not text(filename) or "/" in filename or "\\" in filename
                or not valid_hash(digest) or type(artifact["bytes"]) is not int or artifact["bytes"] <= 0):
            raise ValueError("Invalid artifact")
        if component in artifact_only and component != "file:" + filename + ":" + digest:
            raise ValueError("Artifact-only identity mismatch")
        key = component, filename, digest
        if key in seen:
            raise ValueError("Duplicate artifact")
        seen.add(key)
        represented.add(component)
        for field in ("notice_candidates", "nested_libraries"):
            if not isinstance(artifact[field], list) or not all(text(item) for item in artifact[field]):
                raise ValueError("Invalid archive metadata")
        if filename.lower().endswith((".aar", ".jar", ".zip")) and not artifact["notice_candidates"]:
            no_notice.append({"component": component, "filename": filename, "sha256": digest})
    if not artifact_only <= represented:
        raise ValueError("Missing artifact-only file")
    return modules, seen, {"component_count": len(ids), "module_count": len(modules),
                          "artifact_only_components": sorted(artifact_only),
                          "edge_count": len(data["edges"]), "artifact_count": len(seen),
                          "module_without_artifact": sorted(modules - represented),
                          "archives_without_notice_candidates": sorted(no_notice, key=lambda x: (x["component"], x["filename"], x["sha256"]))}


def bind(gradle, apk):
    if (gradle.get("format") != "dpks.gradle-runtime-evidence.v1"
            or apk.get("format") != "dpks.apk-evidence.v1"
            or apk.get("artifact_kind") != "integration-debug"
            or not valid_hash(apk.get("source_commit"), 40) or not valid_hash(apk.get("apk_sha256"))
            or gradle.get("source_commit") != apk.get("source_commit")
            or set(gradle["variants"]) != {DEBUG, RELEASE}):
        raise ValueError("Invalid evidence identity")
    def check(name):
        try:
            return checked_variant(gradle["variants"][name])
        except ValueError as exc:
            # All ValueError strings raised by checked_variant are fixed
            # messages; never print dependency IDs, paths or arbitrary input.
            raise EvidenceError(name, str(exc)) from exc
        except (KeyError, TypeError, AttributeError) as exc:
            raise EvidenceError(name, "Malformed runtime record") from exc
    debug, debug_artifacts, d = check(DEBUG)
    release, release_artifacts, r = check(RELEASE)
    return {"format": "dpks.dependency-evidence.v1", "source_commit": apk["source_commit"],
            "apk_sha256": apk["apk_sha256"], "artifact_kind": "integration-debug",
            "release_assembled": False, "license_signoff": False, "complete_sbom": False,
            "variants": gradle["variants"], "summaries": {DEBUG: d, RELEASE: r},
            "debug_only_modules": sorted(debug - release), "release_only_modules": sorted(release - debug),
            "debug_only_artifacts": sorted(debug_artifacts - release_artifacts),
            "release_only_artifacts": sorted(release_artifacts - debug_artifacts),
            "remaining_review": ["actual notice texts and license terms", "nested archive and native dependencies",
                                 "Chaquopy Python wheels and standard library", "packaging exclusions",
                                 "exact signed release APK and installed certificate"]}


def main(argv):
    if len(argv) != 4:
        print("Usage: ci_dependency_evidence.py GRADLE_JSON APK_JSON OUTPUT", file=sys.stderr)
        return 2
    try:
        g, a = (json.loads(Path(p).read_text(encoding="utf-8")) for p in argv[1:3])
        result = bind(g, a)
        Path(argv[3]).write_text(json.dumps(result, sort_keys=True, indent=2) + "\n", encoding="utf-8")
    except EvidenceError as exc:
        print("Runtime dependency evidence invalid: " + str(exc), file=sys.stderr)
        return 1
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        print("Runtime dependency evidence invalid: identity, input or output", file=sys.stderr)
        return 1
    print("Runtime dependency evidence: collected; license review remains open")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
