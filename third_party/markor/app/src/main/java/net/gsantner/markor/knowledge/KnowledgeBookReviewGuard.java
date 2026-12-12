/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import java.io.File;
import java.io.IOException;

/** Read-only evidence gate before a book-derived note enters manual decision review. */
public final class KnowledgeBookReviewGuard {
    public static final class SourceVerificationException extends IOException {
        SourceVerificationException(final String reason) { super(reason); }
        SourceVerificationException(final String reason, final Throwable cause) {
            super(reason, cause);
        }
    }

    private static final String QUOTE_HEADER = "# Цитата из книги\n\n";
    private static final String OUTLINE_HEADER = "# Черновик структурного конспекта книги\n\n";
    private static final String COMPARISON_HEADER = "# Черновик сравнения книг\n\n";
    private static final String STUDY_CARD_HEADER = "# Учебная карточка по книге\n\n";
    private static final String QUESTION_HEADER = "# Рабочий лист: вопрос по книге\n\n";
    private static final String LIBRARY_QUESTION_HEADER =
            "# Рабочий лист: вопрос по нескольким книгам\n\n";

    private KnowledgeBookReviewGuard() { }

    /** Regular notebook sources are unaffected, including notes merely linking to a book. */
    static boolean isBookGenerated(final String path, final String markdown) {
        if (markdown != null && (markdown.startsWith(QUOTE_HEADER)
                || markdown.startsWith(OUTLINE_HEADER)
                || markdown.startsWith(COMPARISON_HEADER)
                || markdown.startsWith(STUDY_CARD_HEADER)
                || markdown.startsWith(QUESTION_HEADER)
                || markdown.startsWith(LIBRARY_QUESTION_HEADER))) return true;
        if (path == null) return false;
        final String filename = new File(path).getName();
        return filename.startsWith("book-quote-") || filename.startsWith("book-review-")
                || filename.startsWith("book-note-") || filename.startsWith("book-outline-")
                || filename.startsWith("book-compare-") || filename.startsWith("book-card-")
                || filename.startsWith("book-question-");
    }

    /** Called on the background worker; PDF support must be initialized in this Activity too. */
    public static boolean verifyForReview(final Context context, final String relativePath,
                                          final String savedMarkdown) throws IOException {
        if (!isBookGenerated(relativePath, savedMarkdown)) return false;
        KnowledgePdfText.initialize(context.getApplicationContext());
        final KnowledgeBookStore store = new KnowledgeBookStore(
                new File(context.getFilesDir(), KnowledgeBookStore.DIRECTORY));
        return verify(store, relativePath, savedMarkdown);
    }

    /** Also exposed to JVM tests with synthetic originals. Never modifies a book or journal. */
    static boolean verify(final KnowledgeBookStore store, final String relativePath,
                          final String markdown) throws IOException {
        if (!isBookGenerated(relativePath, markdown)) return false;
        final KnowledgeBookNoteLink.Reference reference =
                KnowledgeBookNoteLink.findGeneratedCitation(markdown);
        if (reference == null) {
            throw new SourceVerificationException("Book note needs a canonical, verified "
                    + "literal quote before decision review; worksheets are not evidence");
        }
        for (final KnowledgeBookStore.Book book : store.list()) {
            if (!book.file.getName().startsWith(reference.originalSha256 + ".")) continue;
            try {
                store.verify(book);
                final KnowledgeBookText.Passage passage = KnowledgeBookNoteLink.findVerifiedPassage(
                        KnowledgeBookReader.extract(book.file, book.extension), reference);
                final String literalQuote = KnowledgeBookCitation.markdown(book.title,
                        reference.originalSha256, passage, reference.passageIndex);
                if (!markdown.startsWith(literalQuote)) {
                    throw new SourceVerificationException("Quoted text or its locator changed");
                }
                return true;
            } catch (IOException invalid) {
                throw new SourceVerificationException("Book original or quotation not verified", invalid);
            }
        }
        throw new SourceVerificationException("Referenced book original is not present");
    }
}
