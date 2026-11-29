"""Static integration invariants supplement the executable Android/JUnit book tests."""

import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"
RES = ROOT / "third_party/markor/app/src/main/res"


class AndroidBookLibraryTests(unittest.TestCase):
    def test_books_are_explicit_saf_import_and_private_unexported_ui(self):
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        manifest = (ROOT / "third_party/markor/app/src/main/AndroidManifest.xml").read_text()
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        layout = (RES / "layout/knowledge__activity.xml").read_text()
        self.assertIn("Intent.ACTION_OPEN_DOCUMENT", activity)
        self.assertIn('"content".equals(uri.getScheme())', activity)
        self.assertIn("FLAG_SECURE", activity)
        self.assertIn("isAppAccessLocked()", activity)
        self.assertIn('android:name=".knowledge.KnowledgeBooksActivity"', manifest)
        self.assertIn('android:exported="false"', manifest[manifest.index('android:name=".knowledge.KnowledgeBooksActivity"'):][:150])
        self.assertIn("new Intent(this, KnowledgeBooksActivity.class)", hub)
        self.assertIn("@+id/knowledge_books_open", layout)
        self.assertIn("Intent.ACTION_CREATE_DOCUMENT", activity)
        self.assertIn("НЕЗАШИФРОВАННЫМ Markdown", activity)
        self.assertIn("store.verify(source)", activity)
        self.assertIn("clearPendingCitation()", activity)
        self.assertIn("KnowledgeBookLibrarySearch.search(store, sources, phrase)", activity)
        self.assertIn("store.verify(hit.book)", activity)
        self.assertIn("part.text.length() > 20_000", activity)

    def test_source_bounds_fail_closed_without_external_xml_or_zip_extraction(self):
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        store = (JAVA / "KnowledgeBookStore.java").read_text()
        for required in ("MAX_SOURCE_BYTES", "MAX_ZIP_UNCOMPRESSED", "MAX_ZIP_ENTRIES",
                         "MAX_PASSAGES", "MAX_TEXT_CHARS", "disallow-doctype-decl",
                         "MAX_SECTION_CHARS = 240",
                         "external-general-entities", "external-parameter-entities",
                         "validZipPath", "No readable text in book"):
            self.assertIn(required, parser)
        self.assertIn("KnowledgeBookText.extract(staged, ext)", store)
        self.assertIn("output.getFD().sync()", store)
        self.assertIn("Imported book changed or was damaged", store)

    def test_full_migration_includes_books_but_excludes_downloaded_models(self):
        inventory = (JAVA / "KnowledgeMigrationInventory.java").read_text()
        store = (JAVA / "KnowledgeBookStore.java").read_text()
        self.assertIn('DIRECTORY = "dpks-books-v1"', store)
        self.assertIn('walk(files, "files/", "open"', inventory)
        self.assertIn('DOWNLOADED_DIR = "dpks-models-v1"', inventory)
        self.assertNotIn('skipInternal.add("dpks-books-v1")', inventory)

    def test_collection_search_is_complete_bounded_and_discloses_truncation(self):
        search = (JAVA / "KnowledgeBookLibrarySearch.java").read_text()
        for invariant in ("MAX_BOOKS = 40", "MAX_TOTAL_SOURCE_BYTES",
                          "MAX_DISPLAY_HITS = 80", "totalMatchingPassages",
                          "store.verify(book)", "KnowledgeBookText.extract(",
                          "Search cancelled", "boolean truncated()"):
            self.assertIn(invariant, search)


if __name__ == "__main__":
    unittest.main()
