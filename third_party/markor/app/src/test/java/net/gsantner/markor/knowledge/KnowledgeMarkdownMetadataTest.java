/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.InterruptedIOException;
import java.util.Arrays;
import static org.junit.Assert.*;

public class KnowledgeMarkdownMetadataTest {
    @Test
    public void extractsTitlesAndCandidateLinksWithoutAssertingIdentity() {
        final String markdown = "---\ntags: [test]\n---\n# Sample Heading\n"
                + "[[Folder/Target#Section|label]] and [local](notes/Example.md)\n"
                + "[[Folder/Target]]";
        final KnowledgeMarkdownMetadata.Parsed p = KnowledgeMarkdownMetadata.parse("note.md", markdown);
        assertEquals("Sample Heading", p.title);
        assertEquals(Arrays.asList("folder/target", "notes/example"), p.possibleLinks);
        assertEquals(markdown, p.searchableText);
    }

    @Test
    public void neverTreatsCodeFencesAsLinks() {
        final KnowledgeMarkdownMetadata.Parsed p = KnowledgeMarkdownMetadata.parse(
                "folder/note.md", "~~~\n[[NotARealLink]]\n~~~\n[[RealLink]]");
        assertEquals(Arrays.asList("reallink"), p.possibleLinks);
        assertEquals("note", p.title);
    }

    @Test
    public void ignoresNetworkTargetsAndAnchors() {
        assertEquals("", KnowledgeMarkdownMetadata.linkKey("https://example.com/file.md"));
        assertEquals("", KnowledgeMarkdownMetadata.linkKey("#heading"));
        assertEquals("project/test", KnowledgeMarkdownMetadata.linkKey("./Project/Test.markdown#H"));
    }

    @Test
    public void longRelativePrefixesNormalizeWithoutRepeatedCopies() {
        final StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < 500000; i++) prefix.append("./");
        assertEquals("folder/target", KnowledgeMarkdownMetadata.linkKey(
                prefix.toString() + "Folder/Target.md#Heading"));
        assertEquals("", KnowledgeMarkdownMetadata.linkKey(prefix.toString()));
        assertEquals("../folder/note", KnowledgeMarkdownMetadata.linkKey("./../Folder/Note.md"));
    }

    @Test
    public void ftsQueryStopsAtEightCompleteTerms() {
        final String first = "ONE two ТРИ four five six seven eight";
        final String expected = "\"one\"* \"two\"* \"три\"* \"four\"* \"five\"* \"six\"* \"seven\"* \"eight\"*";
        assertEquals(expected, KnowledgeMarkdownMetadata.ftsQuery(first));
        final StringBuilder longQuery = new StringBuilder(first).append(' ');
        for (int i = 0; i < 200000; i++) longQuery.append("ignored ");
        assertEquals(expected, KnowledgeMarkdownMetadata.ftsQuery(longQuery.toString()));
        assertEquals("\"one\"* \"two\"*", KnowledgeMarkdownMetadata.ftsQuery("one, TWO"));
    }

    @Test
    public void cancellableMetadataPreservesResultsAndStopsWithinDenseInputs() throws Exception {
        final StringBuilder manyLines = new StringBuilder("# Title\n");
        final StringBuilder manyLinks = new StringBuilder("# Title\n");
        for (int i = 0; i < 2048; i++) {
            manyLines.append("plain line\n");
            manyLinks.append("[[target").append(i).append("]] ");
        }
        for (final String text : Arrays.asList(manyLines.toString(), manyLinks.toString())) {
            final KnowledgeMarkdownMetadata.Parsed original =
                    KnowledgeMarkdownMetadata.parse("note.md", text);
            final KnowledgeMarkdownMetadata.Parsed uninterrupted =
                    KnowledgeMarkdownMetadata.parse("note.md", text, () -> false);
            assertEquals(original.title, uninterrupted.title);
            assertEquals(original.possibleLinks, uninterrupted.possibleLinks);
            assertEquals(original.searchableText, uninterrupted.searchableText);
            final int[] checks = {0};
            try {
                KnowledgeMarkdownMetadata.parse("note.md", text, () -> ++checks[0] == 2);
                fail("Expected cooperative cancellation");
            } catch (InterruptedIOException expected) {
                assertEquals(2, checks[0]);
            }
        }
    }

    @Test
    public void impossibleLinkSuffixDoesNotDelayOrDiscardEarlierLinks() {
        final char[] chars = new char[1900000];
        Arrays.fill(chars, '[');
        final String suffix = new String(chars);
        final KnowledgeMarkdownMetadata.Parsed none =
                KnowledgeMarkdownMetadata.parse("note.md", suffix);
        assertTrue(none.possibleLinks.isEmpty());
        final String text = "[[Wiki]] [x](Local.md) " + suffix;
        final KnowledgeMarkdownMetadata.Parsed parsed =
                KnowledgeMarkdownMetadata.parse("note.md", text);
        assertEquals(Arrays.asList("wiki", "local"), parsed.possibleLinks);
        assertSame(text, parsed.searchableText);
        assertEquals(Arrays.asList("wiki", "with spaces", "named"),
                KnowledgeMarkdownMetadata.parse("note.md",
                        "[[Wiki#part|alias]] [x](<with spaces.md>) [y](named.md \"title\") ](")
                        .possibleLinks);
    }

    @Test
    public void nestedMalformedInlineLabelsSkipSharedFailedDestination() throws Exception {
        final char[] chars = new char[1900000];
        Arrays.fill(chars, '[');
        final String noise = new String(chars);
        for (final String suffix : Arrays.asList("]no [x](ok.md)",
                "](invalid title) [x](ok.md)")) {
            assertEquals(Arrays.asList("ok"),
                    KnowledgeMarkdownMetadata.parse("note.md", noise + suffix).possibleLinks);
        }
        assertEquals(Arrays.asList("first", "with spaces", "after"),
                KnowledgeMarkdownMetadata.parse("note.md",
                        "![nested [label](first.md) [x](<with spaces.md> \"title\") "
                                + "[bad](invalid title) [x](after.md)").possibleLinks);
        final StringBuilder manyRejected = new StringBuilder();
        for (int i = 0; i < 256; i++) manyRejected.append("[bad]no ");
        manyRejected.append("[x](ok.md)");
        try {
            KnowledgeMarkdownMetadata.parse("note.md", manyRejected.toString(), () -> true);
            fail("Expected cancellation while skipping failed labels");
        } catch (InterruptedIOException expected) {
            // Cancellation is also checked within a long malformed line.
        }
    }

    @Test
    public void searchSyntaxCannotInjectFtsOperators() {
        assertEquals("\"hello\"* \"or\"* \"world\"*", KnowledgeMarkdownMetadata.ftsQuery("hello OR world"));
        assertEquals("\"drop\"* \"table\"*", KnowledgeMarkdownMetadata.ftsQuery("DROP; TABLE"));
        assertEquals("", KnowledgeMarkdownMetadata.ftsQuery("!!!"));
    }

    @Test
    public void llmEvidenceSearchUsesEscapedRecallOrNotArbitraryFtsSyntax() {
        assertEquals("\"python*\" OR \"works*\" OR \"programming*\"",
                KnowledgeMarkdownMetadata.ftsEvidenceQuery("How python works in programming?"));
        assertEquals("\"drop*\" OR \"table*\"",
                KnowledgeMarkdownMetadata.ftsEvidenceQuery("DROP; TABLE"));
        assertEquals("", KnowledgeMarkdownMetadata.ftsEvidenceQuery(""));
    }

    @Test
    public void llmEvidenceSearchRejectsOverlongQuestionsBeforeTokenizing() {
        final int bound = KnowledgeMarkdownMetadata.MAX_EVIDENCE_QUESTION_CHARS;
        assertEquals(1200, bound);
        final String accepted = "amber" + new String(new char[bound - 5]).replace('\0', ' ');
        assertEquals("\"amber*\"",
                KnowledgeMarkdownMetadata.ftsEvidenceQuery(accepted));
        final String tooLong = accepted + "x";
        assertEquals("", KnowledgeMarkdownMetadata.ftsEvidenceQuery(tooLong));
        assertEquals("", KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery(tooLong));
        assertEquals(0, KnowledgeMarkdownMetadata.ftsEvidenceTerms(tooLong).size());
    }

    @Test
    public void naturalQuestionsPreferInformativeTermsAndSafeShortPhrases() {
        assertEquals("\"amber*\" OR \"violet*\"",
                KnowledgeMarkdownMetadata.ftsEvidenceQuery("Which amber violet?"));
        assertEquals("\"amber* violet*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("Which amber violet?"));
        assertEquals("\"синтез*\" OR \"память*\"",
                KnowledgeMarkdownMetadata.ftsEvidenceQuery("Какие синтез память?"));
        assertEquals("\"синтез* память*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("Какие синтез память?"));
        assertEquals("\"which*\"", KnowledgeMarkdownMetadata.ftsEvidenceQuery("Which?"));
        assertEquals("", KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("Which?"));
        assertEquals("", KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery(
                "alpha bravo charlie delta echo"));
        assertEquals("\"drop* table*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("DROP; TABLE"));
        assertEquals("\"amber* violet*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("Tell me about amber violet"));
        assertEquals("\"cobalt* willow*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("What do we know about cobalt willow?"));
        assertEquals("\"citrine* juniper*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("Please explain citrine juniper"));
        assertEquals("\"saffron* otter*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("Describe saffron otter"));
        assertEquals("\"память* синтез*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery(
                        "Расскажи, что известно про память синтез?"));
        assertEquals("\"information* theory*\"",
                KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery("information theory"));
        // Do not invent evidence for a question containing only filler terms.
        assertEquals("\"tell*\" OR \"about*\"",
                KnowledgeMarkdownMetadata.ftsEvidenceQuery("tell about"));
    }

    @Test
    public void titleEvidenceMatchesOnlyDistinctCompletePrefixWords() {
        final java.util.List<String> en = KnowledgeMarkdownMetadata.ftsEvidenceTerms(
                "Tell me about amber violet");
        assertEquals(2, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(
                "Violets related to amberlight", en));
        assertEquals(0, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(
                "chamber and ultraviolet", en));
        assertEquals(1, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(
                "Amber amber amber", en));
        assertEquals(2, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(
                "ПАМЯТЬ и СИНТЕЗ", KnowledgeMarkdownMetadata.ftsEvidenceTerms(
                        "Расскажи про память синтез")));
        assertEquals(0, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(null, en));
        assertEquals(0, KnowledgeMarkdownMetadata.titleEvidenceTermMatches("amber", null));
        assertEquals(0, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(
                new String(new char[255]).replace('\0', 'x') + "ambermore", en));
        assertEquals(1, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(
                new String(new char[250]).replace('\0', ' ') + "amber!", en));
        assertEquals(1, KnowledgeMarkdownMetadata.titleEvidenceTermMatches(
                "amberlight", Arrays.asList("amber", "amberl")));
    }
}
