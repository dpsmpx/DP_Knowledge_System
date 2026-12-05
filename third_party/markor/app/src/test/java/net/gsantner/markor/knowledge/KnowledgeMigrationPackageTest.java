/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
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


    @Test
    public void portableJournalRoundTripRequiresExplicitVersionAndFreshConfirmedRoot() throws Exception {
        final File journal = file("journal.jsonl", "synthetic journal bytes, not a valid chain");
        final File note = file("note.md", "# Synthetic");
        final List<KnowledgeMigrationPackage.Source> sources = Arrays.asList(
                new KnowledgeMigrationPackage.Source(KnowledgeMigrationPackage.PORTABLE_JOURNAL, journal, "open"),
                new KnowledgeMigrationPackage.Source("notebook/note.md", note, "open"));
        final byte[] prefs = portableSettings();
        final char[] password = "correct long phrase".toCharArray();
        try {
            KnowledgeMigrationPackage.write(new ByteArrayOutputStream(), sources, prefs, password, null);
            fail("v1 cannot contain a portable journal");
        } catch (java.io.IOException expected) { }
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        KnowledgeMigrationPackage.writePortableWorkspace(output, sources, prefs, password, null);
        final KnowledgeMigrationPackage.Verified verified = KnowledgeMigrationPackage.stageAndVerify(
                new ByteArrayInputStream(output.toByteArray()), new File(temp.getRoot(), "portable-stage"),
                password, null);
        assertEquals(KnowledgeMigrationPackage.WORKSPACE_FORMAT, verified.format);
        assertEquals(0, verified.settingsGroups);
        assertEquals(0, verified.settingsEntries);
        final File base = temp.newFolder("private");
        final File a = temp.newFolder("vault-a");
        final File b = temp.newFolder("vault-b");
        final String key = KnowledgeWorkspaceRoute.rootKey(a);
        final KnowledgePortableWorkspacePlan plan =
                KnowledgePortableWorkspacePlan.inspect(verified, base, a, key, KnowledgeWorkspaceOperations.selectionEpoch());
        assertEquals(KnowledgeWorkspaceRoute.inspect(base, a).workspace.getAbsolutePath(), plan.workspace);
        assertEquals(0, base.list().length);
        plan.recheck(verified, base, a);
        final long original = KnowledgeWorkspaceOperations.selectionEpoch();
        final java.util.concurrent.atomic.AtomicReference<File> selected =
                new java.util.concurrent.atomic.AtomicReference<>(a);
        assertTrue(KnowledgeWorkspaceOperations.changeSelectedRoot(a, original, b,
                selected::get, () -> true, selected::set));
        assertTrue(KnowledgeWorkspaceOperations.changeSelectedRoot(b,
                KnowledgeWorkspaceOperations.selectionEpoch(), a, selected::get, () -> true, selected::set));
        try {
            plan.recheck(verified, base, a);
            fail("Old portable plan must not revive");
        } catch (IOException expected) { }
        try {
            KnowledgePortableWorkspacePlan.inspect(verified, base, a, key, original);
            fail("Old root confirmation must not create a plan");
        } catch (IOException expected) { }
        final KnowledgePortableWorkspacePlan fresh =
                KnowledgePortableWorkspacePlan.inspect(verified, base, a, key, KnowledgeWorkspaceOperations.selectionEpoch());
        fresh.recheck(verified, base, a);
        try {
            fresh.recheck(verified, base, b);
            fail("destination substitution accepted");
        } catch (java.io.IOException expected) { }
        assertTrue(new File(plan.workspace).mkdirs());
        try {
            fresh.recheck(verified, base, a);
            fail("existing workspace accepted");
        } catch (java.io.IOException expected) { }
    }

    @Test
    public void portableCodecRejectsMissingJournalAndRawWorkspace() throws Exception {
        final File file = file("raw.jsonl", "synthetic");
        final KnowledgeMigrationPackage.Source raw = new KnowledgeMigrationPackage.Source(
                "nobackup/knowledge_workspace_v1/data/formal/journal.jsonl", file, "open");
        final KnowledgeMigrationPackage.Source journal = new KnowledgeMigrationPackage.Source(
                KnowledgeMigrationPackage.PORTABLE_JOURNAL, file, "open");
        final byte[] prefs = portableSettings();
        final char[] password = "correct long phrase".toCharArray();
        for (List<KnowledgeMigrationPackage.Source> sources : Arrays.asList(
                Arrays.asList(raw), Arrays.asList(journal, raw), Arrays.asList(journal, journal))) {
            try {
                KnowledgeMigrationPackage.writePortableWorkspace(new ByteArrayOutputStream(), sources,
                        prefs, password, null);
                fail("ambiguous workspace archive accepted");
            } catch (java.io.IOException expected) { }
        }
        try {
            KnowledgeWorkspaceMigrationGuard.requirePortablePath(KnowledgeMigrationPackage.PORTABLE_JOURNAL);
            fail("legacy restore accepts unmapped portable journal");
        } catch (java.io.IOException expected) { }
    }

    @Test
    public void portablePlanRejectsChangedStagedJournal() throws Exception {
        final File journal = file("changed.jsonl", "original");
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final char[] password = "correct long phrase".toCharArray();
        KnowledgeMigrationPackage.writePortableWorkspace(output, Arrays.asList(
                new KnowledgeMigrationPackage.Source(KnowledgeMigrationPackage.PORTABLE_JOURNAL,
                        journal, "open")), portableSettings(), password, null);
        final KnowledgeMigrationPackage.Verified verified = KnowledgeMigrationPackage.stageAndVerify(
                new ByteArrayInputStream(output.toByteArray()), new File(temp.getRoot(), "changed-stage"),
                password, null);
        final File base = temp.newFolder("private");
        final File root = temp.newFolder("vault");
        final String key = KnowledgeWorkspaceRoute.rootKey(root);
        final KnowledgePortableWorkspacePlan plan =
                KnowledgePortableWorkspacePlan.inspect(verified, base, root, key, KnowledgeWorkspaceOperations.selectionEpoch());
        final KnowledgeMigrationPackage.Entry entry = verified.entries.stream()
                .filter(item -> KnowledgeMigrationPackage.PORTABLE_JOURNAL.equals(item.path)).findFirst().get();
        try (FileOutputStream stream = new FileOutputStream(verified.stagedFile(entry))) {
            stream.write("modified".getBytes(StandardCharsets.UTF_8));
        }
        try {
            plan.recheck(verified, base, root);
            fail("same-length changed journal accepted");
        } catch (java.io.IOException expected) { }
        assertEquals(0, base.list().length);
    }

    @Test public void v2RejectsAuthenticatedButInvalidSettings() throws Exception {
        final File journal = file("typed.jsonl", "synthetic");
        final char[] password = "correct long phrase".toCharArray();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        KnowledgeMigrationPackage.writePortableWorkspace(out, Arrays.asList(
                new KnowledgeMigrationPackage.Source(KnowledgeMigrationPackage.PORTABLE_JOURNAL,
                        journal, "open")),
                "{\"format\":\"dpks-preferences-v1\",\"groups\":{\"demo\":{\"x\":{\"type\":\"bool\",\"value\":\"true\"}}}}"
                        .getBytes(StandardCharsets.UTF_8), password, null);
        try {
            KnowledgeMigrationPackage.stageAndVerify(new ByteArrayInputStream(out.toByteArray()),
                    new File(temp.getRoot(), "bad-settings"), password, null);
            fail("Coerced boolean accepted");
        } catch (IOException expected) { }
    }

    private static byte[] portableSettings() {
        return "{\"format\":\"dpks-preferences-v1\",\"groups\":{}}".getBytes(StandardCharsets.UTF_8);
    }

    private File file(final String name, final String content) throws Exception {
        final File result = temp.newFile(name);
        try (FileOutputStream output = new FileOutputStream(result)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return result;
    }
}
