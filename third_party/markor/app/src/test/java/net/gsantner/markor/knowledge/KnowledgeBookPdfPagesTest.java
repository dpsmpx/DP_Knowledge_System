/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import static org.junit.Assert.*;

/** Uses synthetic extracted PDF page text; no PDF fixtures or Android services. */
public class KnowledgeBookPdfPagesTest {
    @Test public void citationsUseActualPageAndFragmentNumbers() throws Exception {
        final KnowledgeBookPdfPages pages = new KnowledgeBookPdfPages();
        pages.addPage(1, "Вступление\nСтрока два\n");
        pages.addPage(2, "\nДругой раздел\n");
        final KnowledgeBookText.Result result = pages.result();
        assertEquals(3, result.passages.size());
        assertEquals("Книга.pdf — Страница 1, фрагмент 2",
                result.passages.get(1).citation("Книга.pdf"));
        assertEquals("Книга.pdf — Страница 2, фрагмент 1",
                result.passages.get(2).citation("Книга.pdf"));
        assertEquals(1, result.search("раздел", 80).size());
    }

    @Test public void oversizedTextAndEmptyScannedPagesAreRejected() throws Exception {
        final KnowledgeBookPdfPages pages = new KnowledgeBookPdfPages();
        pages.addPage(1, " \r\n");
        try { pages.result(); fail("Empty scanned PDF accepted"); }
        catch (java.io.IOException expected) { /* OCR is not a fallback. */ }
        reject(0, "текст");
        reject(KnowledgeBookPdfPages.MAX_PAGES + 1, "текст");
        reject(1, "А".repeat(KnowledgeBookPdfPages.MAX_PAGE_CHARS + 1));
    }

    @Test public void hugeLinesAreSplitIntoCitableSmallFragments() throws Exception {
        final KnowledgeBookPdfPages pages = new KnowledgeBookPdfPages();
        pages.addPage(5, "Смысл " + "я".repeat(10_000));
        final KnowledgeBookText.Result result = pages.result();
        assertEquals(3, result.passages.size());
        for (final KnowledgeBookText.Passage passage : result.passages) {
            assertTrue(passage.text.length() <= 4_000);
            assertEquals("Страница 5", passage.section);
        }
    }

    private static void reject(final int page, final String text) throws Exception {
        try {
            new KnowledgeBookPdfPages().addPage(page, text);
            fail("Invalid PDF page accepted");
        } catch (java.io.IOException expected) { /* Bound enforced. */ }
    }
}
