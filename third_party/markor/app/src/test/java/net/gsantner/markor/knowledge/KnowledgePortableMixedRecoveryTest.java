/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

/** Real archive authentication and mixed file-phase primitives; synthetic only. */
public class KnowledgePortableMixedRecoveryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File root, base, marker, installed;
    private String rootKey, journalSha, packageSha;
    private long epoch;
    private byte[] archive, markerBytes, journalBytes;
    private final Map<String, File> roots = new HashMap<>();
    private final Map<String, byte[]> sourceBytes = new HashMap<>();
    private final List<KnowledgeMigrationPackage.Source> sources = new ArrayList<>();
    private final char[] password = "synthetic migration password".toCharArray();

    private static final KnowledgePortableFileInstall.ExclusiveWriter WRITER = (target, copy) -> {
        try (OutputStream out = Files.newOutputStream(target.toPath(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            copy.to(out);
        }
    };

    private void add(String path, String kind, String data) throws IOException {
        File file = temp.newFile();
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        Files.write(file.toPath(), bytes);
        sourceBytes.put(path, bytes);
        sources.add(new KnowledgeMigrationPackage.Source(path, file, kind));
    }

    private KnowledgeMigrationPackage.Verified stage(String name) throws Exception {
        return KnowledgeMigrationPackage.stageAndVerify(new ByteArrayInputStream(archive),
                new File(temp.getRoot(), name), password, null);
    }

    private KnowledgeMigrationPackage.Verified fixture() throws Exception {
        root = temp.newFolder("notebook").getCanonicalFile();
        base = temp.newFolder("private").getCanonicalFile();
        roots.put("files", temp.newFolder("files").getCanonicalFile());
        roots.put("trained", new File(roots.get("files"), KnowledgeMigrationInventory.TRAINED_DIR));
        roots.put("databases", new File(base, "db"));
        add(KnowledgeMigrationPackage.PORTABLE_JOURNAL, "open", "synthetic journal fixture");
        add("notebook/a.md", "open", "first note");
        add("notebook/b.md", "open", "second note");
        add("files/config.bin", "open", "private fixture");
        add("trained/personal.bin", "trained", "synthetic weights");
        add("databases/demo.db", "open", "deferred fixture");
        byte[] prefs = ("{\"format\":\"dpks-preferences-v1\",\"groups\":{\"app\":{"
                + "\"pref_key__editor_font_size\":{\"type\":\"int\",\"value\":18}}}}")
                .getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        KnowledgeMigrationPackage.writePortableWorkspace(output, sources, prefs, password, null);
        archive = output.toByteArray();
        KnowledgeMigrationPackage.Verified verified = stage("stage-one");
        rootKey = KnowledgeWorkspaceRoute.rootKey(root);
        epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        packageSha = KnowledgePortablePackageBinding.digest(verified);
        KnowledgePortableWorkspacePlan fresh = KnowledgePortableWorkspacePlan.inspect(
                verified, base, root, rootKey, epoch);
        journalSha = fresh.journalSha256;
        File scoped = new File(fresh.workspace);
        installed = new File(scoped, "data/formal/journal.jsonl");
        assertTrue(installed.getParentFile().mkdirs());
        journalBytes = sourceBytes.get(KnowledgeMigrationPackage.PORTABLE_JOURNAL);
        Files.write(installed.toPath(), journalBytes);
        marker = new File(scoped.getParentFile(), scoped.getName() + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        markerBytes = ("v2:" + journalSha + ":" + packageSha).getBytes(StandardCharsets.US_ASCII);
        Files.write(marker.toPath(), markerBytes);
        return verified;
    }

    private void pending(KnowledgeMigrationPackage.Verified verified) throws IOException {
        assertEquals(packageSha, KnowledgePortablePackageBinding.digest(verified));
        assertFalse(KnowledgePortableWorkspacePlan.inspectPending(
                verified, base, root, rootKey, epoch).missingJournal);
        assertEquals(KnowledgeWorkspaceRoute.Status.RESTORE_PENDING,
                KnowledgeWorkspaceRoute.inspect(base, root).status);
        assertArrayEquals(markerBytes, Files.readAllBytes(marker.toPath()));
        assertArrayEquals(journalBytes, Files.readAllBytes(installed.toPath()));
    }

    private KnowledgePortableRestoreFiles.Result install(KnowledgeMigrationPackage.Verified verified,
            KnowledgePortableFileInstall.ExclusiveWriter writer) throws IOException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            pending(verified);
            KnowledgePortableNotebookPlan notebook = KnowledgePortableNotebookPlan.inspect(verified, root, () -> true);
            KnowledgePortablePrivatePlan data = KnowledgePortablePrivatePlan.inspect(verified, root, roots::get, () -> true);
            return KnowledgePortableRestoreFiles.installPlanned(verified, root, notebook, data, () -> true,
                    () -> KnowledgePortableRestoreFiles.requireMarker(marker, journalSha, packageSha), writer);
        }
    }

    private void complete(KnowledgeMigrationPackage.Verified verified, boolean acknowledge) throws IOException {
        KnowledgePortableRestoreFinish.requireComplete(
                KnowledgePortableNotebookPlan.inspect(verified, root, () -> true),
                KnowledgePortablePrivatePlan.inspect(verified, root, roots::get, () -> true), acknowledge);
    }

    private interface Checked { void run() throws Exception; }
    private static void refuses(Checked work) throws Exception {
        try { work.run(); fail("Expected refusal"); } catch (IOException expected) { }
    }

    @Test public void authenticatedMixedPackageSurvivesPartialWriteAndExplicitRetry() throws Exception {
        KnowledgeMigrationPackage.Verified first = fixture();
        File a = new File(root, "a.md"), b = new File(root, "b.md");
        File privateFile = new File(roots.get("files"), "config.bin");
        File trained = new File(roots.get("trained"), "personal.bin");
        int[] writes = {0};
        refuses(() -> install(first, (target, copy) -> {
            writes[0]++;
            if (target.equals(b)) {
                Files.write(target.toPath(), new byte[]{42}, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                throw new IOException("Injected interruption after exclusive create");
            }
            WRITER.write(target, copy);
        }));
        assertEquals(2, writes[0]);
        assertArrayEquals(sourceBytes.get("notebook/a.md"), Files.readAllBytes(a.toPath()));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(b.toPath()));
        assertFalse(privateFile.exists());
        assertFalse(trained.exists());
        pending(first);
        refuses(() -> complete(first, true));

        // Reauthenticate the same archive into a new staging directory.
        KnowledgeMigrationPackage.Verified retry = stage("stage-two");
        pending(retry);
        refuses(() -> install(retry, (target, copy) -> fail("Conflict must block before writing")));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(b.toPath()));
        assertFalse(privateFile.exists());
        // Test operator explicitly resolves the synthetic conflict, never the importer.
        assertTrue(b.delete());
        KnowledgePortableRestoreFiles.Result result = install(retry, WRITER);
        assertEquals(3, result.written);
        assertEquals(1, result.retained);
        assertEquals(1, result.deferredDatabaseFiles);
        assertEquals(1, result.deferredSettingsEntries);
        assertArrayEquals(sourceBytes.get("notebook/b.md"), Files.readAllBytes(b.toPath()));
        assertArrayEquals(sourceBytes.get("files/config.bin"), Files.readAllBytes(privateFile.toPath()));
        assertArrayEquals(sourceBytes.get("trained/personal.bin"), Files.readAllBytes(trained.toPath()));
        assertFalse(roots.get("databases").exists());
        refuses(() -> complete(retry, false));
        complete(retry, true);
        KnowledgePortableRestoreFiles.Result repeated = install(retry, (target, copy) -> fail("Identical files must be retained"));
        assertEquals(0, repeated.written);
        assertEquals(4, repeated.retained);
        pending(retry);
        for (KnowledgeMigrationPackage.Entry entry : retry.entries) {
            assertTrue(KnowledgePortableNotebookPlan.matches(retry.stagedFile(entry), entry, () -> true));
        }
    }
}
