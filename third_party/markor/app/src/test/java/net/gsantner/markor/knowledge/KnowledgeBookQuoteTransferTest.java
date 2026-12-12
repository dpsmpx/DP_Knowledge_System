/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;

import static org.junit.Assert.*;

public class KnowledgeBookQuoteTransferTest {
    @Test public void intentTokenIsOpaqueAndConsumeIsSingleUse() throws Exception {
        final byte[] source = "Личная цитата".getBytes(StandardCharsets.UTF_8);
        final String token = KnowledgeBookQuoteTransfer.stage("quote.md", source);
        source[0] = 0;
        assertFalse(token.contains("Личная"));
        assertNull(KnowledgeBookQuoteTransfer.consume("invalid"));
        final KnowledgeBookQuoteTransfer.Pending note = KnowledgeBookQuoteTransfer.consume(token);
        assertNotNull(note);
        assertEquals("quote.md", note.name);
        assertEquals("Личная цитата", new String(note.markdown, StandardCharsets.UTF_8));
        assertNull(KnowledgeBookQuoteTransfer.consume(token));
        note.clear();
        for (final byte item : note.markdown) assertEquals(0, item);
    }

    @Test public void cancellationAndReplacementNeverLeakOldQuote() throws Exception {
        final String first = KnowledgeBookQuoteTransfer.stage("one.md", new byte[]{1});
        final String next = KnowledgeBookQuoteTransfer.stage("two.md", new byte[]{2});
        assertNull(KnowledgeBookQuoteTransfer.consume(first));
        KnowledgeBookQuoteTransfer.cancel(next);
        assertNull(KnowledgeBookQuoteTransfer.consume(next));
        try {
            KnowledgeBookQuoteTransfer.stage("../bad.md", new byte[]{1});
            fail("Unsafe path accepted");
        } catch (IOException expected) { /* rejected */ }
    }

    @Test public void existingPrivateNoteIsNeverReplaced() throws Exception {
        final HashSet<String> used = new HashSet<>(Arrays.asList(
                "quote.md", "quote-2.md"));
        assertEquals("quote-3.md", KnowledgeBookQuoteTransfer.availableName("quote.md", used));
        assertEquals("new.md", KnowledgeBookQuoteTransfer.availableName("new.md", used));
    }
}
