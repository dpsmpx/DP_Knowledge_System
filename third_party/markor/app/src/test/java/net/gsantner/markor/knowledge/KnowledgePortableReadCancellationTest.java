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
        assertEquals(KnowledgePortablePackageBinding.digest(verified),
                KnowledgePortablePackageBinding.digest(verified, () -> true));
        int[] calls = {0};
        try {
            KnowledgePortablePackageBinding.digest(verified, () -> ++calls[0] < 3);
            fail("Revoked manifest digest accepted");
        } catch (IOException expected) { }
        assertEquals(3, calls[0]);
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
