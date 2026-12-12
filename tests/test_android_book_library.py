"""Static integration invariants supplement the executable Android/JUnit book tests."""

import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"
RES = ROOT / "third_party/markor/app/src/main/res"


class AndroidBookLibraryTests(unittest.TestCase):
    def test_book_links_support_backward_compatible_indexed_passage_v2(self):
        links = (JAVA / "KnowledgeBookNoteLink.java").read_text()
        back = (JAVA / "KnowledgeBookBacklinks.java").read_text()
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        worksheet = (JAVA / "KnowledgeBookQuestionWorksheet.java").read_text()
        outline = (JAVA / "KnowledgeBookStudyOutline.java").read_text()
        for invariant in ('position < 0 ? "" : "&p=" + position',
                          'suffix.matches("&p=(0|[1-9][0-9]{0,3})")',
                          'static Reference parseAt(final String markdown, final int start)',
                          'reference.passageIndex >= extracted.passages.size()',
                          'reference.citationSha256.equals(fingerprint(indexed))',
                          'KnowledgeBookText.Passage unique = null'):
            self.assertIn(invariant, links)
        self.assertIn('KnowledgeBookNoteLink.parseAt(markdown, start)', back)
        self.assertIn('text.passages.get(passageIndex), passageIndex)', books)
        self.assertIn('KnowledgeBookNoteLink.create(sha256, part, hit.passageIndex)', worksheet)
        self.assertIn('sha256, first, section.firstPassageIndex)', outline)

    def test_book_source_link_rejects_repeated_locations_before_review_or_open(self):
        links = (JAVA / "KnowledgeBookNoteLink.java").read_text()
        cases = (ROOT / "third_party/markor/app/src/test/java/net/gsantner/markor/knowledge")
        for invariant in ("KnowledgeBookText.Passage unique = null",
                          "if (unique != null)",
                          'throw new IOException("Ambiguous citation: multiple passages share the link")',
                          "if (unique != null) return unique"):
            self.assertIn(invariant, links)
        self.assertIn("identicalPassagesWithRestartedSectionNumbersAreAmbiguous",
                      (cases / "KnowledgeBookNoteLinkTest.java").read_text())
        self.assertIn("repeatedHeadingAndParagraphCannotBeUsedAsUniqueBookEvidence",
                      (cases / "KnowledgeBookReviewGuardTest.java").read_text())

    def test_question_worksheets_are_non_authoritative_at_book_review_boundary(self):
        guard = (JAVA / "KnowledgeBookReviewGuard.java").read_text()
        junit = (ROOT / "third_party/markor/app/src/test/java/net/gsantner/markor/knowledge"
                 / "KnowledgeBookReviewGuardTest.java").read_text()
        for invariant in ('"# Рабочий лист: вопрос по книге\\n\\n"',
                          '"# Рабочий лист: вопрос по нескольким книгам\\n\\n"',
                          'filename.startsWith("book-question-")',
                          'KnowledgeBookNoteLink.findGeneratedCitation(markdown)',
                          'markdown.startsWith(literalQuote)'):
            self.assertIn(invariant, guard)
        self.assertIn("questionWorksheetsCannotBypassBookEvidenceReview", junit)
        self.assertIn('reject(store, "renamed-multiple.md", library)', junit)
        self.assertIn('reject(store, "renamed-single.md", single)', junit)

    def test_cross_book_identical_excerpts_are_flagged_without_semantic_claims(self):
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        junit = (ROOT / "third_party/markor/app/src/test/java/net/gsantner/markor/knowledge"
                 / "KnowledgeBookLibraryQuestionWorksheetTest.java").read_text()
        for invariant in ("appendExactExcerptDuplicates(note, selected)",
                          "selected.get(i).passage.text.equals(selected.get(j).passage.text)",
                          "Дословные повторы выбранных выдержек",
                          "разные тексты также не доказывают независимость"):
            self.assertIn(invariant, worksheet)
        self.assertIn("identicalChosenExcerptsWarnWithoutClaimingIndependentEvidence", junit)

    def test_cross_book_preview_and_export_reverify_unselected_sources_at_completion(self):
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        junit = (ROOT / "third_party/markor/app/src/test/java/net/gsantner/markor/knowledge"
                 / "KnowledgeBookLibraryQuestionWorksheetTest.java").read_text()
        self.assertIn("for (final KnowledgeBookLibraryQuestionEvidence.BookCount source : scanned.bookCounts)",
                      worksheet)
        self.assertIn("store.verify(source.book);", worksheet)
        self.assertEqual(2, worksheet.count("verifyAllScannedBooks(store, verified);"))
        self.assertIn("lateMutationOfUnselectedBookRejectsFinalAudit", junit)
        self.assertIn("verifyAllScannedBooks(store, scanned)", junit)
        self.assertIn('stream.write("late corruption"', junit)

    def test_follow_up_reading_link_is_bounded_and_not_a_promoted_quote(self):
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        for invariant in ("private static final class FurtherReading",
                          "suggestedReading.add(suggestFurtherReading(local, local.hits.get(rank)))",
                          "candidate.passageIndex == chosen.passageIndex",
                          "candidate.passageIndex < best.passageIndex",
                          "next.passage, next.passageIndex)",
                          "Ссылка — один проверяемый",
                          "не добавленная основная цитата"):
            self.assertIn(invariant, worksheet)
        self.assertNotIn("HttpURLConnection", worksheet)
        self.assertNotIn("SharedPreferences", worksheet)

    def test_cross_book_extracted_text_coverage_is_distinct_from_selected_excerpts(self):
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        for invariant in ("final List<Set<String>> extractedBookWords = new ArrayList<>()",
                          "for (final KnowledgeBookQuestionEvidence.Hit passage : local.hits)",
                          "present.addAll(wordsIn(local.matchedWords(passage)))",
                          "appendExtractedBookCoverage(note, selected, extractedBookWords,",
                          "Буквальные слова во всём извлечённом тексте выбранных книг",
                          "«—» не доказывает отсутствия понятия",
                          "wholeExtractedText.get(i).contains(term) && !selectedWords.contains(term)",
                          "неподдержанные элементы не анализируются"):
            self.assertIn(invariant, worksheet)
        self.assertNotIn("BookQuestionAI", worksheet)
        self.assertNotIn("SharedPreferences", worksheet)

    def test_cross_book_manual_excerpt_guide_is_literal_ephemeral_and_source_specific(self):
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("class SelectionGuide", "selectionGuide(final List<BookOptions> options,",
                          "prior.size() != position", "book.bookName.equals(choice.bookName)",
                          "book.matchedWords.get(choice.rank)", "additions.removeAll(covered)",
                          "Пока не найдены:", "Отсутствие слова здесь не означает"):
            self.assertIn(invariant, worksheet)
        for invariant in ("KnowledgeBookLibraryQuestionWorksheet.selectionGuide(options,",
                          "guide.labels.toArray(new String[0])", "guide.status",
                          "book.bookName.substring(0, 12)",
                          "hit.sha256.substring(0, 12)"):
            self.assertIn(invariant, activity)
        for forbidden in ("SharedPreferences", "HttpURLConnection", "HttpsURLConnection", "Log."):
            self.assertNotIn(forbidden, worksheet)

    def test_cross_book_question_passage_choices_are_ranked_reverified_and_bounded(self):
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        overview = (JAVA / "KnowledgeBookLibraryQuestionEvidence.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("MAX_ALTERNATIVES = 5", "class PassageChoice",
                          "class BookOptions", "validateChoices(question, choices)",
                          "KnowledgeBookLibraryQuestionEvidence.find(store, allBooks, question)",
                          "final KnowledgeBookQuestionEvidence.Summary local = rankedBook(",
                          "store.verify(book);",
                          "markdownWithChoices(", "suggestedNameWithChoices(",
                          'choice.bookName + "#" + choice.rank',
                          "rank >= local.hits.size()"):
            self.assertIn(invariant, worksheet)
        self.assertIn("Hit(final KnowledgeBookStore.Book source,", overview)
        for invariant in ("loadLibraryQuestionAlternatives(question, chosenNames)",
                          "KnowledgeBookLibraryQuestionWorksheet.alternatives(store, sources,",
                          "showLibraryQuestionAlternative(", ".setSingleChoiceItems(",
                          "KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(",
                          "KnowledgeBookLibraryQuestionWorksheet.suggestedNameWithChoices(",
                          "clearPendingCitation()", "activeLibraryQuestionDialog",
                          "showLibraryQuestionDialog(choices)", "dismissLibraryQuestionDialog();"):
            self.assertIn(invariant, activity)

    def test_cross_book_question_coverage_reuses_literal_terms_only(self):
        evidence = (JAVA / "KnowledgeBookQuestionEvidence.java").read_text()
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        for invariant in ("static List<String> questionTerms", "words(question, true, null)",
                          "MAX_TERMS = 16", "matchedWords(final Hit hit)"):
            self.assertIn(invariant, evidence)
        for invariant in ("appendLiteralCoverage(note, selected,",
                          "KnowledgeBookQuestionEvidence.questionTerms(question)",
                          'hit.matchedWords.split(", ")',
                          "Матрица буквальных совпадений", "отсутствие **в этом фрагменте**",
                          "Не найдены ни в одной выбранной выдержке", "store, allBooks, question"):
            self.assertIn(invariant, worksheet)
        self.assertNotIn("BookQuestionAI", worksheet)

    def test_question_worksheet_has_verifiable_sources_and_explicit_export(self):
        worksheet = (JAVA / "KnowledgeBookQuestionWorksheet.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("MAX_SOURCES = 5", "MAX_MARKDOWN_BYTES = 96_000",
                          "KnowledgeBookQuestionEvidence.find(source, question)",
                          "KnowledgeBookNoteLink.create(sha256, part, hit.passageIndex)",
                          "KnowledgeBookCitation.escape(question.trim())",
                          "KnowledgeBookCitation.escape(preview)",
                          "не ответ ИИ", "Заполнить вручную",
                          "Evidence is detached from the original extraction"):
            self.assertIn(invariant, worksheet)
        for invariant in ("chooseQuestionWorksheetDestination()",
                          "chooseQuestionWorksheetStorage(book, question, pageIndex, positions)",
                          "createQuestionWorksheet(book, question, pageIndex, positions,",
                          "store.verify(book)",
                          "KnowledgeBookReader.extract(",
                          "KnowledgeBookQuestionWorksheet.markdown(",
                          "KnowledgeBookQuoteTransfer.stage(name, bytes)",
                          "showPendingMarkdownExportDialog()",
                          "activeEvidenceQuestion = question",
                          'activeEvidenceQuestion = ""',
                          "if (isAppAccessLocked() || !questionMode",
                          "Подбор вопроса очищен при уходе в фон",
                          "evidenceWorksheetButton.setEnabled(!page.isEmpty())"):
            self.assertIn(invariant, activity)
        self.assertNotIn("HttpURLConnection", worksheet)
        self.assertNotIn("SharedPreferences", worksheet)
        self.assertNotIn("Log.", worksheet)

    def test_manual_question_evidence_selection_is_bounded_reverified_and_filename_scoped(self):
        worksheet = (JAVA / "KnowledgeBookQuestionWorksheet.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("checkedPositions(selectedPositions, page.size())",
                          "selected.size() > MAX_SOURCES", "!seen.add(index)",
                          "page.get(pagePosition)",
                          "filename.append(\"-s\")", "shortHash(checked.toString())"):
            self.assertIn(invariant, worksheet)
        for invariant in ("setMultiChoiceItems(labels, checked,",
                          "checked[index] = false",
                          "setItemChecked(index, false)",
                          "pageIndex != passagePageIndex || page != questionPage",
                          "new ArrayList<>(selectedPositions)",
                          "pageIndex, chosen)"):
            self.assertIn(invariant, activity)
        self.assertNotIn("HttpURLConnection", worksheet)
        self.assertNotIn("SharedPreferences", worksheet)

    def test_question_preview_is_grounded_near_exact_late_word(self):
        snippet = (JAVA / "KnowledgeBookSearchSnippet.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        worksheet = (JAVA / "KnowledgeBookQuestionWorksheet.java").read_text()
        for invariant in ("previewForWords(final String text, final List<String> queryTerms,",
                          "Character.isLetterOrDigit(cp)",
                          "wanted.contains(text.substring(start, offset)",
                          "text.length() > 20_000", "return around(text, start, length, maxChars)"):
            self.assertIn(invariant, snippet)
        self.assertIn("part.text, questionEvidence.terms, 240", activity)
        self.assertIn("hit.passage.text, questionEvidence.terms, 90", activity)
        self.assertIn("part.text, evidence.terms, 260", worksheet)

    def test_question_evidence_is_offline_literal_and_requires_source_reverification(self):
        evidence = (JAVA / "KnowledgeBookQuestionEvidence.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("MAX_QUESTION_CHARS = 240", "MAX_TERMS = 16",
                          "PAGE_SIZE = 40", "MAX_PASSAGES = 10_000",
                          "MAX_PASSAGE_CHARS = 20_000",
                          "Thread.currentThread().isInterrupted()",
                          "onlyThese.contains(token)",
                          "hit.matchedTerms).reversed()",
                          "Collections.unmodifiableList(new ArrayList<>(found))"):
            self.assertIn(invariant, evidence)
        for invariant in ("searchQuestionEvidence()", "KnowledgeBookQuestionEvidence.find(text, question)",
                          "store.verify(book)", "showQuestionEvidencePage(0)",
                          "showCurrentPassagePage(passagePageIndex - 1)",
                          "showCurrentPassagePage(passagePageIndex + 1)",
                          "openPassageIndex(selected, extracted, questionPage.get(position).passageIndex)",
                          "questionEvidence = null", "questionMode = false",
                          "Подбор буквальных фрагментов по вопросу (не ответ ИИ)"):
            self.assertIn(invariant, activity)
        self.assertNotIn("HttpURLConnection", evidence)
        self.assertNotIn("SharedPreferences", evidence)

    def test_question_coverage_is_explainable_and_stale_results_cannot_be_exported(self):
        evidence = (JAVA / "KnowledgeBookQuestionEvidence.java").read_text()
        worksheet = (JAVA / "KnowledgeBookQuestionWorksheet.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("private final int termMask", "Integer.bitCount(mask)",
                          "Collections.unmodifiableList(new ArrayList<>(queryTerms))",
                          "matchedWords(final Hit hit)", "missingWords(final Hit hit)"):
            self.assertIn(invariant, evidence)
        for invariant in ("Буквально найдены:", "Не найдены в этом фрагменте:",
                          "evidence.matchedWords(hit)", "evidence.missingWords(hit)"):
            self.assertIn(invariant, worksheet)
        for invariant in ("query.addTextChangedListener(new TextWatcher()",
                          "invalidateQuestionEvidence();", "questionEvidence.matchedWords(hit)",
                          "questionEvidence.missingWords(hit)",
                          "!question.contentEquals(query.getText())",
                          "!activeEvidenceQuestion.contentEquals(query.getText())"):
            self.assertIn(invariant, activity)

    def test_epub_xhtml_preformatted_code_is_bounded_and_source_linked(self):
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        citations = (JAVA / "KnowledgeBookCitation.java").read_text()
        links = (JAVA / "KnowledgeBookNoteLink.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ('MAX_PREFORMATTED_CHARS = 20_000',
                          'trimOuterBlankLines(text.toString())',
                          'XHTML pre inside readable text',
                          'Executable or styled content inside XHTML pre',
                          '"pre".equals(capturing) && "code".equals(element)',
                          '"код"'):
            self.assertIn(invariant, parser)
        self.assertIn('"код".equals(quote.unit) ? "Код"', citations)
        self.assertIn('"код".equals(passage.unit)', links)
        self.assertIn('message.setTypeface(Typeface.MONOSPACE)', activity)
        self.assertIn('"код".equals(part.unit)', activity)
        self.assertIn('final AlertDialog quoteDialog = new AlertDialog.Builder(this)', activity)

    def test_xhtml_structured_figure_captions_and_definitions_remain_citable(self):
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        links = (JAVA / "KnowledgeBookNoteLink.java").read_text()
        citations = (JAVA / "KnowledgeBookCitation.java").read_text()
        for invariant in ('xhtmlFigureDepth', 'xhtmlDefinitionListDepth',
                          'figureCaptionSeen',
                          'XHTML figure caption outside direct figure',
                          'XHTML definition outside direct list',
                          'XHTML structured text nesting limit',
                          '|| "figure".equals(element) || "dl".equals(element)',
                          '"подпись иллюстрации"', '"термин"', '"определение"'):
            self.assertIn(invariant, parser)
        for unit in ('"подпись иллюстрации"', '"термин"', '"определение"'):
            self.assertIn(unit + '.equals(passage.unit)', links)
            self.assertIn(unit + '.equals(quote.unit)', citations)
        self.assertNotIn('attrs.getValue("alt")', parser)

    def test_epub_xhtml_table_cells_have_bounded_source_linked_units(self):
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        links = (JAVA / "KnowledgeBookNoteLink.java").read_text()
        citations = (JAVA / "KnowledgeBookCitation.java").read_text()
        for invariant in ('xhtmlTableDepth', 'xhtmlRowDepth',
                          'Nested table or table inside readable text',
                          'XHTML table cell outside direct row',
                          'XHTML table nesting limit',
                          '|| "table".equals(element)',
                          '"подпись таблицы"', '"ячейка"'):
            self.assertIn(invariant, parser)
        self.assertIn('"ячейка".equals(passage.unit)', links)
        self.assertIn('"подпись таблицы".equals(passage.unit)', links)
        self.assertIn('"ячейка".equals(quote.unit) ? "Ячейка"', citations)
        self.assertIn('"подпись таблицы".equals(quote.unit) ? "Подпись таблицы"', citations)

    def test_standalone_xhtml_is_saf_only_and_source_identity_bound(self):
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        store = (JAVA / "KnowledgeBookStore.java").read_text()
        position = (JAVA / "KnowledgeBookReadingPosition.java").read_text()
        self.assertIn('"application/xhtml+xml"', activity)
        self.assertIn('"xhtml".equals(extension)', parser)
        self.assertIn('new ParagraphHandler(items, "standalone-xhtml"', parser)
        self.assertIn('XHTML_NAMESPACE.equals(uri)', parser)
        self.assertIn('xhtmlBodyDepth > 0', parser)
        self.assertIn('KnowledgeBookReader.extract(staged, ext)', store)
        self.assertIn('pdf|xhtml)', store)
        self.assertIn('pdf|xhtml)', position)
        self.assertNotIn('"html".equals(extension)', parser)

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
        self.assertIn("KnowledgeBookLibrarySearch.searchPage(store, sources, phrase,", activity)
        self.assertIn("showCollectionComparison", activity)
        self.assertIn("collectionBookCounts.addAll(summary.bookCounts)", activity)
        self.assertIn("KnowledgeBookSearchSnippet.preview(passage.text, phrase, 180)", activity)
        self.assertIn("KnowledgeBookSearchSnippet.preview(p.text, activePassageQuery, 240)", activity)
        self.assertIn("showCollectionPage(activeCollectionQuery, collectionPageIndex + 1)", activity)
        self.assertIn("showCollectionPage(activeCollectionQuery, collectionPageIndex - 1)", activity)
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
        self.assertIn("KnowledgeBookReader.extract(staged, ext)", store)
        self.assertIn("output.getFD().sync()", store)
        self.assertIn("Imported book changed or was damaged", store)

    def test_full_migration_includes_books_but_excludes_downloaded_models(self):
        inventory = (JAVA / "KnowledgeMigrationInventory.java").read_text()
        store = (JAVA / "KnowledgeBookStore.java").read_text()
        self.assertIn('DIRECTORY = "dpks-books-v1"', store)
        self.assertIn('walk(files, "files/", "open"', inventory)
        self.assertIn('DOWNLOADED_DIR = "dpks-models-v1"', inventory)
        self.assertNotIn('skipInternal.add("dpks-books-v1")', inventory)

    def test_multi_book_question_worksheet_requires_explicit_source_selection(self):
        worksheet = (JAVA / "KnowledgeBookLibraryQuestionWorksheet.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("MIN_BOOKS = 2", "MAX_BOOKS = 5", "MAX_MARKDOWN_BYTES = 96_000",
                          "KnowledgeBookLibraryQuestionEvidence.find(store, allBooks, question)",
                          "selected.size() != choices.size()", "!unique.add(name)",
                          "hit.sha256, passage, hit.passageIndex)",
                          "KnowledgeBookCitation.escape(preview)",
                          "Заполнить вручную", "Collections.sort(stable)"):
            self.assertIn(invariant, worksheet)
        for invariant in ("chooseLibraryQuestionWorksheet()",
                          "collectionQuestionHits.size() >= KnowledgeBookLibraryQuestionWorksheet.MIN_BOOKS",
                          "setMultiChoiceItems(labels, checked,",
                          "choice.bookName.equals(book.file.getName())",
                          "KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(store, sources,",
                          "KnowledgeBookQuoteTransfer.stage(name, bytes)",
                          "showPendingMarkdownExportDialog()",
                          "activeLibraryEvidenceQuestion = \"\"",
                          "refreshCollectionTools()"):
            self.assertIn(invariant, activity)
        self.assertNotIn("HttpURLConnection", worksheet)
        self.assertNotIn("SharedPreferences", worksheet)

    def test_cross_book_question_overview_is_local_bounded_and_reverified(self):
        evidence = (JAVA / "KnowledgeBookLibraryQuestionEvidence.java").read_text()
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        for invariant in ("MAX_BOOKS = KnowledgeBookLibrarySearch.MAX_BOOKS",
                          "MAX_TOTAL_SOURCE_BYTES", "KnowledgeBookQuestionEvidence.validateQuestion(question)",
                          "!unique.add(book.file.getName())", "store.verify(book)",
                          "KnowledgeBookReader.extract(",
                          "KnowledgeBookQuestionEvidence.find(extracted, question)",
                          "local.hits.get(0)", "Thread.currentThread().isInterrupted()",
                          "Collections.unmodifiableList(new ArrayList<>(top))"):
            self.assertIn(invariant, evidence)
        for invariant in ("searchCollectionQuestion()",
                          "KnowledgeBookLibraryQuestionEvidence.find(store, sources, question)",
                          "collectionQuestionHits.addAll(summary.hits)",
                          "collectionQuestionMode = true",
                          "if (collectionQuestionMode) return false;",
                          "openCollectionQuestionHit(collectionQuestionHits.get(position))",
                          "KnowledgeBookNoteLink.create(hit.sha256, current).equals(",
                          "collectionQuestionHits.clear()",
                          "collectionQuery.setText(\"\")"):
            self.assertIn(invariant, activity)
        self.assertNotIn("HttpURLConnection", evidence)
        self.assertNotIn("SharedPreferences", evidence)

    def test_collection_search_is_complete_bounded_and_discloses_truncation(self):
        search = (JAVA / "KnowledgeBookLibrarySearch.java").read_text()
        for invariant in ("MAX_BOOKS = 40", "MAX_TOTAL_SOURCE_BYTES",
                          "MAX_DISPLAY_HITS = 80", "totalMatchingPassages",
                          "Collections.unmodifiableList(new ArrayList<>(byBook))",
                          "searchPage(final KnowledgeBookStore store,",
                          "final long first = (long) pageIndex * pageSize",
                          "store.verify(book)", "KnowledgeBookReader.extract(",
                          "Search cancelled", "boolean truncated()"):
            self.assertIn(invariant, search)

    def test_collection_positions_survive_preview_exports_and_comparison(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        search = (JAVA / "KnowledgeBookLibrarySearch.java").read_text()
        comparison = (JAVA / "KnowledgeBookComparisonDraft.java").read_text()
        self.assertIn('public final int passageIndex;', search)
        self.assertIn('displayed.add(new Hit(book, passage, passageIndex))', search)
        self.assertIn('new BookCount(book, local, firstPassage, firstPassageIndex)', search)
        self.assertIn('hit.passage, hit.passageIndex', books)
        self.assertIn('showPassage(hit.book, checked, hit.passageIndex)', books)
        self.assertIn('chooseNoteType(book, part, passageIndex)', books)
        self.assertIn('promptAnnotation(book, passage, passageIndex)', books)
        self.assertIn('promptDecisionDraft(book, passage, passageIndex)', books)
        self.assertIn('promptStudyCard(book, passage, passageIndex)', books)
        self.assertIn('verifiedNote(book, passage, passageIndex', books)
        self.assertIn('verifiedCitationIndex(book, passage, passageIndex)', books)
        self.assertIn('KnowledgeBookNoteLink.create(hit.sha256, first,', comparison)
        self.assertIn('hit.passageIndex)).append(")\\n\\n")', comparison)

    def test_book_sections_navigation_and_per_book_total_are_not_inferred(self):
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        sections = (JAVA / "KnowledgeBookSections.java").read_text()
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        for invariant in ('addAction(menu, "Разделы книги · перейти", this::showSections)',
                          "KnowledgeBookSections.page(sections, pageIndex)",
                          "KnowledgeBookNoteLink.findVerifiedPassage(checked, reference)",
                          "store.verify(book)", "KnowledgeBookReader.extract(",
                          "extracted.searchPage(phrase, pageIndex, PASSAGE_PAGE_SIZE)",
                          "showCurrentPassagePage(passagePageIndex + 1)",
                          "showCurrentPassagePage(passagePageIndex - 1)",
                          "else showPassagesPage(activePassageQuery, pageIndex)",
                          "nextPassages.setEnabled(last < total)",
                          "found.totalMatches"):
            self.assertIn(invariant, activity)
        for invariant in ("PAGE_SIZE = 40", "firstPassageIndex", "passageCount",
                          "pageCount(", "Collections.unmodifiableList(found)"):
            self.assertIn(invariant, sections)
        self.assertIn("int totalMatches", parser)
        self.assertIn("final long first = (long) pageIndex * pageSize", parser)
        self.assertIn("if (total >= first && total < end) results.add(part)", parser)

    def test_epub_publisher_toc_only_opens_verified_extracted_passages(self):
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        for invariant in (
                'addAction(menu, "Оглавление EPUB · перейти", this::showEpubToc)',
                "if (!extracted.toc.isEmpty())",
                "store.verify(book)", "showEpubTocPage(",
                "openPassageIndex(book, text,",
                "KnowledgeBookNoteLink.findVerifiedPassage(checked, reference)"):
            self.assertIn(invariant, activity)
        for invariant in ("public final List<NavigationEntry> toc", "final int firstPassageIndex",
                          "repeatedFiles.contains(link.path)", "source.anchors.get(link.key())",
                          "targets.get(link.key()) != 1", "getRawQuery() != null",
                          "disallow-doctype-decl", "MAX_SECTION_CHARS"):
            self.assertIn(invariant, parser)

    def test_pdf_requires_real_text_layer_and_is_page_cited_without_ocr(self):
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        reader = (JAVA / "KnowledgeBookReader.java").read_text()
        pdf = (JAVA / "KnowledgePdfText.java").read_text()
        pages = (JAVA / "KnowledgeBookPdfPages.java").read_text()
        gradle = (ROOT / "third_party/markor/app/build.gradle").read_text()
        self.assertIn('implementation \'com.tom-roush:pdfbox-android:2.0.27.0\'', gradle)
        self.assertIn("KnowledgePdfText.initialize(getApplicationContext())", activity)
        self.assertIn('"application/pdf"', activity)
        self.assertIn('"pdf".equals(extension)', reader)
        for invariant in ("PDDocument.load(source, memory)", "document.isEncrypted()",
                          "canExtractContent()", "MAX_SCRATCH_BYTES", "MAX_PAGE_CHARS",
                          "Thread.currentThread().isInterrupted()", "stripper.writeText"):
            self.assertIn(invariant, pdf)
        for invariant in ("MAX_PAGES = 300", "MAX_TOTAL_CHARS = 2_000_000",
                          '"Страница " + page', '"фрагмент"',
                          "PDF has no text layer"):
            self.assertIn(invariant, pages)

    def test_private_quote_transfer_never_puts_plaintext_in_intent(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        vault = (JAVA / "KnowledgePrivateNotesActivity.java").read_text()
        bridge = (JAVA / "KnowledgeBookQuoteTransfer.java").read_text()
        for required in ("store.verify(book)", "KnowledgeNotesMode.isPrivate(this)",
                         "KnowledgeBookQuoteTransfer.stage(",
                         "intent.putExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN, token)"):
            self.assertIn(required, books)
        self.assertNotIn("intent.putExtra(Intent.EXTRA_TEXT", books)
        for required in ("KnowledgeBookQuoteTransfer.consume(token)",
                         "source.removeExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN)",
                         "confirmPendingBookQuote()", "sessionPassword == null",
                         "KnowledgeBookQuoteTransfer.availableName(",
                         "clearPendingBookQuote();", "saveNext(updated)"):
            self.assertIn(required, vault)
        for required in ("markdown.clone()", "UUID.randomUUID()", "queued = null",
                         "EXPIRES_AFTER_MS = 120_000", "Arrays.fill(markdown, (byte) 0)",
                         "cleanup.schedule(() -> cancel(token)"):
            self.assertIn(required, bridge)

    def test_book_annotations_reuse_explicit_private_or_open_note_paths(self):
        activity = (JAVA / "KnowledgeBooksActivity.java").read_text()
        annotation = (JAVA / "KnowledgeBookAnnotation.java").read_text()
        private = (JAVA / "KnowledgePrivateNotesActivity.java").read_text()
        for invariant in ("chooseNoteType(book, part, passageIndex)",
                          "promptAnnotation(book, passage, passageIndex)",
                          "KnowledgeBookAnnotation.validatedText(value)",
                          "KnowledgeBookAnnotation.markdown(title, sha256, passage, index, annotation)",
                          "KnowledgeBookAnnotation.suggestedName(sha256, passage, index)",
                          "KnowledgeNotesMode.isPrivate(this)",
                          "KnowledgeBookQuoteTransfer.stage(",
                          "Intent.ACTION_CREATE_DOCUMENT", "store.verify(book)",
                          "new InputFilter.LengthFilter(",
                          "EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING",
                          "clearAnnotationDraft();", "@Override protected void onStop()"):
            self.assertIn(invariant, activity)
        for invariant in ("MAX_CHARS = 4_000", "MAX_MARKDOWN_BYTES = 96_000",
                          "KnowledgeBookCitation.markdown(",
                          "KnowledgeBookCitation.escape(line)", "## Моя аннотация"):
            self.assertIn(invariant, annotation)
        self.assertIn("подтверждён", activity)
        self.assertIn("Сохранить заметку по книге", private)
        self.assertNotIn("intent.putExtra(Intent.EXTRA_TEXT", activity)

    def test_book_backlinks_are_on_demand_and_private_only_after_unlock(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        private = (JAVA / "KnowledgePrivateNotesActivity.java").read_text()
        links = (JAVA / "KnowledgeBookBacklinks.java").read_text()
        for invariant in ("Заметки и аннотации по этой книге", "showRelatedNotes()",
                          "store.verify(book)", "KnowledgeBookBacklinks.sharedNotebook(",
                          "KnowledgeBookBacklinks.verifiedSharedNote(",
                          "KnowledgeDocumentActivity.open(this, file)",
                          "intent.putExtra(KnowledgeBookBacklinks.EXTRA_BOOK_SHA, sha)"):
            self.assertIn(invariant, books)
        for invariant in ("source.removeExtra(KnowledgeBookBacklinks.EXTRA_BOOK_SHA)",
                          "KnowledgeNotesMode.isPrivate(this)",
                          "sessionPassword == null", "pendingBookSha",
                          "KnowledgeBookBacklinks.privateNotes(snapshot, sha)",
                          "discardResult(snapshot)", "clearNotes();",
                          "relatedDialog.dismiss()"):
            self.assertIn(invariant, private)
        for invariant in ("MAX_SHARED_NOTES = 20_000", "MAX_SHARED_BYTES",
                          "MAX_LINK_CANDIDATES_PER_NOTE", "getCanonicalFile()",
                          "KnowledgeBookNoteLink.parseAt(", "CodingErrorAction.REPORT",
                          "Arrays.fill(content, (byte) 0)", "PAGE_SIZE = 40",
                          "readMatchingNote(note, sha, uri)", "Scan cancelled"):
            self.assertIn(invariant, links)
        self.assertIn("verifiedSharedNote(directory, relative, sha, null)", links)
        self.assertIn("uri.equals(candidate.uri)", links)
        self.assertNotIn("SharedPreferences", links)
        self.assertNotIn("Intent.EXTRA_TEXT", books)

    def test_decision_draft_from_book_never_auto_commits_authoritative_knowledge(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        draft = (JAVA / "KnowledgeBookDecisionDraft.java").read_text()
        for invariant in ("Черновик утверждения для проверки в DPKS",
                          "promptDecisionDraft(book, passage, passageIndex)",
                          "KnowledgeBookDecisionDraft.validatedClaim(userClaim)",
                          "KnowledgeBookDecisionDraft.validatedChecks(userChecks)",
                          "KnowledgeBookDecisionDraft.markdown(title, sha256, passage,",
                          "KnowledgeBookDecisionDraft.suggestedName(sha256, passage, index)",
                          "sendCitationToPrivate(book, passage,", "Intent.ACTION_CREATE_DOCUMENT",
                          "clearAnnotationDraft();", "@Override protected void onStop()"):
            self.assertIn(invariant, books)
        for invariant in ("MAX_CLAIM_CHARS = 1_500", "MAX_CHECKS_CHARS = 2_000",
                          "MAX_MARKDOWN_BYTES = 96_000", "KnowledgeBookCitation.markdown(",
                          "KnowledgeBookCitation.escape(line)",
                          "черновик; не принято и не доказано", "вне журнала решений"):
            self.assertIn(invariant, draft)
        self.assertNotIn("KnowledgePythonBridge", draft)
        self.assertNotIn("KnowledgePythonBridge.confirm", books)

    def test_book_generated_notes_are_reverified_at_each_manual_journal_boundary(self):
        guard = (JAVA / "KnowledgeBookReviewGuard.java").read_text()
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        for boundary in ("inspectWithCore", "previewFragment",
                         "previewManualInterpretation", "recordDecision"):
            fragment = hub[hub.index("private void " + boundary + "("):]
            self.assertIn("KnowledgeBookReviewGuard.verifyForReview(this, relativePath,",
                          fragment[:4500], boundary)
        for invariant in ("store.verify(book)",
                          "KnowledgeBookNoteLink.findGeneratedCitation(markdown)",
                          "KnowledgeBookNoteLink.findVerifiedPassage(",
                          "KnowledgeBookCitation.markdown(book.title,",
                          "markdown.startsWith(literalQuote)",
                          "KnowledgePdfText.initialize(context.getApplicationContext())",
                          "SourceVerificationException", 'filename.startsWith("book-review-")'):
            self.assertIn(invariant, guard)
        self.assertNotIn("KnowledgePythonBridge", guard)
        self.assertNotIn("KnowledgeBookNoteLink.findFirst(markdown)", guard)
        self.assertNotIn("SharedPreferences", guard)
        self.assertIn("R.string.knowledge_book_source_unverified", hub)

    def test_new_canonical_citations_use_verified_v2_while_old_notes_stay_v1(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        citation = (JAVA / "KnowledgeBookCitation.java").read_text()
        guard = (JAVA / "KnowledgeBookReviewGuard.java").read_text()
        self.assertIn('KnowledgeBookCitation.verifiedIndex(', books)
        self.assertIn('KnowledgeBookReader.extract(book.file, book.extension), passage, hint)', books)
        self.assertIn('return verifiedNote(book, passage, passageIndex, annotation, userClaim, checks)', books)
        self.assertIn('KnowledgeBookNoteLink.findVerifiedPassage(', citation)
        self.assertIn('return markdown(bookTitle, sha256, quote, -1)', citation)
        self.assertIn('KnowledgeBookNoteLink.create(sha256, quote, passageIndex)', citation)
        self.assertIn('reference.originalSha256, passage, reference.passageIndex', guard)
        self.assertIn('"-i" + passageIndex + ".md"', citation)

    def test_book_source_guard_also_covers_batch_acceptance_and_provenance_journals(self):
        hub = (JAVA / "KnowledgeHubActivity.java").read_text()
        assessment = (JAVA / "KnowledgeSourceAssessmentDialog.java").read_text()
        lineage = (JAVA / "KnowledgeSourceReviewDialog.java").read_text()
        self.assertIn("void verifyBookSourceInNotebook(final File expectedNotebook,", hub)
        self.assertIn("notebook.getCanonicalFile().equals(expectedNotebook.getCanonicalFile())", hub)
        self.assertIn("KnowledgeBookReviewGuard.verifyForReview(this, relativePath, readSelectedNote(relativePath))", hub)
        for boundary, end in (("previewReviewedBatch", "KnowledgePythonBridge.previewReviewedBatch"),
                              ("commitReviewedBatch", "KnowledgePythonBridge.acceptReviewedBatch")):
            start = hub.index("private void " + boundary + "(")
            location = hub.index(end, start)
            excerpt = hub[start:location]
            self.assertIn("KnowledgeBookReviewGuard.verifyForReview(this, path, markdown)", excerpt)
            self.assertIn("readSelectedNote(path)", excerpt)
            self.assertLess(excerpt.index("readSelectedNote(path)"),
                            excerpt.index("KnowledgeBookReviewGuard.verifyForReview(this, path, markdown)"))
            self.assertIn("scanGeneration.get() != scan", excerpt)
        self.assertIn("commitReviewedBatch(selections, preview, scan)", hub)
        self.assertIn('item.put("role", selected.getString("role"))', hub)
        self.assertIn('item.put("confidence", selected.getString("confidence"))', hub)
        self.assertNotIn("KnowledgePythonBridge.acceptClaimBatch(", hub)
        for content, expected_count, first_bridge, confirm_bridge in (
                (assessment, 2, "KnowledgePythonBridge.previewSourceAssessment",
                 "KnowledgePythonBridge.confirmSourceAssessment"),
                (lineage, 4, "KnowledgePythonBridge.previewSourceLink",
                 "KnowledgePythonBridge.confirmSourceLink")):
            self.assertEqual(content.count("activity.verifyBookSourceInNotebook(notebook,"),
                             expected_count)
            self.assertLess(content.index("activity.verifyBookSourceInNotebook(notebook,"),
                            content.index(first_bridge))
            prior_to_confirm = content[:content.index(confirm_bridge)]
            self.assertEqual(prior_to_confirm.count("activity.verifyBookSourceInNotebook(notebook,"),
                             expected_count)
            self.assertIn("knowledge_book_source_unverified", content)

    def test_bidirectional_links_verify_imported_book_and_quoted_passage(self):
        manifest = (ROOT / "third_party/markor/app/src/main/AndroidManifest.xml").read_text()
        gateway = (JAVA / "KnowledgeBookLinkActivity.java").read_text()
        links = (JAVA / "KnowledgeBookNoteLink.java").read_text()
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        private = (JAVA / "KnowledgePrivateNotesActivity.java").read_text()
        citation = (JAVA / "KnowledgeBookCitation.java").read_text()
        self.assertIn('android:name=".knowledge.KnowledgeBookLinkActivity"', manifest)
        self.assertIn('android:enabled="@bool/knowledge_dpks_launcher_enabled"', manifest)
        self.assertIn('android:scheme="dpksbook" android:host="source"', manifest)
        gateway_manifest = manifest[manifest.index('android:name=".knowledge.KnowledgeBookLinkActivity"'):]
        self.assertNotIn('android:noHistory="true"', gateway_manifest.split('</activity>', 1)[0])
        self.assertIn('AppLockManager.isDpks(this)', gateway)
        self.assertIn('isAppAccessLocked()', gateway)
        self.assertIn('onAppUnlocked()', gateway)
        self.assertIn('KnowledgeBookNoteLink.parse(intent.getDataString())', gateway)
        self.assertIn('KnowledgeBookNoteLink.create(sha256, quote)', citation)
        self.assertIn('store.verify(book)', books)
        self.assertIn('KnowledgeBookNoteLink.findVerifiedPassage(text, reference)', books)
        self.assertIn('sourceIntent.removeExtra(KnowledgeBookNoteLink.EXTRA_URI)', books)
        self.assertIn('KnowledgeBookNoteLink.findFirst(editor.getText().toString())', private)
        self.assertIn('intent.putExtra(KnowledgeBookNoteLink.EXTRA_URI, link.uri)', private)
        self.assertIn('Length-prefixed fields', links)

    def test_book_resume_is_only_a_private_content_addressed_last_opened_fragment(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        position = (JAVA / "KnowledgeBookReadingPosition.java").read_text()
        migration = (JAVA / "KnowledgeMigrationPackage.java").read_text()
        self.assertIn('PROGRESS_PREFERENCES = "dpks-book-reading-position-v1"', books)
        self.assertIn('getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE)', books)
        self.assertIn('rememberOpenedPassage(book, part)', books)
        self.assertIn('resumeReading()', books)
        self.assertIn('resumeButton.setEnabled(passage != null)', books)
        self.assertIn('.edit().remove(key).apply()', books)
        self.assertIn('last_opened_', position)
        self.assertIn('[0-9a-f]{64}', position)
        self.assertIn('bookFileName.substring(0, 64).equals(sourceSha256)', position)
        self.assertIn('KnowledgeBookNoteLink.findVerifiedPassage(text, reference)', books)
        self.assertIn('KnowledgeBookReadingPosition.matchesSource(', books)
        self.assertIn('passage, index);', books)
        self.assertNotIn('book.title', position)
        self.assertNotIn('part.text', position)
        self.assertIn('prefs.encrypted.dpksn', migration)

    def test_bookmarks_are_bounded_explicit_private_and_revalidated(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        bookmarks = (JAVA / "KnowledgeBookBookmarks.java").read_text()
        self.assertIn('MAX_BOOKMARKS = 32', bookmarks)
        self.assertIn('KnowledgeBookReadingPosition.matchesSource(', bookmarks)
        self.assertIn('KnowledgeBookNoteLink.create(', bookmarks)
        self.assertIn('KnowledgeBookBookmarks.toggle(book.file.getName(), text,', books)
        self.assertIn('KnowledgeBookNoteLink.findVerifiedPassage(text, parsed)', bookmarks)
        self.assertIn('duplicates.contains(uri)', bookmarks)
        self.assertIn('reference(bookFileName, text.passages.get(index), index)', bookmarks)
        self.assertIn('Thread.currentThread().isInterrupted()', bookmarks)
        self.assertIn('Set<String> validReferences', bookmarks)
        self.assertNotIn('passage.text +', bookmarks)
        self.assertNotIn('book.title', bookmarks)
        for snippet in ('setOnItemLongClickListener', 'toggleBookmark(selected, results.get(position))',
                        'store.verify(book)', 'KnowledgeBookBookmarks.resolve(',
                        'getSharedPreferences(KnowledgeBookBookmarks.PREFERENCES,',
                        'confirmCleanStaleBookmarks(book, checked)',
                        '.edit().remove(bookmarksKey).apply()'):
            self.assertIn(snippet, books)

    def test_collection_bookmarks_are_manual_indexed_and_freshly_verified(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        bookmarks = (JAVA / "KnowledgeBookBookmarks.java").read_text()
        self.assertIn('collectionList.setOnItemLongClickListener(', books)
        self.assertIn('toggleCollectionBookmark(hit.book, hit.sha256, hit.passage, hit.passageIndex)',
                      books)
        self.assertIn('KnowledgeBookReader.extract(\n                    book.file, book.extension)', books)
        self.assertIn('KnowledgeBookBookmarks.toggleVerified(book.file.getName(), checked,', books)
        self.assertIn('collectionResults.getVisibility() != View.VISIBLE', books)
        self.assertIn('putStringSet(key, new HashSet<>(changed.references))', books)
        self.assertIn('Удерживайте результат, чтобы добавить или удалить закладку.', books)
        self.assertIn('KnowledgeBookNoteLink.parse(expectedIndexedReference)', bookmarks)
        self.assertIn('reference.passageIndex < 0', bookmarks)
        self.assertIn('KnowledgeBookNoteLink.findVerifiedPassage(reextracted, reference)', bookmarks)
        self.assertIn('toggle(bookFileName, reextracted, saved, reference.passageIndex)', bookmarks)
        self.assertIn('public final List<Integer> passageIndices;', bookmarks)
        self.assertIn('checked.passageIndices.get(index)', books)
        self.assertIn('· позиция ', books)

    def test_book_v2_read_checkpoint_keeps_manual_consent_and_legacy_validation(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        checkpoint = (JAVA / "KnowledgeBookReadThrough.java").read_text()
        self.assertIn('final String saved = "v2:"', checkpoint)
        self.assertIn('final boolean indexed = "v2".equals(fields[0])', checkpoint)
        self.assertIn('parsed.passageIndex != ordinal - 1', checkpoint)
        self.assertIn('prefixFingerprint(text, ordinal)', checkpoint)
        self.assertIn('if (!indexed)', checkpoint)
        self.assertIn('setPositiveButton("Отметить"', books)
        self.assertIn('KnowledgeBookReadThrough.checkpoint(', books)

    def test_bibliography_is_source_verified_local_and_cannot_promote_file_claims_to_facts(self):
        books = (JAVA / "KnowledgeBooksActivity.java").read_text()
        metadata = (JAVA / "KnowledgeBookMetadata.java").read_text()
        parser = (JAVA / "KnowledgeBookText.java").read_text()
        self.assertIn('addAction(menu, "Библиографическая карточка", this::showBibliography)', books)
        self.assertIn('store.verify(book)', books)
        self.assertIn('KnowledgeBookMetadata.read(book.file, book.extension)', books)
        self.assertIn('не принимает как ', books)
        self.assertIn('KnowledgeBookText.parseXml(', metadata)
        self.assertIn('KnowledgeBookText.safeZip(', metadata)
        self.assertIn('MAX_VALUE_CHARS = 240', metadata)
        self.assertIn('path.size() >= 16', metadata)
        self.assertIn('Thread.currentThread().isInterrupted()', parser)
        # The XHTML XML namespace is a URI identifier, not a network request.
        self.assertNotIn('openConnection(', metadata)
        self.assertNotIn('HttpURLConnection', metadata)
        self.assertNotIn('HttpsURLConnection', metadata)

    def test_xhtml_bibliography_uses_bounded_self_declared_head_fields(self):
        metadata = (JAVA / "KnowledgeBookMetadata.java").read_text()
        self.assertIn('if ("xhtml".equals(extension))', metadata)
        self.assertIn('new XhtmlMetadataHandler()', metadata)
        self.assertIn('XHTML_NAMESPACE.equals(uri)', metadata)
        self.assertIn('"head".equals(element)', metadata)
        self.assertIn('"author".equalsIgnoreCase(attrs.getValue("name"))', metadata)
        self.assertIn('Duplicate XHTML title', metadata)
        self.assertIn('Conflicting XHTML languages', metadata)
        self.assertIn('XHTML body missing', metadata)
        self.assertIn('MetadataHandler.safeText(', metadata)

    def test_pdf_bibliography_reuses_bounded_private_pdf_parser(self):
        pdf = (JAVA / "KnowledgePdfText.java").read_text()
        metadata = (JAVA / "KnowledgeBookMetadata.java").read_text()
        self.assertIn('if ("pdf".equals(extension)) return KnowledgePdfText.readMetadata(source)', metadata)
        for invariant in ("PDDocument.load(source, memory)", "MAX_SCRATCH_BYTES",
                          "document.isEncrypted()", "canExtractContent()",
                          "KnowledgeBookPdfPages.MAX_PAGES", "Thread.currentThread().isInterrupted()",
                          "PDDocumentInformation", "getCreationDate()", "getLanguage()",
                          "KnowledgeBookMetadata.cleanEmbeddedField("):
            self.assertIn(invariant, pdf)
        self.assertNotIn("getProducer()", pdf)
        self.assertNotIn("getCreator()", pdf)
        self.assertIn("MAX_VALUE_CHARS", metadata)

if __name__ == "__main__":
    unittest.main()
