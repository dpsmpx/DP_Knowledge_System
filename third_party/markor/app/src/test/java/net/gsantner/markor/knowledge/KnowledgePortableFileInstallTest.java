/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import static org.junit.Assert.*;

public class KnowledgePortableFileInstallTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final KnowledgePortableFileInstall.ExclusiveWriter WRITER = (target, copy) -> {
        try (OutputStream out = Files.newOutputStream(target.toPath(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            copy.to(out);
        }
    };

    private KnowledgeMigrationPackage.Entry entry(byte[] bytes) throws Exception {
        final StringBuilder sha = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            sha.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        }
        return new KnowledgeMigrationPackage.Entry("notebook/a.md", "open", bytes.length, sha.toString());
    }

    @Test public void writesMissingAndRetainsIdentical() throws Exception {
        final byte[] bytes = {1, 2, 3};
        final File source = temp.newFile("stage").getCanonicalFile();
        Files.write(source.toPath(), bytes);
        final File target = new File(temp.getRoot().getCanonicalFile(), "new/sub/a.md");
        assertTrue(KnowledgePortableFileInstall.install(source, target, entry(bytes), () -> true, WRITER));
        assertArrayEquals(bytes, Files.readAllBytes(target.toPath()));
        assertFalse(KnowledgePortableFileInstall.install(source, target, entry(bytes), () -> true, WRITER));
    }

    @Test public void neverReplacesConflictingTargetOrConcurrentCreation() throws Exception {
        final byte[] bytes = {1, 2, 3};
        final File source = temp.newFile("stage").getCanonicalFile();
        Files.write(source.toPath(), bytes);
        final File target = new File(temp.getRoot().getCanonicalFile(), "target");
        try {
            KnowledgePortableFileInstall.install(source, target, entry(bytes), () -> true, (file, copy) -> {
                Files.write(file.toPath(), new byte[]{9});
                WRITER.write(file, copy);
            });
            fail("Concurrent target overwritten");
        } catch (IOException expected) { }
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(target.toPath()));
        try {
            KnowledgePortableFileInstall.install(source, target, entry(bytes), () -> true, WRITER);
            fail("Conflicting target overwritten");
        } catch (IOException expected) { }
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(target.toPath()));
    }

    @Test public void partialWriteRetainedAndReadbackFailsClosed() throws Exception {
        final byte[] bytes = {1, 2, 3};
        final File source = temp.newFile("stage").getCanonicalFile();
        Files.write(source.toPath(), bytes);
        final File target = new File(temp.getRoot().getCanonicalFile(), "partial");
        try {
            KnowledgePortableFileInstall.install(source, target, entry(bytes), () -> true,
                    (file, copy) -> Files.write(file.toPath(), new byte[]{1}));
            fail("Partial readback accepted");
        } catch (IOException expected) { }
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(target.toPath()));
    }

    @Test public void changedStageAndDeniedAccessDoNotCreateTarget() throws Exception {
        final File source = temp.newFile("stage").getCanonicalFile();
        Files.write(source.toPath(), new byte[]{9});
        final File target = new File(temp.getRoot().getCanonicalFile(), "missing");
        for (boolean access : new boolean[]{true, false}) {
            try {
                KnowledgePortableFileInstall.install(source, target, entry(new byte[]{1}), () -> access, WRITER);
                fail("Unsafe publication");
            } catch (IOException expected) { }
            assertFalse(target.exists());
        }
    }

    @Test public void markerRequiresBothExactHashes() throws Exception {
        final File marker = temp.newFile("marker").getCanonicalFile();
        final String journal = new String(new char[64]).replace((char) 0, 'a');
        final String pack = new String(new char[64]).replace((char) 0, 'b');
        Files.write(marker.toPath(), ("v2:" + journal + ":" + pack).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        KnowledgePortableRestoreFiles.requireMarker(marker, journal, pack);
        try {
            KnowledgePortableRestoreFiles.requireMarker(marker, journal, journal);
            fail("Wrong package accepted");
        } catch (IOException expected) { }
    }
}
