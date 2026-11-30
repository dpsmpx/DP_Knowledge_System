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

public class KnowledgeBookLibraryQuestionEvidenceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void ranksOneVerifiableLiteralSourcePerBookWithoutAnswering() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        final KnowledgeBookStore.Book a = importMd(store, "A.md",
                "# Глава A\nЭнергия среды.\nЭнергия солнца.");
        final KnowledgeBookStore.Book b = importMd(store, "B.md",
                "# Глава B\nЭнергия передаётся через провод.\nДругой текст.");
        final KnowledgeBookStore.Book c = importMd(store, "C.md",
                "# Глава C\nОбсуждение другой темы.");
        final KnowledgeBookLibraryQuestionEvidence.Summary summary =
                KnowledgeBookLibraryQuestionEvidence.find(store, Arrays.asList(c, a, b),
                        "Как энергия передаётся?");
        assertEquals(3, summary.scannedBooks);
        assertEquals(2, summary.matchingBooks);
        assertEquals(3, summary.totalMatchingPassages);
        assertEquals(2, summary.hits.size());
        assertEquals("B.md", summary.hits.get(0).book.title);
        assertEquals(2, summary.hits.get(0).matchedTerms);
        assertEquals("энергия, передаётся", summary.hits.get(0).matchedWords);
        assertEquals("", summary.hits.get(0).missingWords);
        assertEquals("A.md", summary.hits.get(1).book.title);
        assertEquals(1, summary.hits.get(1).matchedTerms);
        assertEquals("передаётся", summary.hits.get(1).missingWords);
        assertEquals(2, summary.hits.get(1).matchingPassagesInBook);
        assertEquals(64, summary.hits.get(0).sha256.length());
        assertEquals(3, summary.bookCounts.size());
        assertEquals(0, summary.bookCounts.get(2).matchingPassages);
        try {
            summary.hits.clear();
            fail("Mutable evidence was accepted");
        } catch (UnsupportedOperationException expected) { /* Snapshot. */ }
    }

    @Test public void equalCoverageUsesStableBookOrderingWithoutInventedSources()
            throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("stable"));
        final KnowledgeBookStore.Book z = importMd(store, "Z.md", "# Z\nЭнергия.");
        final KnowledgeBookStore.Book a = importMd(store, "A.md", "# A\nЭнергия.");
        final KnowledgeBookLibraryQuestionEvidence.Summary summary =
                KnowledgeBookLibraryQuestionEvidence.find(store, Arrays.asList(z, a),
                        "энергия");
        assertEquals("A.md", summary.hits.get(0).book.title);
        assertEquals("Z.md", summary.hits.get(1).book.title);
        assertEquals(2, summary.totalMatchingPassages);
    }

    @Test public void damagedSourceAndInvalidInputsRejectEntireOverview() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("tamper"));
        final KnowledgeBookStore.Book valid = importMd(store, "A.md", "Энергия.");
        final KnowledgeBookStore.Book damaged = importMd(store, "B.md", "Энергия и свет.");
        reject(store, Collections.emptyList(), "энергия");
        reject(store, Arrays.asList(valid, valid), "энергия");
        reject(store, Collections.singletonList(valid), "Что и как?");
        final List<KnowledgeBookStore.Book> tooMany = new ArrayList<>();
        for (int i = 0; i <= KnowledgeBookLibraryQuestionEvidence.MAX_BOOKS; i++) {
            tooMany.add(valid);
        }
        reject(store, tooMany, "энергия");
        try (FileOutputStream output = new FileOutputStream(damaged.file, true)) {
            output.write(" подмена".getBytes(StandardCharsets.UTF_8));
        }
        reject(store, Arrays.asList(valid, damaged), "энергия");
    }

    @Test public void cancellationCannotPublishPartialResults() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("cancel"));
        final KnowledgeBookStore.Book book = importMd(store, "A.md", "Энергия.");
        Thread.currentThread().interrupt();
        try {
            reject(store, Collections.singletonList(book), "энергия");
        } finally {
            Thread.interrupted();
        }
    }

    private static KnowledgeBookStore.Book importMd(final KnowledgeBookStore store,
                                                     final String name, final String body)
            throws IOException {
        return store.importBook(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                name);
    }

    private static void reject(final KnowledgeBookStore store,
                               final List<KnowledgeBookStore.Book> books,
                               final String question) throws Exception {
        try {
            KnowledgeBookLibraryQuestionEvidence.find(store, books, question);
            fail("Invalid library question was accepted");
        } catch (IOException expected) { /* No partial evidence. */ }
    }
}
