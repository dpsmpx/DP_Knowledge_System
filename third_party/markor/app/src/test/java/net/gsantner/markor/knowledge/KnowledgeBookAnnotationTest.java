/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.*;

public class KnowledgeBookAnnotationTest {
    private static final String SHA = "c".repeat(64);
    private static final KnowledgeBookText.Passage SOURCE =
            new KnowledgeBookText.Passage("Глава 2", 3, "Проверенная цитата");

    @Test public void authoredTextIsSeparateEscapedAndHasVerifiedSourceLink() throws Exception {
        final String markdown = KnowledgeBookAnnotation.markdown("Книга", SHA, SOURCE,
                "Моя мысль <script>x</script> & [не ссылка](https://example.org)\n"
                        + "# и ещё тезис\u202e");
        assertTrue(markdown.contains("# Цитата из книги"));
        assertTrue(markdown.contains("> Проверенная цитата"));
        assertTrue(markdown.contains("\n## Моя аннотация\n\n"));
        assertTrue(markdown.contains("Моя мысль &lt;script&gt;"));
        assertTrue(markdown.contains("&amp; \\[не ссылка\\]"));
        assertTrue(markdown.contains("\\# и ещё тезис"));
        assertFalse(markdown.contains("<script>"));
        assertFalse(markdown.contains("\u202e"));
        assertTrue(markdown.contains(KnowledgeBookNoteLink.create(SHA, SOURCE)));
        assertEquals("book-note-cccccccccccc-p3.md",
                KnowledgeBookAnnotation.suggestedName(SHA, SOURCE));
    }

    @Test public void missingOrOversizedAnnotationFailsClosed() throws Exception {
        for (final String invalid : new String[]{null, "", " \n ", "x".repeat(4_001)}) {
            try {
                KnowledgeBookAnnotation.markdown("Книга", SHA, SOURCE, invalid);
                fail("Invalid annotation accepted");
            } catch (IOException expected) { /* Never create an empty or oversized note. */ }
        }
        try {
            KnowledgeBookAnnotation.markdown("Книга", "BAD", SOURCE, "Мысль");
            fail("Annotation without source identity accepted");
        } catch (IOException expected) { /* Source link and quote must be valid. */ }
    }

    @Test public void markdownLimitAlsoAccountsForMultibyteAuthoredText() throws Exception {
        final String markdown = KnowledgeBookAnnotation.markdown("Книга", SHA, SOURCE,
                "🎓".repeat(2_000));
        assertTrue(markdown.length() > 2_000);
        assertTrue(markdown.contains("## Моя аннотация"));
    }
}
