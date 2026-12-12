/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Conservative internal editor routing, independent of Android intents.
 * Not an authorization check for reading or changing source contents. */
public final class KnowledgeEditorRoute {
    private KnowledgeEditorRoute() { }

    public static boolean isSharedVaultMarkdown(final File notebook, final File candidate) {
        if (notebook == null || candidate == null) return false;
        try {
            final File root = notebook.getCanonicalFile();
            final File target = candidate.getCanonicalFile();
            if (!root.isDirectory() || !target.isFile()) return false;
            final String rootPath = root.getPath();
            final String prefix = rootPath.endsWith(File.separator)
                    ? rootPath : rootPath + File.separator;
            final String path = target.getPath();
            final String lower = path.toLowerCase(Locale.ROOT);
            return path.startsWith(prefix)
                    && (lower.endsWith(".md") || lower.endsWith(".markdown"));
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }
}
