/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

public class KnowledgeEditorRouteTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void existingMarkdownOnlyWithinCanonicalVault() throws Exception {
        final File root = temporary.newFolder("vault");
        final File nested = new File(root, "nested");
        assertTrue(nested.mkdir());
        final File md = new File(nested, "note.MD");
        final File markdown = new File(root, "note.markdown");
        final File text = new File(root, "note.txt");
        assertTrue(md.createNewFile());
        assertTrue(markdown.createNewFile());
        assertTrue(text.createNewFile());
        assertTrue(KnowledgeEditorRoute.isSharedVaultMarkdown(root, md));
        assertTrue(KnowledgeEditorRoute.isSharedVaultMarkdown(root, markdown));
        assertTrue(KnowledgeEditorRoute.isSharedVaultMarkdown(root, new File(nested, "../note.markdown")));
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(root, text));
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(root, new File(root, "missing.md")));
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(root, nested));
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(null, md));
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(root, null));
        final File sibling = temporary.newFolder("vault-other");
        final File outside = new File(sibling, "outside.md");
        assertTrue(outside.createNewFile());
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(root, outside));
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(root, new File(root, "../vault-other/outside.md")));
    }

    @Test public void symlinkOutsideVaultDoesNotSwitchEditor() throws Exception {
        final File root = temporary.newFolder("vault");
        final File outside = temporary.newFile("outside.md");
        final File link = new File(root, "alias.md");
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath());
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException unavailable) {
            assumeNoException(unavailable);
        }
        assertFalse(KnowledgeEditorRoute.isSharedVaultMarkdown(root, link));
    }
}
