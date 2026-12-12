/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

/** Compare the streaming parser to the original split-based metadata contract. */
public final class KnowledgeMarkdownMetadataParityTest {
    private static void check(final String text) {
        final KnowledgeMarkdownMetadataReference.Parsed old =
                KnowledgeMarkdownMetadataReference.parse("folder/note.md", text);
        final KnowledgeMarkdownMetadata.Parsed now =
                KnowledgeMarkdownMetadata.parse("folder/note.md", text);
        assertEquals(old.title, now.title);
        assertEquals(old.possibleLinks, now.possibleLinks);
        assertSame(text, now.searchableText);
    }

    @Test public void streamingParserPreservesMetadata() {
        final String[] fixed = {"", "\r", "\r\n", "\n",
                "---\r\n# hidden\r\n...\r\n# Visible\n[[X]]",
                "# Hi\r\r\n[[a]]", "\n---\n# title\n", "\r---\r\n",
                "# Heading\n[[x]] [y](z.md)"};
        for (final String text : fixed) check(text);
        // Keep routine JVM parity inexpensive; the full-size fixture is opt-in.
        final StringBuilder dense = new StringBuilder(20_000);
        for (int i = 0; i < 10_000; i++) dense.append("x\n");
        check(dense.toString());
        final Random rng = new Random(42);
        final String[] lines = {"---", "...", "# Heading #", "## другое 😀",
                "[[A#B|C]]", "[label](<folder/target.md>)", "~~~", "```java",
                "%% [[hidden]]", "  ", "\u0000", "\r", "# X\u2028Y",
                "[[x]] [link](y.md) [[X]]", "[z](https://example.com)",
                "[[./p\\q.markdown]]"};
        for (int i = 0; i < 2000; i++) {
            final StringBuilder out = new StringBuilder();
            final int count = rng.nextInt(200);
            for (int j = 0; j < count; j++) {
                out.append(lines[rng.nextInt(lines.length)]);
                if (rng.nextBoolean()) out.append('\r');
                if (j < count - 1 || rng.nextBoolean()) out.append('\n');
            }
            check(out.toString());
        }
    }
}
