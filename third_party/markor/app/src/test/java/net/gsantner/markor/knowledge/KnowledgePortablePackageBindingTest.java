/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgePortablePackageBindingTest {
    private static KnowledgeMigrationPackage.Entry entry(String path, String kind, long bytes, char hash) {
        final char[] chars = new char[64];
        Arrays.fill(chars, hash);
        return new KnowledgeMigrationPackage.Entry(path, kind, bytes, new String(chars));
    }

    private static String binding(KnowledgeMigrationPackage.Entry... entries) throws IOException {
        return KnowledgePortablePackageBinding.digest(new KnowledgeMigrationPackage.Verified(
                new File("unused"), Arrays.asList(entries), 0, KnowledgeMigrationPackage.WORKSPACE_FORMAT));
    }

    @Test public void stableOrderAndBindsAllPayloadMetadata() throws Exception {
        final KnowledgeMigrationPackage.Entry note = entry("notebook/a.md", "open", 7, 'a');
        final KnowledgeMigrationPackage.Entry journal = entry(KnowledgeMigrationPackage.PORTABLE_JOURNAL, "open", 11, 'b');
        final KnowledgeMigrationPackage.Entry prefs = entry(KnowledgeMigrationPackage.PREFS, "encrypted", 99, 'c');
        final String digest = binding(note, journal, prefs);
        assertEquals(64, digest.length());
        assertEquals(digest, binding(prefs, note, journal));
        assertNotEquals(digest, binding(note, journal, entry(KnowledgeMigrationPackage.PREFS, "encrypted", 99, 'd')));
        assertNotEquals(digest, binding(entry("notebook/b.md", "open", 7, 'a'), journal, prefs));
        assertNotEquals(digest, binding(entry("notebook/a.md", "open", 8, 'a'), journal, prefs));
    }

    @Test public void cachedBindingIsPerImmutableVerifiedInstance() throws Exception {
        KnowledgeMigrationPackage.Entry note = entry("notebook/a.md", "open", 7, 'a');
        java.util.ArrayList<KnowledgeMigrationPackage.Entry> original = new java.util.ArrayList<>();
        original.add(note);
        KnowledgeMigrationPackage.Verified verified = new KnowledgeMigrationPackage.Verified(
                new File("unused"), original, 7, KnowledgeMigrationPackage.WORKSPACE_FORMAT);
        String first = KnowledgePortablePackageBinding.digest(verified);
        original.add(entry("notebook/b.md", "open", 8, 'b'));
        int[] calls = {0};
        assertSame(first, KnowledgePortablePackageBinding.digest(verified, () -> {
            calls[0]++;
            return true;
        }));
        assertEquals(3, calls[0]); // access checked, no repeat manifest loop
        assertEquals(1, verified.entries.size());
        assertNotEquals(first, KnowledgePortablePackageBinding.digest(new KnowledgeMigrationPackage.Verified(
                new File("unused"), original, 15, KnowledgeMigrationPackage.WORKSPACE_FORMAT)));
        try {
            verified.entries.add(note);
            fail("Manifest became mutable");
        } catch (UnsupportedOperationException expected) { }
    }

    @Test public void duplicatePathsRejected() throws Exception {
        final KnowledgeMigrationPackage.Entry note = entry("notebook/a.md", "open", 7, 'a');
        try { binding(note, note); fail("Duplicate accepted"); } catch (IOException expected) { }
    }
}
