/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Manual question research across several books: verified source links, no AI answer. */
public final class KnowledgeBookLibraryQuestionWorksheet {
    public static final int MIN_BOOKS = 2;
    public static final int MAX_BOOKS = 5;
    public static final int MAX_ALTERNATIVES = 5;
    private static final int MAX_MARKDOWN_BYTES = 96_000;

    private KnowledgeBookLibraryQuestionWorksheet() { }

    /** A position in the local, deterministic question ranking for exactly one book. */
    public static final class PassageChoice {
        public final String bookName;
        public final int rank;

        public PassageChoice(final String name, final int position) {
            bookName = name;
            rank = position;
        }
    }

    /** Display-only excerpts; the user selection is never trusted at final export. */
    public static final class BookOptions {
        public final String bookName;
        public final String title;
        public final List<String> excerpts;
        private final List<String> matchedWords;
        private final List<String> questionWords;

        private BookOptions(final KnowledgeBookStore.Book book, final List<String> labels,
                final List<String> matches, final List<String> terms) {
            bookName = book.file.getName();
            title = book.title;
            excerpts = Collections.unmodifiableList(new ArrayList<>(labels));
            matchedWords = Collections.unmodifiableList(new ArrayList<>(matches));
            questionWords = Collections.unmodifiableList(new ArrayList<>(terms));
        }
    }

    /** Ephemeral literal coverage preview for the next *manual* excerpt decision. */
    public static final class SelectionGuide {
        public final String status;
        public final List<String> labels;

        private SelectionGuide(final String message, final List<String> options) {
            status = message;
            labels = Collections.unmodifiableList(new ArrayList<>(options));
        }
    }

    /** One optional navigation hint, never a second automatically selected evidence excerpt. */
    private static final class FurtherReading {
        final KnowledgeBookText.Passage passage;
        final int passageIndex;
        final List<String> newWords;

        FurtherReading(final KnowledgeBookText.Passage source, final int position,
                final List<String> words) {
            passage = source;
            passageIndex = position;
            newWords = Collections.unmodifiableList(new ArrayList<>(words));
        }
    }

    /** Re-check the entire library, then offer up to five bounded alternatives per chosen book. */
    public static List<BookOptions> alternatives(final KnowledgeBookStore store,
            final List<KnowledgeBookStore.Book> allBooks, final String question,
            final List<String> chosenNames) throws IOException {
        validateSelection(question, chosenNames);
        final KnowledgeBookLibraryQuestionEvidence.Summary verified =
                KnowledgeBookLibraryQuestionEvidence.find(store, allBooks, question);
        final Set<String> wanted = new HashSet<>(chosenNames);
        final List<BookOptions> result = new ArrayList<>();
        for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : verified.hits) {
            if (!wanted.contains(hit.book.file.getName())) continue;
            final KnowledgeBookQuestionEvidence.Summary local = rankedBook(
                    store, hit.book, question);
            final List<String> labels = new ArrayList<>();
            final List<String> matches = new ArrayList<>();
            for (int i = 0; i < Math.min(MAX_ALTERNATIVES, local.hits.size()); i++) {
                final KnowledgeBookQuestionEvidence.Hit candidate = local.hits.get(i);
                matches.add(local.matchedWords(candidate));
                labels.add("№" + (i + 1) + " · " + candidate.matchedTerms + "/"
                        + local.questionTerms + " слов · " + candidate.passage.section
                        + " · " + candidate.passage.unit + " " + candidate.passage.number
                        + "\n" + KnowledgeBookSearchSnippet.previewForWords(
                                candidate.passage.text,
                                Arrays.asList(local.matchedWords(candidate).split(", ")), 180));
            }
            if (labels.isEmpty()) throw new IOException("Chosen book no longer has ranked evidence");
            result.add(new BookOptions(hit.book, labels, matches, local.terms));
        }
        if (result.size() != chosenNames.size()) {
            throw new IOException("Selected book no longer has literal evidence");
        }
        // A non-selected original may have changed while the chosen excerpts were re-read.
        verifyAllScannedBooks(store, verified);
        return Collections.unmodifiableList(result);
    }

    /**
     * Show what each candidate adds beyond previously chosen excerpts, not beyond entire books.
     * This never selects a passage or treats missing literal words as missing concepts.
     */
    public static SelectionGuide selectionGuide(final List<BookOptions> options,
            final int position, final List<PassageChoice> prior) throws IOException {
        if (options == null || position < 0 || position >= options.size()
                || prior == null || prior.size() != position) {
            throw new IOException("Invalid manual excerpt selection stage");
        }
        final BookOptions next = options.get(position);
        if (next == null || next.excerpts.isEmpty()
                || next.excerpts.size() != next.matchedWords.size()
                || next.questionWords.isEmpty()) {
            throw new IOException("Question choices are unavailable");
        }
        final Set<String> covered = new LinkedHashSet<>();
        for (int i = 0; i < position; i++) {
            final PassageChoice choice = prior.get(i);
            final BookOptions book = options.get(i);
            if (choice == null || book == null || !book.bookName.equals(choice.bookName)
                    || choice.rank < 0 || choice.rank >= book.matchedWords.size()
                    || !book.questionWords.equals(next.questionWords)) {
                throw new IOException("Previous manual excerpt choice is stale");
            }
            covered.addAll(wordsIn(book.matchedWords.get(choice.rank)));
        }
        final List<String> remaining = new ArrayList<>(next.questionWords);
        remaining.removeAll(covered);
        final String status = "В уже выбранных выдержках найдено " + covered.size() + "/"
                + next.questionWords.size() + " точных слов вопроса. Пока не найдены: "
                + (remaining.isEmpty() ? "—" : String.join(", ", remaining)) + ". "
                + "Отсутствие слова здесь не означает отсутствие идеи в книге.";
        final List<String> labels = new ArrayList<>();
        for (int i = 0; i < next.excerpts.size(); i++) {
            final List<String> additions = wordsIn(next.matchedWords.get(i));
            additions.removeAll(covered);
            labels.add("Новых слов к выбранным: " + additions.size() + " · "
                    + (additions.isEmpty() ? "—" : String.join(", ", additions))
                    + "\n" + next.excerpts.get(i));
        }
        return new SelectionGuide(status, labels);
    }

    private static List<String> wordsIn(final String joined) {
        if (joined == null || joined.isEmpty()) return new ArrayList<>();
        return new ArrayList<>(Arrays.asList(joined.split(", ")));
    }

    /** Re-scan all originals on export; never trust the UI's previous ranked snapshot. */
    public static String markdown(final KnowledgeBookStore store,
                                  final List<KnowledgeBookStore.Book> allBooks,
                                  final String question, final List<String> chosenNames)
            throws IOException {
        validateSelection(question, chosenNames);
        final List<PassageChoice> defaults = new ArrayList<>();
        for (final String name : chosenNames) defaults.add(new PassageChoice(name, 0));
        return markdownWithChoices(store, allBooks, question, defaults);
    }

    /** Re-rank selected originals after a full-library verification; never trust preview indices. */
    public static String markdownWithChoices(final KnowledgeBookStore store,
            final List<KnowledgeBookStore.Book> allBooks, final String question,
            final List<PassageChoice> choices) throws IOException {
        validateChoices(question, choices);
        final KnowledgeBookLibraryQuestionEvidence.Summary verified =
                KnowledgeBookLibraryQuestionEvidence.find(store, allBooks, question);
        final Map<String, Integer> wanted = new HashMap<>();
        for (final PassageChoice choice : choices) wanted.put(choice.bookName, choice.rank);
        final List<KnowledgeBookLibraryQuestionEvidence.Hit> selected = new ArrayList<>();
        final List<Set<String>> extractedBookWords = new ArrayList<>();
        final List<FurtherReading> suggestedReading = new ArrayList<>();
        for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : verified.hits) {
            final Integer rank = wanted.get(hit.book.file.getName());
            if (rank == null) continue;
            final KnowledgeBookQuestionEvidence.Summary local = rankedBook(
                    store, hit.book, question);
            if (rank >= local.hits.size()) {
                throw new IOException("Selected passage is no longer available in book ranking");
            }
            selected.add(new KnowledgeBookLibraryQuestionEvidence.Hit(
                    hit.book, local.hits.get(rank), local));
            // Reuse the fully re-extracted, source-verified ranking; no additional index.
            final Set<String> present = new HashSet<>();
            for (final KnowledgeBookQuestionEvidence.Hit passage : local.hits) {
                present.addAll(wordsIn(local.matchedWords(passage)));
            }
            extractedBookWords.add(present);
            suggestedReading.add(suggestFurtherReading(local, local.hits.get(rank)));
        }
        if (selected.size() != choices.size()) {
            throw new IOException("Selected book no longer has verifiable literal evidence");
        }

        final StringBuilder note = new StringBuilder();
        note.append("# Рабочий лист: вопрос по нескольким книгам\n\n")
                .append("> Только буквальные основания из проверенных оригиналов. ")
                .append("Это не ответ ИИ, не проверка истинности аргументов и не ")
                .append("подтверждённое решение DPKS. Все выводы заполняются вручную.\n\n")
                .append("**Исходный вопрос:** ")
                .append(KnowledgeBookCitation.escape(question.trim())).append("\n")
                .append("**Выбрано книг:** ").append(selected.size())
                .append("\n**Проверено книг в библиотеке:** ").append(verified.scannedBooks)
                .append("\n**Всего буквальных совпадений:** ")
                .append(verified.totalMatchingPassages).append("\n")
                .append("**Представлено в листе:** по одному вручную выбранному ")
                .append("из до пяти лучших фрагментов каждой книги, не вся выдача.\n\n")
                .append("## Мой предварительный ответ\n\n")
                .append("_Заполнить вручную после чтения источников._\n\n");

        final List<String> terms = KnowledgeBookQuestionEvidence.questionTerms(question);
        appendLiteralCoverage(note, selected, terms);
        appendExtractedBookCoverage(note, selected, extractedBookWords,
                suggestedReading, terms);
        appendExactExcerptDuplicates(note, selected);

        for (int i = 0; i < selected.size(); i++) {
            final KnowledgeBookLibraryQuestionEvidence.Hit hit = selected.get(i);
            final KnowledgeBookText.Passage passage = hit.passage;
            if (hit.book.title == null || hit.book.title.trim().isEmpty()
                    || hit.book.title.length() > 250 || passage == null
                    || passage.text == null || passage.text.length() > 20_000
                    || passage.section == null || passage.section.length() > 500
                    || passage.unit == null || passage.number <= 0
                    || !hit.sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("Invalid cited book evidence");
            }
            final String link = KnowledgeBookNoteLink.create(
                    hit.sha256, passage, hit.passageIndex);
            final String preview = KnowledgeBookSearchSnippet.previewForWords(
                    passage.text, Arrays.asList(hit.matchedWords.split(", ")), 260);
            note.append("## Источник ").append(i + 1).append(": ")
                    .append(KnowledgeBookCitation.escape(hit.book.title)).append("\n\n")
                    .append("**SHA-256 оригинала:** `").append(hit.sha256).append("`\n")
                    .append("**Совпавших фрагментов в книге:** ")
                    .append(hit.matchingPassagesInBook).append("\n")
                    .append("**Выбранный результат по рейтингу книги:** №")
                    .append(wanted.get(hit.book.file.getName()) + 1).append(" из ")
                    .append(hit.matchingPassagesInBook).append("\n")
                    .append("**Точное совпадение:** ").append(hit.matchedTerms)
                    .append(" из ").append(hit.questionTerms).append(" слов\n")
                    .append("**Найдены:** ")
                    .append(KnowledgeBookCitation.escape(hit.matchedWords)).append("\n")
                    .append("**Не найдены в этом фрагменте:** ")
                    .append(hit.missingWords.isEmpty() ? "—"
                            : KnowledgeBookCitation.escape(hit.missingWords)).append("\n")
                    .append("**Раздел:** ")
                    .append(KnowledgeBookCitation.escape(passage.section)).append(" · ")
                    .append(KnowledgeBookCitation.escape(passage.unit)).append(' ')
                    .append(passage.number).append("\n\n")
                    .append("**Дословное превью (не полная цитата):**\n\n> ")
                    .append(KnowledgeBookCitation.escape(preview)).append("\n\n")
                    .append("[Открыть полный фрагмент и проверить книгу в DPKS](")
                    .append(link).append(")\n\n")
                    .append("**Моё понимание позиции автора:** _заполнить вручную_\n\n")
                    .append("**Ограничения и контраргументы:** _заполнить вручную_\n\n");
        }
        note.append("## Мой анализ нескольких источников\n\n")
                .append("**Общие тезисы:** _заполнить вручную_\n\n")
                .append("**Расхождения и противоречия:** _заполнить вручную_\n\n")
                .append("**Какие первоисточники нужно перепроверить:** _заполнить вручную_\n\n")
                .append("> Отсутствие буквального слова в одном фрагменте не означает ")
                .append("отсутствие идеи в книге. Ссылки могут стать недействительными ")
                .append("после изменения оригинала.\n");
        final String result = note.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_MARKDOWN_BYTES) {
            throw new IOException("Cross-book question worksheet exceeds note size limit");
        }
        // Fail closed if *any* original changed after the initial collection scan,
        // including books not cited in this worksheet. Source links recheck on opening.
        verifyAllScannedBooks(store, verified);
        return result;
    }

    /** Package-local for deterministic source-mutation regression tests. */
    static void verifyAllScannedBooks(final KnowledgeBookStore store,
            final KnowledgeBookLibraryQuestionEvidence.Summary scanned) throws IOException {
        for (final KnowledgeBookLibraryQuestionEvidence.BookCount source : scanned.bookCounts) {
            store.verify(source.book);
        }
    }

    private static KnowledgeBookQuestionEvidence.Summary rankedBook(
            final KnowledgeBookStore store, final KnowledgeBookStore.Book book,
            final String question) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled");
        store.verify(book);
        final KnowledgeBookText.Result extracted = KnowledgeBookReader.extract(
                book.file, book.extension);
        final KnowledgeBookQuestionEvidence.Summary local =
                KnowledgeBookQuestionEvidence.find(extracted, question);
        store.verify(book); // Reject a source replaced while extracting/ranking the passages.
        return local;
    }

    /** Same literal excerpt in two files is not two proven independent sources. */
    private static void appendExactExcerptDuplicates(final StringBuilder note,
            final List<KnowledgeBookLibraryQuestionEvidence.Hit> selected) {
        note.append("## Дословные повторы выбранных выдержек\n\n")
                .append("Сравнивается только **весь извлечённый текст** каждой вручную ")
                .append("выбранной выдержки, посимвольно, без нормализации или ИИ. ")
                .append("Одинаковые тексты не доказывают независимость изданий, авторов ")
                .append("или свидетельств; разные тексты также не доказывают независимость.\n\n");
        int repeats = 0;
        for (int i = 0; i < selected.size(); i++) {
            for (int j = i + 1; j < selected.size(); j++) {
                if (!selected.get(i).passage.text.equals(selected.get(j).passage.text)) continue;
                repeats++;
                note.append("- Источники ").append(i + 1).append(" и ").append(j + 1)
                        .append(": полностью одинаковая выбранная выдержка. ")
                        .append("Проверить происхождение и контекст вручную.\n");
            }
        }
        if (repeats == 0) note.append("**Посимвольных повторов:** нет.\n");
        note.append('\n');
    }

    /** This reports only one verified excerpt per selected book, never claims book-wide absence. */
    private static void appendLiteralCoverage(final StringBuilder note,
            final List<KnowledgeBookLibraryQuestionEvidence.Hit> selected,
            final List<String> terms) {
        final List<Set<String>> matches = new ArrayList<>();
        for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : selected) {
            matches.add(new HashSet<>(Arrays.asList(hit.matchedWords.split(", "))));
        }
        note.append("## Матрица буквальных совпадений в выбранных фрагментах\n\n")
                .append("Каждая колонка «Источник N» соответствует разделу ниже. «Да» означает ")
                .append("только точное слово в одном приведённом фрагменте; «—» — его ")
                .append("отсутствие **в этом фрагменте**, не в книге целиком. ")
                .append("Другие формы слов и синонимы не проверяются.\n\n")
                .append("| Слово вопроса |");
        for (int i = 0; i < selected.size(); i++) note.append(" Источник ").append(i + 1).append(" |");
        note.append(" Фрагментов с совпадением |\n| --- |");
        for (int i = 0; i <= selected.size(); i++) note.append(" --- |");
        note.append('\n');
        int coveredTerms = 0;
        final List<String> uncovered = new ArrayList<>();
        for (final String term : terms) {
            note.append("| ").append(term).append(" |");
            int sources = 0;
            for (final Set<String> words : matches) {
                final boolean present = words.contains(term);
                if (present) sources++;
                note.append(present ? " Да |" : " — |");
            }
            note.append(' ').append(sources).append('/').append(selected.size()).append(" |\n");
            if (sources > 0) coveredTerms++;
            else uncovered.add(term);
        }
        note.append("\n**Есть хотя бы в одной выбранной выдержке:** ")
                .append(coveredTerms).append('/').append(terms.size()).append(" слов.\n")
                .append("**Не найдены ни в одной выбранной выдержке:** ");
        if (uncovered.isEmpty()) note.append('—');
        for (int i = 0; i < uncovered.size(); i++) {
            if (i > 0) note.append(", ");
            note.append(uncovered.get(i));
        }
        note.append(". Это подсказка для дальнейшего чтения, не вывод о книгах.\n\n");
    }

    /** Literal hits in all safely extracted text, explicitly separate from selected excerpts. */
    private static void appendExtractedBookCoverage(final StringBuilder note,
            final List<KnowledgeBookLibraryQuestionEvidence.Hit> selected,
            final List<Set<String>> wholeExtractedText,
            final List<FurtherReading> suggestedReading,
            final List<String> terms) throws IOException {
        note.append("## Буквальные слова во всём извлечённом тексте выбранных книг\n\n")
                .append("«Да» означает, что точное слово найдено хотя бы в одном ")
                .append("**извлечённом текстовом фрагменте** соответствующей книги. ")
                .append("Это не весь визуальный или издательский контент: изображения, ")
                .append("сканы и неподдержанные элементы не анализируются. ")
                .append("«—» не доказывает отсутствия понятия, синонима или другой словоформы. ")
                .append("Матрица выше относится только к вручную выбранным выдержкам.\n\n")
                .append("| Слово вопроса |");
        for (int i = 0; i < selected.size(); i++) note.append(" Источник ").append(i + 1).append(" |");
        note.append(" Книг с буквальным совпадением |\n| --- |");
        for (int i = 0; i <= selected.size(); i++) note.append(" --- |");
        note.append('\n');
        for (final String term : terms) {
            note.append("| ").append(term).append(" |");
            int books = 0;
            for (final Set<String> present : wholeExtractedText) {
                final boolean found = present.contains(term);
                if (found) books++;
                note.append(found ? " Да |" : " — |");
            }
            note.append(' ').append(books).append('/').append(selected.size()).append(" |\n");
        }
        note.append("\n**Где продолжить чтение (за пределами выбранных выдержек):**\n\n");
        for (int i = 0; i < selected.size(); i++) {
            final Set<String> selectedWords = new HashSet<>(wordsIn(selected.get(i).matchedWords));
            final List<String> outside = new ArrayList<>();
            for (final String term : terms) {
                if (wholeExtractedText.get(i).contains(term) && !selectedWords.contains(term)) {
                    outside.add(term);
                }
            }
            note.append("- Источник ").append(i + 1).append(": ")
                    .append(outside.isEmpty() ? "—" : String.join(", ", outside));
            final FurtherReading next = suggestedReading.get(i);
            if (next != null) {
                // Link only; do not silently make this an additional primary citation.
                note.append(" · [Проверить другой фрагмент в DPKS](")
                        .append(KnowledgeBookNoteLink.create(selected.get(i).sha256,
                                next.passage, next.passageIndex))
                        .append(") (в нём: ")
                        .append(String.join(", ", next.newWords)).append(')');
            }
            note.append('\n');
        }
        note.append("\nЗдесь перечислены только дополнительные буквальные слова из ")
                .append("других извлечённых фрагментов. Ссылка — один проверяемый ")
                .append("вариант для последующего чтения, не добавленная основная цитата, ")
                .append("не вывод ИИ и не подтверждение позиции автора.\n\n");
    }

    /** Best next literal excerpt for words absent in the chosen excerpt; deterministic tie-break. */
    private static FurtherReading suggestFurtherReading(
            final KnowledgeBookQuestionEvidence.Summary local,
            final KnowledgeBookQuestionEvidence.Hit chosen) {
        final Set<String> already = new HashSet<>(wordsIn(local.matchedWords(chosen)));
        KnowledgeBookQuestionEvidence.Hit best = null;
        List<String> bestWords = Collections.emptyList();
        for (final KnowledgeBookQuestionEvidence.Hit candidate : local.hits) {
            if (candidate.passageIndex == chosen.passageIndex) continue;
            final Set<String> words = new HashSet<>(wordsIn(local.matchedWords(candidate)));
            final List<String> newWords = new ArrayList<>();
            for (final String term : local.terms) {
                if (!already.contains(term) && words.contains(term)) newWords.add(term);
            }
            if (newWords.size() > bestWords.size()
                    || (best != null && !newWords.isEmpty()
                    && newWords.size() == bestWords.size()
                    && candidate.passageIndex < best.passageIndex)) {
                best = candidate;
                bestWords = newWords;
            }
        }
        return best == null ? null : new FurtherReading(
                best.passage, best.passageIndex, bestWords);
    }

    public static String suggestedName(final String question, final List<String> chosenNames)
            throws IOException {
        validateSelection(question, chosenNames);
        return filename(question, chosenNames);
    }

    /** Different manually chosen passages must not silently overwrite an earlier worksheet. */
    public static String suggestedNameWithChoices(final String question,
            final List<PassageChoice> choices) throws IOException {
        validateChoices(question, choices);
        final List<String> identities = new ArrayList<>();
        for (final PassageChoice choice : choices) {
            identities.add(choice.bookName + "#" + choice.rank);
        }
        return filename(question, identities);
    }

    private static String filename(final String question, final List<String> identities)
            throws IOException {
        final List<String> stable = new ArrayList<>(identities);
        Collections.sort(stable);
        final StringBuilder identity = new StringBuilder(question.trim());
        for (final String name : stable) identity.append('\n').append(name);
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.toString().getBytes(StandardCharsets.UTF_8));
            final StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(Character.forDigit((digest[i] >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(digest[i] & 0xf, 16));
            }
            return "book-question-library-" + hex + ".md";
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("SHA-256 is unavailable", unavailable);
        }
    }

    private static void validateSelection(final String question, final List<String> names)
            throws IOException {
        KnowledgeBookQuestionEvidence.validateQuestion(question);
        if (names == null || names.size() < MIN_BOOKS || names.size() > MAX_BOOKS) {
            throw new IOException("Select between two and five source books");
        }
        final Set<String> unique = new HashSet<>();
        for (final String name : names) {
            if (name == null || !name.matches("[0-9a-f]{64}\\.[a-z0-9]{2,8}")
                    || !unique.add(name)) {
                throw new IOException("Invalid or duplicate chosen book identity");
            }
        }
    }

    private static void validateChoices(final String question,
            final List<PassageChoice> choices) throws IOException {
        if (choices == null) throw new IOException("Source passages are required");
        final List<String> names = new ArrayList<>();
        for (final PassageChoice choice : choices) {
            if (choice == null || choice.rank < 0 || choice.rank >= MAX_ALTERNATIVES) {
                throw new IOException("Invalid selected question passage rank");
            }
            names.add(choice.bookName);
        }
        validateSelection(question, names);
    }
}
