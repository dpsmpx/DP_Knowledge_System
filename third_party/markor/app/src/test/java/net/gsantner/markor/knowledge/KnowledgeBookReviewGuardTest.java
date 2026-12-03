/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.*;

public class KnowledgeBookReviewGuardTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private KnowledgeBookStore store() throws Exception {
        return new KnowledgeBookStore(temp.newFolder());
    }

    private KnowledgeBookStore.Book importBook(final KnowledgeBookStore store) throws Exception {
        return store.importBook(new ByteArrayInputStream(
                "Первый абзац книги.\n\nВторой абзац книги."
                        .getBytes(StandardCharsets.UTF_8)), "Личная книга.md");
    }

    private KnowledgeBookText.Passage passage(final KnowledgeBookStore.Book book) throws Exception {
        return KnowledgeBookReader.extract(book.file, book.extension).passages.get(0);
    }

    private String draft(final KnowledgeBookStore.Book book) throws Exception {
        return KnowledgeBookDecisionDraft.markdown(book.title,
                book.file.getName().substring(0, 64), passage(book),
                "Гипотеза пользователя", "Сверить с независимым изданием");
    }

    @Test public void verifiedLiteralQuoteEntersReviewButDoesNotWriteJournal() throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book book = importBook(store);
        final String markdown = draft(book);
        assertTrue(KnowledgeBookReviewGuard.verify(store, "book-review-example.md", markdown));
        assertTrue(KnowledgeBookReviewGuard.verify(store, "renamed.md", markdown));
        assertTrue(KnowledgeBookReviewGuard.verify(store, "renamed.md",
                markdown.replace("Гипотеза пользователя", "Новая гипотеза пользователя")));
        assertEquals(1, store.list().size());
    }

    @Test public void alteredQuoteOrLocatorMustNeverPassReview() throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book book = importBook(store);
        final String markdown = draft(book);
        reject(store, "book-review-example.md", markdown.replace(
                "Первый абзац книги.", "Подменённый текст."));
        reject(store, "book-review-example.md", markdown.replace(
                "**SHA-256 оригинала:**", "**Другой SHA-256:**"));
        reject(store, "book-review-example.md", markdown.replace("?id=", "?wrong="));
        reject(store, "book-review-example.md", "Произвольное утверждение без цитаты");
        reject(store, "book-note-example.md", "Только моя аннотация");
    }

    @Test public void damagedOrDeletedBookAndChangedTitleFailClosed() throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book book = importBook(store);
        final String markdown = draft(book);
        final File title = new File(book.file.getParentFile(), book.file.getName() + ".name");
        try (FileOutputStream out = new FileOutputStream(title)) {
            out.write("Подменённое название.md".getBytes(StandardCharsets.UTF_8));
        }
        reject(store, "book-review-example.md", markdown);
        try (FileOutputStream out = new FileOutputStream(title)) {
            out.write(book.title.getBytes(StandardCharsets.UTF_8));
        }
        try (FileOutputStream out = new FileOutputStream(book.file, true)) {
            out.write('X');
        }
        reject(store, "book-review-example.md", markdown);
        assertTrue(book.file.delete());
        reject(store, "book-review-example.md", markdown);
    }

    @Test public void repeatedHeadingAndParagraphCannotBeUsedAsUniqueBookEvidence()
            throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book book = store.importBook(new ByteArrayInputStream(
                ("# Повтор\nТезис неизменен.\n# Повтор\nТезис неизменен.")
                        .getBytes(StandardCharsets.UTF_8)), "Повторения.md");
        final KnowledgeBookText.Result extracted =
                KnowledgeBookReader.extract(book.file, book.extension);
        assertEquals(2, extracted.passages.size());
        assertEquals(extracted.passages.get(0).section, extracted.passages.get(1).section);
        assertEquals(extracted.passages.get(0).number, extracted.passages.get(1).number);
        final String markdown = KnowledgeBookDecisionDraft.markdown(book.title,
                book.file.getName().substring(0, 64), extracted.passages.get(0),
                "Гипотеза пользователя", "Сверить оригинал");
        reject(store, "book-review-repeat.md", markdown);
    }

    @Test public void indexedCanonicalQuotesPermitVerifiedRepeatsAndLegacyNotesRemainReadable()
            throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book repeated = store.importBook(new ByteArrayInputStream(
                ("# Повтор\nТезис.\n# Повтор\nТезис.\n# Иной\nСовсем другой текст.")
                        .getBytes(StandardCharsets.UTF_8)), "Книга.md");
        final String sha = repeated.file.getName().substring(0, 64);
        final KnowledgeBookText.Result text = KnowledgeBookReader.extract(
                repeated.file, repeated.extension);
        assertEquals(3, text.passages.size());
        for (int index = 0; index < 2; index++) {
            final String markdown = KnowledgeBookDecisionDraft.markdown(repeated.title, sha,
                    text.passages.get(index), index, "Моя гипотеза", "Проверить автора");
            assertTrue(markdown.contains("&p=" + index + ")"));
            assertTrue(KnowledgeBookReviewGuard.verify(store,
                    "book-review-duplicate-i" + index + ".md", markdown));
            reject(store, "book-review-duplicate.md", markdown.replace(
                    "&p=" + index + ")", "&p=2)"));
            reject(store, "book-review-duplicate.md", markdown.replace(
                    "Тезис.", "Подложный текст."));
        }
        final KnowledgeBookStore.Book unique = importBook(store);
        assertTrue(KnowledgeBookReviewGuard.verify(store, "book-review-old.md", draft(unique)));
        assertTrue(KnowledgeBookReviewGuard.verify(store, "book-review-new.md",
                KnowledgeBookDecisionDraft.markdown(unique.title,
                        unique.file.getName().substring(0, 64), passage(unique), 0,
                        "Моя гипотеза", "Проверить автора")));
    }

    @Test public void unrelatedNotesAndOrdinaryBookLinksAreNotReclassified() throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book book = importBook(store);
        final String uri = KnowledgeBookNoteLink.create(
                book.file.getName().substring(0, 64), passage(book));
        assertFalse(KnowledgeBookReviewGuard.verify(store, "thoughts.md",
                "Общие мысли и дополнительная ссылка " + uri));
        assertFalse(KnowledgeBookReviewGuard.isBookGenerated("notes.md", "Обычная заметка"));
        assertTrue(KnowledgeBookReviewGuard.isBookGenerated("book-quote-old.md", "Не цитата"));
    }

    @Test public void outlineAndComparisonWorksheetsCannotBecomeDecisionEvidence()
            throws Exception {
        final KnowledgeBookStore store = store();
        final String outline = "# Черновик структурного конспекта книги\n\n"
                + "**Мои основные мысли:** заполнено";
        final String comparison = "# Черновик сравнения книг\n\n"
                + "**Различия:** заполнено";
        reject(store, "book-outline-test.md", outline);
        reject(store, "book-compare-test.md", comparison);
        reject(store, "renamed.md", outline);
        reject(store, "renamed.md", comparison);
        assertFalse(KnowledgeBookReviewGuard.isBookGenerated("ordinary.md",
                "Самостоятельная заметка с текстом о книгах"));
    }

    @Test public void studyCardWithCanonicalQuoteIsStillNotDecisionEvidence()
            throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book book = importBook(store);
        final String card = KnowledgeBookStudyCard.markdown(book.title,
                book.file.getName().substring(0, 64), passage(book),
                "Каков смысл абзаца?", "Мой неподтверждённый ответ");
        reject(store, KnowledgeBookStudyCard.suggestedName(
                book.file.getName().substring(0, 64), passage(book)), card);
        reject(store, "renamed-card.md", card);
        final String indexedCard = KnowledgeBookStudyCard.markdown(book.title,
                book.file.getName().substring(0, 64), passage(book), 0,
                "Каков смысл абзаца?", "Мой неподтверждённый ответ");
        reject(store, "book-card-indexed-i0.md", indexedCard);
        reject(store, "renamed-indexed-card.md", indexedCard);
    }

    @Test public void questionWorksheetsCannotBypassBookEvidenceReview() throws Exception {
        final KnowledgeBookStore store = store();
        final KnowledgeBookStore.Book a = importBook(store);
        final String hash = a.file.getName().substring(0, 64);
        final String single = KnowledgeBookQuestionWorksheet.markdown(a.title, hash,
                KnowledgeBookReader.extract(a.file, a.extension), "абзац", 0);
        reject(store, KnowledgeBookQuestionWorksheet.suggestedName(hash, "абзац", 0), single);
        reject(store, "renamed-single.md", single);

        final KnowledgeBookStore.Book b = store.importBook(new ByteArrayInputStream(
                "Другой абзац из второй книги.".getBytes(StandardCharsets.UTF_8)), "Вторая.md");
        final String library = KnowledgeBookLibraryQuestionWorksheet.markdown(store,
                Arrays.asList(a, b), "абзац", Arrays.asList(a.file.getName(), b.file.getName()));
        reject(store, KnowledgeBookLibraryQuestionWorksheet.suggestedName("абзац",
                Arrays.asList(a.file.getName(), b.file.getName())), library);
        reject(store, "renamed-multiple.md", library);

        // Even editing away the generated title cannot make the reserved filename
        // silently become an ordinary note in the manual decision workflow.
        reject(store, "book-question-manual.md", "Свободный ответ без цитаты");
        reject(store, "book-question-library-test.md", "Свободный ответ без цитаты");
        assertFalse(KnowledgeBookReviewGuard.isBookGenerated("independent.md",
                "Мои собственные вопросы к книге без шаблона и ссылок."));
    }

    @Test public void quotedBookUriCannotShadowCanonicalCitationLink() throws Exception {
        final KnowledgeBookStore store = store();
        final String decoy = KnowledgeBookNoteLink.create("a".repeat(64),
                new KnowledgeBookText.Passage("Чужая глава", 1, "Другой текст"));
        final KnowledgeBookStore.Book book = store.importBook(new ByteArrayInputStream(
                ("Буквальная ссылка из книги: " + decoy + "\n\nДругой абзац")
                        .getBytes(StandardCharsets.UTF_8)), "Ссылки.md");
        final String originalSha = book.file.getName().substring(0, 64);
        final KnowledgeBookText.Passage first = passage(book);
        final String markdown = KnowledgeBookDecisionDraft.markdown(book.title, originalSha,
                first, "Смысл ссылки", "Проверить контекст");
        assertEquals(decoy, KnowledgeBookNoteLink.findFirst(markdown).uri);
        assertTrue(KnowledgeBookReviewGuard.verify(store, "book-review-links.md", markdown));

        final String canonical = KnowledgeBookNoteLink.create(originalSha, first);
        reject(store, "book-review-links.md", markdown.replace(canonical, decoy));
    }

    private void reject(final KnowledgeBookStore store, final String path, final String markdown)
            throws Exception {
        try {
            KnowledgeBookReviewGuard.verify(store, path, markdown);
            fail("Unverified book quotation entered review: " + path);
        } catch (KnowledgeBookReviewGuard.SourceVerificationException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
