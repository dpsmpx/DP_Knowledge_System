/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class KnowledgeBookLibraryQuestionWorksheetTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void exportsOnlyTwoChosenBooksAndLeavesAnalysisForUser() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("worksheet"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия и свет.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия передаётся.");
        final KnowledgeBookStore.Book c = imported(store, "C.md", "# C\nЭнергия хранится.");
        final List<KnowledgeBookStore.Book> all = Arrays.asList(c, a, b);
        final List<String> chosen = Arrays.asList(b.file.getName(), c.file.getName());
        final String markdown = KnowledgeBookLibraryQuestionWorksheet.markdown(store, all,
                "Как энергия передаётся?", chosen);
        assertTrue(markdown.contains("**Выбрано книг:** 2"));
        assertTrue(markdown.contains("## Источник 1: B.md"));
        assertTrue(markdown.contains("## Источник 2: C.md"));
        assertFalse(markdown.contains("## Источник 3:"));
        assertFalse(markdown.contains("## Источник 1: A.md"));
        assertTrue(markdown.contains("Энергия передаётся"));
        assertTrue(markdown.contains("**Расхождения и противоречия:** _заполнить вручную_"));
        assertFalse(markdown.contains("**Ответ ИИ:**"));
        final KnowledgeBookLibraryQuestionEvidence.Summary summary =
                KnowledgeBookLibraryQuestionEvidence.find(store, all,
                        "Как энергия передаётся?");
        for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : summary.hits) {
            if (chosen.contains(hit.book.file.getName())) {
                assertTrue(markdown.contains(KnowledgeBookNoteLink.create(
                        hit.sha256, hit.passage, hit.passageIndex) + ")"));
            } else {
                assertFalse(markdown.contains(KnowledgeBookNoteLink.create(
                        hit.sha256, hit.passage, hit.passageIndex) + ")"));
            }
        }
    }

    @Test public void duplicateMissingAndStaleSelectionsFailClosed() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("invalid"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия передаётся.");
        final List<KnowledgeBookStore.Book> all = Arrays.asList(a, b);
        reject(store, all, "энергия", Collections.singletonList(a.file.getName()));
        reject(store, all, "энергия", Arrays.asList(a.file.getName(), a.file.getName()));
        reject(store, all, "энергия", Arrays.asList(a.file.getName(), "bad.md"));
        reject(store, all, "что это такое?", Arrays.asList(a.file.getName(), b.file.getName()));
        try (FileOutputStream output = new FileOutputStream(a.file, true)) {
            output.write("tampered".getBytes(StandardCharsets.UTF_8));
        }
        // Even though two selected names are valid, a changed original aborts the whole sheet.
        reject(store, all, "энергия", Arrays.asList(a.file.getName(), b.file.getName()));
    }

    @Test public void filenameIsDeterministicOrderIndependentAndDoesNotLeakQuestion()
            throws Exception {
        final String a = "a".repeat(64) + ".md";
        final String b = "b".repeat(64) + ".epub";
        final String c = "c".repeat(64) + ".pdf";
        final String one = KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия атома?", Arrays.asList(a, b));
        assertTrue(one.matches("book-question-library-[0-9a-f]{16}\\.md"));
        assertEquals(one, KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия атома?", Arrays.asList(b, a)));
        assertNotEquals(one, KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия атома?", Arrays.asList(a, c)));
        assertNotEquals(one, KnowledgeBookLibraryQuestionWorksheet.suggestedName(
                "Энергия молекул?", Arrays.asList(a, b)));
        assertFalse(one.contains("Энергия"));
        assertFalse(one.contains("aaaaaaaa"));
        try {
            KnowledgeBookLibraryQuestionWorksheet.suggestedName("Энергия?",
                    Arrays.asList(a, a));
            fail("Duplicate book name accepted");
        } catch (IOException expected) { /* No collision from repeated selection. */ }
    }

    @Test public void damagedUnselectedBookAlsoBlocksCompleteResearchSheet() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("all-verified"));
        final KnowledgeBookStore.Book notChosen = imported(store, "A.md", "# A\nЭнергия.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия и свет.");
        final KnowledgeBookStore.Book c = imported(store, "C.md", "# C\nЭнергия и тепло.");
        try (FileOutputStream output = new FileOutputStream(notChosen.file, true)) {
            output.write("tampered".getBytes(StandardCharsets.UTF_8));
        }
        reject(store, Arrays.asList(notChosen, b, c), "энергия",
                Arrays.asList(b.file.getName(), c.file.getName()));
    }

    @Test public void lateMutationOfUnselectedBookRejectsFinalAudit() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("late-audit"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия первая.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия вторая.");
        final KnowledgeBookStore.Book c = imported(store, "C.md", "# C\nЭнергия третья.");
        final long initialLength = a.file.length();
        final List<KnowledgeBookStore.Book> all = Arrays.asList(a, b, c);
        final KnowledgeBookLibraryQuestionEvidence.Summary scanned =
                KnowledgeBookLibraryQuestionEvidence.find(store, all, "энергия");
        assertEquals(3, scanned.bookCounts.size());
        // Simulate the remaining expensive work for two selected books *after*
        // the collection snapshot. A is not referenced during those rereads.
        for (final KnowledgeBookStore.Book chosen : Arrays.asList(b, c)) {
            store.verify(chosen);
            assertFalse(KnowledgeBookQuestionEvidence.find(
                    KnowledgeBookReader.extract(chosen.file, chosen.extension),
                    "энергия").hits.isEmpty());
            store.verify(chosen);
        }
        try (FileOutputStream stream = new FileOutputStream(a.file, true)) {
            stream.write("late corruption".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue("Mutation must actually happen after initial scanning",
                a.file.length() > initialLength);
        try {
            KnowledgeBookLibraryQuestionWorksheet.verifyAllScannedBooks(store, scanned);
            fail("Late corruption of an unselected source escaped the final audit");
        } catch (IOException expected) { /* An incomplete view or export must not escape. */ }
    }

    @Test public void literalCoverageIsPerChosenTopExcerptNotPerBookOrWordStem()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("coverage"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия светит.\n\nАтомов много.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nАтома структура.\n\nСвета нет.");
        final KnowledgeBookStore.Book c = imported(store, "C.md", "# C\nЭнергии атома нет.");
        final String question = "Как энергия атома квантовая?";
        final String result = KnowledgeBookLibraryQuestionWorksheet.markdown(store,
                Arrays.asList(b, a, c), question,
                Arrays.asList(a.file.getName(), b.file.getName()));
        assertTrue(result.contains("| Слово вопроса | Источник 1 | Источник 2 | "
                + "Фрагментов с совпадением |"));
        assertTrue(result.contains("| энергия | Да | — | 1/2 |"));
        assertTrue(result.contains("| атома | — | Да | 1/2 |"));
        assertTrue(result.contains("| квантовая | — | — | 0/2 |"));
        assertTrue(result.contains("**Есть хотя бы в одной выбранной выдержке:** 2/3 слов."));
        assertTrue(result.contains("**Не найдены ни в одной выбранной выдержке:** квантовая."));
        assertTrue(result.contains("отсутствие **в этом фрагменте**, не в книге целиком"));
        assertFalse(result.contains("## Источник 3: C.md"));
    }

    @Test public void literalCoverageHandlesFiveBooksAndFullCoverage() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("coverage-five"));
        final List<KnowledgeBookStore.Book> books = new ArrayList<>();
        final List<String> chosen = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            final KnowledgeBookStore.Book book = imported(store, "B" + i + ".md",
                    "# B" + i + "\nЭнергия и атома.");
            books.add(book);
            chosen.add(book.file.getName());
        }
        final String result = KnowledgeBookLibraryQuestionWorksheet.markdown(store, books,
                "энергия атома", chosen);
        assertTrue(result.contains("| энергия | Да | Да | Да | Да | Да | 5/5 |"));
        assertTrue(result.contains("| атома | Да | Да | Да | Да | Да | 5/5 |"));
        assertTrue(result.contains("**Есть хотя бы в одной выбранной выдержке:** 2/2 слов."));
        assertTrue(result.contains("**Не найдены ни в одной выбранной выдержке:** —."));
    }

    @Test public void canManuallyChooseSecondRankedPassageWithExactVerifiedLink()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("alternatives"));
        final KnowledgeBookStore.Book a = imported(store, "A.md",
                "# A\nЭнергия в первом фрагменте.\nЭнергия во втором фрагменте.\nЭнергия в третьем.");
        final KnowledgeBookStore.Book b = imported(store, "B.md",
                "# B\nЭнергия в книге Б.");
        final List<KnowledgeBookStore.Book> all = Arrays.asList(b, a);
        final String question = "энергия";
        final List<String> chosen = Arrays.asList(a.file.getName(), b.file.getName());
        final List<KnowledgeBookLibraryQuestionWorksheet.BookOptions> options =
                KnowledgeBookLibraryQuestionWorksheet.alternatives(store, all, question, chosen);
        assertEquals(2, options.size());
        assertEquals(a.file.getName(), options.get(0).bookName);
        assertEquals(3, options.get(0).excerpts.size());
        assertTrue(options.get(0).excerpts.get(1).contains("втором фрагменте"));
        assertEquals(1, options.get(1).excerpts.size());

        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> picks = Arrays.asList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 1),
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0));
        final String result = KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(
                store, all, question, picks);
        assertTrue(result.contains("Энергия во втором фрагменте"));
        assertFalse(result.contains("**Дословное превью (не полная цитата):**\n\n> Энергия в первом"));
        assertTrue(result.contains("**Выбранный результат по рейтингу книги:** №2 из 3"));
        final KnowledgeBookQuestionEvidence.Summary local = KnowledgeBookQuestionEvidence.find(
                KnowledgeBookReader.extract(a.file, a.extension), question);
        assertTrue(result.contains(KnowledgeBookNoteLink.create(
                a.file.getName().substring(0, 64), local.hits.get(1).passage,
                local.hits.get(1).passageIndex) + ")"));
        assertFalse(result.contains(KnowledgeBookNoteLink.create(
                a.file.getName().substring(0, 64), local.hits.get(0).passage,
                local.hits.get(0).passageIndex) + ")"));
    }

    @Test public void choicesRejectInvalidRankDuplicatesAndTamperedUnselectedBook()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("invalid-ranks"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия одна.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия другая.");
        final KnowledgeBookStore.Book c = imported(store, "C.md", "# C\nЭнергия третья.");
        final List<KnowledgeBookStore.Book> all = Arrays.asList(a, b, c);
        final KnowledgeBookLibraryQuestionWorksheet.PassageChoice first =
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 0);
        for (final int invalid : new int[]{-1, 5, 99, 1}) {
            rejectChoices(store, all, "энергия", Arrays.asList(first,
                    new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(
                            b.file.getName(), invalid)));
        }
        rejectChoices(store, all, "энергия", Arrays.asList(first, first));
        rejectChoices(store, all, "энергия", Arrays.asList(first,
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice("bad.md", 0)));
        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> chosen = Arrays.asList(
                first, new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0));
        final List<KnowledgeBookLibraryQuestionWorksheet.BookOptions> initial =
                KnowledgeBookLibraryQuestionWorksheet.alternatives(store, all, "энергия",
                        Arrays.asList(a.file.getName(), b.file.getName()));
        assertEquals(2, initial.size());
        try (FileOutputStream output = new FileOutputStream(c.file, true)) {
            output.write("tampered".getBytes(StandardCharsets.UTF_8));
        }
        rejectChoices(store, all, "энергия", chosen);
        try {
            KnowledgeBookLibraryQuestionWorksheet.alternatives(store, all, "энергия",
                    Arrays.asList(a.file.getName(), b.file.getName()));
            fail("Tampered unselected book returned alternative excerpts");
        } catch (IOException expected) { /* Fail all or nothing. */ }
    }

    @Test public void alternativesAreBoundedAndFilenameIncludesChosenRanks() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("five-alternatives"));
        final KnowledgeBookStore.Book a = imported(store, "A.md",
                "# A\nЭнергия 1.\nЭнергия 2.\nЭнергия 3.\nЭнергия 4.\nЭнергия 5.\nЭнергия 6.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия Б.");
        final List<String> names = Arrays.asList(a.file.getName(), b.file.getName());
        final List<KnowledgeBookLibraryQuestionWorksheet.BookOptions> offered =
                KnowledgeBookLibraryQuestionWorksheet.alternatives(store,
                        Arrays.asList(a, b), "энергия", names);
        assertEquals(5, offered.get(0).excerpts.size());
        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> original = Arrays.asList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 0),
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0));
        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> changed = Arrays.asList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0),
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 4));
        final String first = KnowledgeBookLibraryQuestionWorksheet.suggestedNameWithChoices(
                "энергия", original);
        final String other = KnowledgeBookLibraryQuestionWorksheet.suggestedNameWithChoices(
                "энергия", changed);
        assertNotEquals(first, other);
        assertEquals(other, KnowledgeBookLibraryQuestionWorksheet.suggestedNameWithChoices(
                "энергия", Arrays.asList(changed.get(1), changed.get(0))));
        assertTrue(other.matches("book-question-library-[0-9a-f]{16}\\.md"));
        assertFalse(other.contains("Энергия"));
        assertTrue(KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(
                store, Arrays.asList(a, b), "энергия", changed).contains("Энергия 5."));
    }

    @Test public void guidedSelectionShowsOnlyNewExactWordsFromEarlierExcerpts()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("guided-choice"));
        final KnowledgeBookStore.Book a = imported(store, "A.md",
                "# A\nЭнергия движется.\nАтома строение.");
        final KnowledgeBookStore.Book b = imported(store, "B.md",
                "# B\nЭнергия сохраняется.\nАтома деление.");
        final List<KnowledgeBookLibraryQuestionWorksheet.BookOptions> options =
                KnowledgeBookLibraryQuestionWorksheet.alternatives(store, Arrays.asList(a, b),
                        "Как энергия атома?", Arrays.asList(a.file.getName(), b.file.getName()));
        final KnowledgeBookLibraryQuestionWorksheet.SelectionGuide first =
                KnowledgeBookLibraryQuestionWorksheet.selectionGuide(options, 0,
                        Collections.emptyList());
        assertTrue(first.status.contains("0/2 точных слов"));
        assertTrue(first.status.contains("энергия, атома"));
        assertTrue(first.labels.get(0).contains("Новых слов к выбранным: 1 · энергия"));
        assertTrue(first.labels.get(1).contains("Новых слов к выбранным: 1 · атома"));

        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> chosen =
                Collections.singletonList(new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(
                        a.file.getName(), 0));
        final KnowledgeBookLibraryQuestionWorksheet.SelectionGuide next =
                KnowledgeBookLibraryQuestionWorksheet.selectionGuide(options, 1, chosen);
        assertTrue(next.status.contains("1/2 точных слов"));
        assertTrue(next.status.contains("Пока не найдены: атома"));
        assertTrue(next.labels.get(0).contains("Новых слов к выбранным: 0 · —"));
        assertTrue(next.labels.get(1).contains("Новых слов к выбранным: 1 · атома"));
        assertTrue(next.labels.get(1).contains("Атома деление"));

        // Selecting a different earlier excerpt changes the guide, never the book ranking.
        final KnowledgeBookLibraryQuestionWorksheet.SelectionGuide changed =
                KnowledgeBookLibraryQuestionWorksheet.selectionGuide(options, 1,
                        Collections.singletonList(
                                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(
                                        a.file.getName(), 1)));
        assertTrue(changed.status.contains("Пока не найдены: энергия"));
        assertTrue(changed.labels.get(0).contains("Новых слов к выбранным: 1 · энергия"));
        assertEquals(2, options.get(1).excerpts.size());
        assertFalse(next.status.contains("понимание подтверждено"));
    }

    @Test public void extractedBookTermMatrixDistinguishesUnchosenPassagesAndWordForms()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("whole-extracted"));
        final KnowledgeBookStore.Book a = imported(store, "A.md",
                "# A\nЭнергия движется.\nАтома строение.");
        final KnowledgeBookStore.Book b = imported(store, "B.md",
                "# B\nЭнергия хранится.\nСтроение атомов отличается.");
        final List<KnowledgeBookStore.Book> all = Arrays.asList(b, a);
        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> choices = Arrays.asList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 0),
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0));
        final String result = KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(
                store, all, "энергия атома", choices);
        final String[] sections = result.split(
                "## Буквальные слова во всём извлечённом тексте выбранных книг", -1);
        assertEquals(2, sections.length);
        assertTrue(sections[0].contains("| атома | — | — | 0/2 |"));
        assertTrue(sections[1].contains("| атома | Да | — | 1/2 |"));
        assertTrue(sections[1].contains("- Источник 1: атома"));
        assertTrue(sections[1].contains("- Источник 2: —"));
        assertTrue(sections[1].contains("сканы и неподдержанные элементы не анализируются"));
        assertTrue(sections[1].contains("не доказывает отсутствия понятия"));
        assertFalse(sections[1].contains("| атомов |"));

        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> switched = Arrays.asList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 1),
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0));
        final String changed = KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(
                store, all, "энергия атома", switched);
        assertTrue(changed.contains("| атома | Да | — | 1/2 |"));
        assertTrue(changed.contains("- Источник 1: энергия"));
        assertFalse(changed.contains("**Ответ ИИ:**"));
    }

    @Test public void identicalChosenExcerptsWarnWithoutClaimingIndependentEvidence()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("repeat-excerpt"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия внутри.");
        final KnowledgeBookStore.Book b = imported(store, "B.md",
                "# B\nЭнергия другая.\nЭнергия внутри.");
        final List<KnowledgeBookStore.Book> books = Arrays.asList(a, b);
        final String defaultSheet = KnowledgeBookLibraryQuestionWorksheet.markdown(store,
                books, "энергия", Arrays.asList(a.file.getName(), b.file.getName()));
        assertTrue(defaultSheet.contains("## Дословные повторы выбранных выдержек"));
        assertTrue(defaultSheet.contains("**Посимвольных повторов:** нет."));

        final String repeatedSheet = KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(
                store, books, "энергия", Arrays.asList(
                        new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 0),
                        new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 1)));
        assertTrue(repeatedSheet.contains("Источники 1 и 2: полностью одинаковая выбранная выдержка"));
        assertTrue(repeatedSheet.contains("разные тексты также не доказывают независимость"));
        assertFalse(repeatedSheet.contains("**Посимвольных повторов:** нет."));
        assertTrue(repeatedSheet.contains("**Представлено в листе:** по одному вручную выбранному"));
    }

    @Test public void nextReadingOffersOneVerifiedLinkWithoutPromotingAnotherCitation()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("next-reading"));
        final KnowledgeBookStore.Book a = imported(store, "A.md",
                "# A\nЭнергия исходная.\nАтома один.\nАтома квант.");
        final KnowledgeBookStore.Book b = imported(store, "B.md",
                "# B\nЭнергия другая.");
        final String question = "энергия атома квант";
        final KnowledgeBookQuestionEvidence.Summary local = KnowledgeBookQuestionEvidence.find(
                KnowledgeBookReader.extract(a.file, a.extension), question);
        assertEquals(3, local.hits.size());
        assertEquals(2, local.hits.get(0).matchedTerms);
        assertEquals(1, local.hits.get(1).matchedTerms);
        final String chosenLink = KnowledgeBookNoteLink.create(
                a.file.getName().substring(0, 64), local.hits.get(1).passage,
                local.hits.get(1).passageIndex);
        final String suggestedLink = KnowledgeBookNoteLink.create(
                a.file.getName().substring(0, 64), local.hits.get(0).passage,
                local.hits.get(0).passageIndex);
        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> picks = Arrays.asList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 1),
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0));
        final String result = KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(
                store, Arrays.asList(b, a), question, picks);
        final String reading = result.substring(result.indexOf("**Где продолжить чтение"),
                result.indexOf("Здесь перечислены только дополнительные"));
        assertTrue(reading.contains("- Источник 1: атома, квант"));
        assertTrue(reading.contains("(в нём: атома, квант)"));
        assertTrue(reading.contains("[Проверить другой фрагмент в DPKS](" + suggestedLink + ")"));
        assertTrue(reading.contains("- Источник 2: —"));
        assertEquals(1, reading.split("Проверить другой фрагмент", -1).length - 1);
        assertTrue(result.contains("**Выбранный результат по рейтингу книги:** №2 из 3"));
        assertTrue(result.contains("[Открыть полный фрагмент и проверить книгу в DPKS]("
                + chosenLink + ")"));
        assertTrue(result.contains("не добавленная основная цитата"));
        assertFalse(reading.contains("Атома квант.")); // No extra quote text in plain Markdown.
    }

    @Test public void nextReadingBreaksEqualCoverageTiesByOriginalPassageOrder()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("next-tie"));
        final KnowledgeBookStore.Book a = imported(store, "A.md",
                "# A\nЭнергия тут.\nАтома раньше.\nАтома позже.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия ещё.");
        final KnowledgeBookQuestionEvidence.Summary local = KnowledgeBookQuestionEvidence.find(
                KnowledgeBookReader.extract(a.file, a.extension), "энергия атома");
        assertEquals(3, local.hits.size());
        final String earlier = KnowledgeBookNoteLink.create(
                a.file.getName().substring(0, 64), local.hits.get(1).passage,
                local.hits.get(1).passageIndex);
        final String later = KnowledgeBookNoteLink.create(
                a.file.getName().substring(0, 64), local.hits.get(2).passage,
                local.hits.get(2).passageIndex);
        final String result = KnowledgeBookLibraryQuestionWorksheet.markdown(store,
                Arrays.asList(a, b), "энергия атома",
                Arrays.asList(a.file.getName(), b.file.getName()));
        final String reading = result.substring(result.indexOf("**Где продолжить чтение"),
                result.indexOf("Здесь перечислены только дополнительные"));
        assertTrue(reading.contains(earlier + ")"));
        assertFalse(reading.contains(later + ")"));
        assertEquals(1, reading.split("Проверить другой фрагмент", -1).length - 1);
    }

    @Test public void guideRejectsMismatchedStageOrStalePriorSelections() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("guide-stale"));
        final KnowledgeBookStore.Book a = imported(store, "A.md", "# A\nЭнергия.");
        final KnowledgeBookStore.Book b = imported(store, "B.md", "# B\nЭнергия.");
        final List<KnowledgeBookLibraryQuestionWorksheet.BookOptions> options =
                KnowledgeBookLibraryQuestionWorksheet.alternatives(store, Arrays.asList(a, b),
                        "энергия", Arrays.asList(a.file.getName(), b.file.getName()));
        rejectGuide(options, -1, Collections.emptyList());
        rejectGuide(options, 2, Collections.emptyList());
        rejectGuide(options, 1, Collections.emptyList());
        rejectGuide(options, 0, Collections.singletonList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 0)));
        rejectGuide(options, 1, Collections.singletonList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(b.file.getName(), 0)));
        rejectGuide(options, 1, Collections.singletonList(
                new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(a.file.getName(), 5)));
    }

    private static void rejectGuide(
            final List<KnowledgeBookLibraryQuestionWorksheet.BookOptions> options,
            final int position, final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> prior)
            throws Exception {
        try {
            KnowledgeBookLibraryQuestionWorksheet.selectionGuide(options, position, prior);
            fail("Stale manual source selection guide accepted");
        } catch (IOException expected) { /* No misleading coverage. */ }
    }

    private static KnowledgeBookStore.Book imported(final KnowledgeBookStore store,
                                                    final String title, final String body)
            throws IOException {
        return store.importBook(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                title);
    }

    private static void reject(final KnowledgeBookStore store,
                               final List<KnowledgeBookStore.Book> sources,
                               final String question, final List<String> names) throws Exception {
        try {
            KnowledgeBookLibraryQuestionWorksheet.markdown(store, sources, question, names);
            fail("Unsafe cross-book worksheet was accepted");
        } catch (IOException expected) { /* No partial sheet. */ }
    }

    private static void rejectChoices(final KnowledgeBookStore store,
            final List<KnowledgeBookStore.Book> sources, final String question,
            final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> choices)
            throws Exception {
        try {
            KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(
                    store, sources, question, choices);
            fail("Unsafe manually chosen passage was accepted");
        } catch (IOException expected) { /* No partial worksheet. */ }
    }
}
