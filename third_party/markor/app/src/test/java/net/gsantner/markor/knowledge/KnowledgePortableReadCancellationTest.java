/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import static org.junit.Assert.*;

public class KnowledgePortableReadCancellationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void manifestDigestStopsOnRevokedAccess() throws Exception {
        String hash = new String(new char[64]).replace((char) 0, 'a');
        KnowledgeMigrationPackage.Verified verified = new KnowledgeMigrationPackage.Verified(
                new File("unused"), Arrays.asList(
                    new KnowledgeMigrationPackage.Entry("notebook/a.md", "open", 7, hash),
                    new KnowledgeMigrationPackage.Entry("notebook/b.md", "open", 8, hash)),
                0, KnowledgeMigrationPackage.WORKSPACE_FORMAT);
        int[] calls = {0};
        try {
            KnowledgePortablePackageBinding.digest(verified, () -> ++calls[0] < 5);
            fail("Revoked manifest digest accepted");
        } catch (IOException expected) { }
        assertEquals(5, calls[0]);
        // A cancelled cold calculation must not poison the subsequent result.
        assertEquals(KnowledgePortablePackageBinding.compute(verified, () -> true),
                KnowledgePortablePackageBinding.digest(verified, () -> true));
        try {
            KnowledgePortablePackageBinding.digest(verified, () -> false);
            fail("Revoked cached digest accepted");
        } catch (IOException expected) { }
    }

    @Test public void boundedJournalReaderRejectsLengthHashAndUtf8Changes() throws Exception {
        File file = temp.newFile();
        byte[] bytes = "synthetic journal".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(file.toPath(), bytes);
        String expected = hash(bytes);
        assertEquals("synthetic journal", KnowledgePortableJournalText.readSnapshot(file, bytes.length, expected));
        for (long size : new long[]{bytes.length - 1, bytes.length + 1}) {
            try {
                KnowledgePortableJournalText.readSnapshot(file, size, expected);
                fail("Wrong length accepted");
            } catch (IOException refused) { }
        }
        byte[] changed = bytes.clone();
        changed[0] ^= 1;
        Files.write(file.toPath(), changed);
        try {
            KnowledgePortableJournalText.readSnapshot(file, changed.length, expected);
            fail("Changed content accepted");
        } catch (IOException refused) { }
        byte[] malformed = {(byte) 0xc3, 0x28};
        Files.write(file.toPath(), malformed);
        try {
            KnowledgePortableJournalText.readSnapshot(file, malformed.length, hash(malformed));
            fail("Invalid UTF-8 accepted");
        } catch (IOException refused) { }
    }

    private static String hash(byte[] bytes) throws Exception {
        StringBuilder hash = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
            hash.append(String.format(Locale.ROOT, "%02x", b & 255));
        return hash.toString();
    }

    @Test public void journalReadStopsBetweenChunksWithoutChangingSource() throws Exception {
        File file = temp.newFile();
        byte[] bytes = new byte[32768];
        Arrays.fill(bytes, (byte) 'a');
        Files.write(file.toPath(), bytes);
        StringBuilder hash = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
            hash.append(String.format(Locale.ROOT, "%02x", b & 255));
        assertEquals(bytes.length, KnowledgePortableJournalText.readSnapshot(
                file, bytes.length, hash.toString(), () -> true).length());
        int[] calls = {0};
        try {
            KnowledgePortableJournalText.readSnapshot(file, bytes.length, hash.toString(), () -> ++calls[0] < 3);
            fail("Revoked journal read accepted");
        } catch (IOException expected) { }
        assertEquals(3, calls[0]);
        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
    }
}
