"""DPKS Markdown preview auto-link contract and executable JavaScript safety cases."""

from pathlib import Path
import shutil
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[1]
CONVERTER = (ROOT / "third_party/markor/app/src/main/java/net/gsantner/markor"
             "/format/markdown/MarkdownTextConverter.java")
ASSET = ROOT / "third_party/markor/app/src/main/assets/dpks/linkify-bare-urls.js"
JS_TEST = ROOT / "tests/preview_bare_urls.test.cjs"


class AndroidPreviewBareLinksTests(unittest.TestCase):
    def test_preview_integration_only_runs_for_dpks_and_keeps_flexmark_autolinks(self):
        converter = CONVERTER.read_text(encoding="utf-8")
        self.assertIn("AutolinkExtension.create()", converter)
        self.assertIn("if (AppLockManager.isDpks(context))", converter)
        self.assertIn('JS_PREFIX + "dpks/linkify-bare-urls.js" + JS_POSTFIX', converter)
        self.assertIn("window.dpksLinkifyBareUrls(document.body)", converter)
        self.assertIn("return putContentIntoTemplate(", converter)

    def test_preview_linkifier_never_rewrites_markdown_or_executes_remote_requests(self):
        script = ASSET.read_text(encoding="utf-8")
        for required in ("createTreeWalker", "createDocumentFragment", "createTextNode",
                         "createElement('a')", "parentElement.closest(EXCLUDED)",
                         "new URL(uri)", "MAX_LINKS = 1000", "MAX_TEXT_NODES = 20000",
                         "checked.username", "checked.password"):
            self.assertIn(required, script)
        for forbidden in ("innerHTML", "fetch(", "XMLHttpRequest", "window.open(",
                          "eval(", "location.href ="):
            self.assertNotIn(forbidden, script)

    def test_javascript_matcher_and_dom_synthetic_cases(self):
        runtime = shutil.which("node")
        if runtime is None:
            self.skipTest("Node.js unavailable; static preview safety contracts still run")
        checked = subprocess.run([runtime, "--test", str(JS_TEST)], cwd=ROOT,
                                 capture_output=True, text=True, timeout=20)
        self.assertEqual(0, checked.returncode, checked.stdout + checked.stderr)


if __name__ == "__main__":
    unittest.main()
