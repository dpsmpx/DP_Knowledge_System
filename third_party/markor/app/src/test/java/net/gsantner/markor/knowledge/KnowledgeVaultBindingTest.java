package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNoException;

public class KnowledgeVaultBindingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void capturesAndComparesCanonicalRoots() throws Exception {
        final File first = temporary.newFolder("first");
        final File second = temporary.newFolder("second");
        final File root = KnowledgeVaultBinding.capture(first);
        assertEquals(first.getCanonicalFile(), root);
        assertTrue(KnowledgeVaultBinding.matches(root, new File(first, ".")));
        assertFalse(KnowledgeVaultBinding.matches(root, second));
        assertFalse(KnowledgeVaultBinding.matches(root, null));
        assertFalse(KnowledgeVaultBinding.matches(null, first));
        assertNull(KnowledgeVaultBinding.capture(null));
    }

    @Test public void changedAliasDoesNotChangeCapturedIdentity() throws Exception {
        final File first = temporary.newFolder("first");
        final File second = temporary.newFolder("second");
        final File alias = new File(temporary.getRoot(), "alias");
        try {
            Files.createSymbolicLink(alias.toPath(), first.toPath());
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException unavailable) {
            assumeNoException(unavailable);
        }
        final File root = KnowledgeVaultBinding.capture(alias);
        assertTrue(KnowledgeVaultBinding.matches(root, alias));
        Files.delete(alias.toPath());
        Files.createSymbolicLink(alias.toPath(), second.toPath());
        assertFalse(KnowledgeVaultBinding.matches(root, alias));
        assertTrue(KnowledgeVaultBinding.matches(root, first));
    }
}
