"""Public DPKS navigation, independent of temporary branches and the network."""
import re
import unittest
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
DOCS = ROOT / "docs"


class DocumentationTests(unittest.TestCase):
    def test_index_includes_every_guide(self):
        index = (DOCS / "README.md").read_text(encoding="utf-8")
        for guide in DOCS.glob("*.md"):
            if guide.name != "README.md":
                self.assertIn(f"]({guide.name})", index)

    def test_local_markdown_destinations_exist(self):
        pages = [ROOT / page for page in ("README.md", "SECURITY.md",
                                          "demo/README.md", "android/README.md")]
        for page in [*pages, *DOCS.glob("*.md")]:
            fenced = False
            for number, line in enumerate(page.read_text(encoding="utf-8").splitlines(), 1):
                if line.lstrip().startswith(("```", "~~~")):
                    fenced = not fenced
                    continue
                if fenced:
                    continue
                text = re.sub(r"`[^`]*`", "", line)
                for url in re.findall(r"\]\(([^\s)]+)\)", text):
                    target = urlsplit(url)
                    if target.scheme or target.netloc or not target.path:
                        continue
                    with self.subTest(page=page.name, line=number, destination=url):
                        path = (page.parent / unquote(target.path)).resolve()
                        self.assertTrue(path.is_relative_to(ROOT) and path.exists())
