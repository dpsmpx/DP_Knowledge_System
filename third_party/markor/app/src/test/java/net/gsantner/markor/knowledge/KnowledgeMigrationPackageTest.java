/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class KnowledgeMigrationPackageTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void mixedZipRoundTripAndTrainedModelsSurvive() throws Exception {
        final File note = file("hello.md", "# Секретная заметка");
        final File trained = file("personal.bin", "unique learned parameters");
        final File privateVault = file("private.dpksn", "opaque ciphertext, not decrypted");
        final List<KnowledgeMigrationPackage.Source> sources = Arrays.asList(
                new KnowledgeMigrationPackage.Source("notebook/Заметки/hello.md", note, "open"),
                new KnowledgeMigrationPackage.Source("trained/personal.bin", trained, "trained"),
                new KnowledgeMigrationPackage.Source(
                        "nobackup/dpks-private-notes-v1.dpksn", privateVault, "opaque"));
        final byte[] prefs = "{\"format\":\"test\",\"token\":\"private-api-key\"}"
                .getBytes(StandardCharsets.UTF_8);
        final char[] password = "migration long phrase".toCharArray();
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        KnowledgeMigrationPackage.write(output, sources, prefs, password, null);
        final byte[] archive = output.toByteArray();
        final String raw = new String(archive, StandardCharsets.ISO_8859_1);
        assertFalse("settings token not plaintext in ZIP", raw.contains("private-api-key"));
        assertTrue("open note remains visible", raw.contains("hello.md"));

        final KnowledgeMigrationPackage.Verified verified = KnowledgeMigrationPackage.stageAndVerify(
                new ByteArrayInputStream(archive), new File(temp.getRoot(), "stage"),
                password, null);
        assertEquals(4, verified.entries.size()); // 3 files + encrypted prefs
        assertTrue(verified.entries.stream().anyMatch(item -> "trained".equals(item.kind)));
        assertTrue(verified.entries.stream().anyMatch(item -> "opaque".equals(item.kind)));
        for (final KnowledgeMigrationPackage.Entry entry : verified.entries) {
            assertTrue(verified.stagedFile(entry).isFile());
        }
    }

    @Test
    public void wrongPasswordCannotAuthenticateManifest() throws Exception {
        final File note = file("safe.md", "notes");
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        KnowledgeMigrationPackage.write(output, Arrays.asList(
                new KnowledgeMigrationPackage.Source("notebook/safe.md", note, "open")),
                "encrypted settings".getBytes(StandardCharsets.UTF_8),
                "correct long phrase".toCharArray(), null);
        try {
            KnowledgeMigrationPackage.stageAndVerify(new ByteArrayInputStream(output.toByteArray()),
                    new File(temp.getRoot(), "wrong"), "wrong password".toCharArray(), null);
            fail("wrong password accepted");
        } catch (GeneralSecurityException expected) { /* GCM authentication */ }
    }

    @Test
    public void modifiedOpenPayloadRejectedEvenWithOriginalSignedManifest() throws Exception {
        final File note = file("original.md", "hello");
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        KnowledgeMigrationPackage.write(output, Arrays.asList(
                new KnowledgeMigrationPackage.Source("notebook/original.md", note, "open")),
                "encrypted settings".getBytes(StandardCharsets.UTF_8),
                "correct long phrase".toCharArray(), null);

        final ByteArrayOutputStream rewritten = new ByteArrayOutputStream();
        try (ZipInputStream input = new ZipInputStream(
                    new ByteArrayInputStream(output.toByteArray()), StandardCharsets.UTF_8);
             ZipOutputStream zip = new ZipOutputStream(rewritten, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                final ByteArrayOutputStream content = new ByteArrayOutputStream();
                final byte[] buffer = new byte[4096];
                int n;
                while ((n = input.read(buffer)) != -1) content.write(buffer, 0, n);
                zip.putNextEntry(new ZipEntry(entry.getName()));
                zip.write(entry.getName().equals("notebook/original.md")
                        ? "other".getBytes(StandardCharsets.UTF_8) : content.toByteArray());
                zip.closeEntry();
                input.closeEntry();
            }
        }
        try {
            KnowledgeMigrationPackage.stageAndVerify(
                    new ByteArrayInputStream(rewritten.toByteArray()),
                    new File(temp.getRoot(), "tampered"), "correct long phrase".toCharArray(), null);
            fail("tampered open payload accepted");
        } catch (java.io.IOException expected) { /* SHA-256 from authenticated manifest */ }
    }

    @Test
    public void zipSlipAndDownloadedModelRootRejected() throws Exception {
        assertFalse(KnowledgeMigrationPackage.validPath("notebook/../outside.md"));
        assertFalse(KnowledgeMigrationPackage.validPath("/absolute.md"));
        assertFalse(KnowledgeMigrationPackage.validPath("files\\escape.md"));
        assertFalse(KnowledgeMigrationPackage.validPath("notebook/fake\nname.md"));
        assertFalse(KnowledgeMigrationPackage.validPath("models/weights.gguf"));
        assertFalse(KnowledgeMigrationPackage.validPath("files/dpks-models-v1/a.gguf"));
        assertFalse(KnowledgeMigrationPackage.validPath("files/chaquopy/injected.py"));
        assertTrue(KnowledgeMigrationPackage.validPath("trained/weights.onnx"));
        final File source = file("model.gguf", "downloaded fake");
        try {
            new KnowledgeMigrationPackage.Source("files/dpks-models-v1/a.gguf",
                    source, "trained");
            fail("downloaded model shelf mislabeled as trained");
        } catch (java.io.IOException expected) { /* strict trained root */ }
    }

    private File file(final String name, final String content) throws Exception {
        final File result = temp.newFile(name);
        try (FileOutputStream output = new FileOutputStream(result)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return result;
    }
}
