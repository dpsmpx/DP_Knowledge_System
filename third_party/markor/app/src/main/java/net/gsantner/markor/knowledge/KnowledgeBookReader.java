/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;

/** Format router keeps the non-PDF extractors usable in pure JVM tests. */
public final class KnowledgeBookReader {
    private KnowledgeBookReader() { }

    public static KnowledgeBookText.Result extract(final File source, final String extension)
            throws IOException {
        return "pdf".equals(extension)
                ? KnowledgePdfText.extract(source) : KnowledgeBookText.extract(source, extension);
    }
}
