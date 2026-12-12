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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import java.security.GeneralSecurityException;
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
        addBytes(path, kind, data.getBytes(StandardCharsets.UTF_8));
    }

    private void addBytes(String path, String kind, byte[] bytes) throws IOException {
        File file = temp.newFile();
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
        return install(verified, () -> true, writer);
    }

    private KnowledgePortableRestoreFiles.Result install(KnowledgeMigrationPackage.Verified verified,
            KnowledgeWorkspaceOperations.Access access,
            KnowledgePortableFileInstall.ExclusiveWriter writer) throws IOException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            pending(verified);
            KnowledgePortableNotebookPlan notebook = KnowledgePortableNotebookPlan.inspect(verified, root, access);
            KnowledgePortablePrivatePlan data = KnowledgePortablePrivatePlan.inspect(verified, root, roots::get, access);
            return KnowledgePortableRestoreFiles.installPlanned(verified, root, notebook, data, access,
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

    @Test public void detachedSqliteJournalsStayDeferredAcrossReauthentication() throws Exception {
        addBytes("files/part1", "open", java.nio.ByteBuffer.allocate(32)
                .putInt(0x377f0682).putInt(3007000).putInt(4096).array());
        addBytes("files/part2.bin", "open", java.nio.ByteBuffer.allocate(512)
                .putLong(0xd9d505f920a163d7L).array());
        KnowledgeMigrationPackage.Verified first = fixture();
        KnowledgePortableRestoreFiles.Result result = install(first, WRITER);
        assertEquals(4, result.written);
        assertEquals(3, result.deferredDatabaseFiles);
        assertArrayEquals(sourceBytes.get("notebook/a.md"), Files.readAllBytes(new File(root, "a.md").toPath()));
        assertArrayEquals(sourceBytes.get("files/config.bin"),
                Files.readAllBytes(new File(roots.get("files"), "config.bin").toPath()));
        KnowledgeMigrationPackage.Verified retry = stage("stage-two");
        KnowledgePortableRestoreFiles.Result again = install(retry,
                (target, copy) -> fail("No journal or repeated copy allowed"));
        assertEquals(0, again.written);
        assertEquals(4, again.retained);
        assertEquals(3, again.deferredDatabaseFiles);
        assertFalse(new File(roots.get("files"), "part1").exists());
        assertFalse(new File(roots.get("files"), "part2.bin").exists());
        refuses(() -> complete(retry, false));
        complete(retry, true);
        pending(retry);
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

    private void onlyFirstNotePublished() throws IOException {
        assertArrayEquals(sourceBytes.get("notebook/a.md"),
                Files.readAllBytes(new File(root, "a.md").toPath()));
        assertFalse(new File(root, "b.md").exists());
        assertFalse(new File(roots.get("files"), "config.bin").exists());
        assertFalse(new File(roots.get("trained"), "personal.bin").exists());
        assertFalse(roots.get("databases").exists());
        assertArrayEquals(journalBytes, Files.readAllBytes(installed.toPath()));
    }

    private void assertResume(KnowledgeMigrationPackage.Verified verified) throws Exception {
        pending(verified);
        refuses(() -> complete(verified, true));
        KnowledgePortableRestoreFiles.Result result = install(verified, WRITER);
        assertEquals(3, result.written);
        assertEquals(1, result.retained);
        assertEquals(1, result.deferredDatabaseFiles);
        assertEquals(1, result.deferredSettingsEntries);
        refuses(() -> complete(verified, false));
        complete(verified, true);
        pending(verified);
        assertFalse(roots.get("databases").exists());
    }

    @Test public void revokingAccessAfterFirstPublicationStopsAllRemainingCopies() throws Exception {
        KnowledgeMigrationPackage.Verified verified = fixture();
        AtomicBoolean allowed = new AtomicBoolean(true);
        int[] writes = {0};
        refuses(() -> install(verified, allowed::get, (target, copy) -> {
            writes[0]++;
            assertEquals("a.md", target.getName());
            WRITER.write(target, copy);
            // Complete first file, then revoke the operation before readback.
            allowed.set(false);
        }));
        assertEquals(1, writes[0]);
        onlyFirstNotePublished();
        pending(verified);
        refuses(() -> install(verified, allowed::get, (target, copy) ->
                fail("Revoked access must not enter the writer")));
        // Fresh access + independently authenticated restaging.
        assertResume(stage("after-access-revoked"));
    }

    @Test public void markerSubstitutionBetweenCopiesRequiresFreshConfirmedIdentity() throws Exception {
        KnowledgeMigrationPackage.Verified verified = fixture();
        byte[] replacement = markerBytes.clone();
        replacement[replacement.length - 1] = (byte) (
                replacement[replacement.length - 1] == '0' ? '1' : '0');
        int[] writes = {0};
        refuses(() -> install(verified, (target, copy) -> {
            writes[0]++;
            assertEquals("a.md", target.getName());
            WRITER.write(target, copy);
            Files.write(marker.toPath(), replacement);
        }));
        assertEquals(1, writes[0]);
        onlyFirstNotePublished();
        assertArrayEquals(replacement, Files.readAllBytes(marker.toPath()));
        refuses(() -> install(stage("wrong-marker"), (target, copy) ->
                fail("Changed marker must block before writing")));
        // Explicit fixture-only restoration of the original marker; the
        // importer has no automatic repair authority for this substitution.
        Files.write(marker.toPath(), markerBytes);
        assertResume(stage("after-marker-restored"));
    }

    @Test public void changedStagedPayloadAfterPlanningCannotReachNextWriter() throws Exception {
        KnowledgeMigrationPackage.Verified verified = fixture();
        KnowledgeMigrationPackage.Entry next = null;
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            if ("notebook/b.md".equals(entry.path)) next = entry;
        }
        assertNotNull(next);
        final File staged = verified.stagedFile(next);
        int[] writes = {0};
        refuses(() -> install(verified, (target, copy) -> {
            writes[0]++;
            assertEquals("a.md", target.getName());
            WRITER.write(target, copy);
            byte[] changed = Files.readAllBytes(staged.toPath());
            changed[0] ^= 1;
            Files.write(staged.toPath(), changed);
        }));
        assertEquals(1, writes[0]);
        onlyFirstNotePublished();
        pending(verified);
        refuses(() -> install(verified, (target, copy) ->
                fail("Damaged staged payload must block preflight")));
        assertResume(stage("after-stage-corruption"));
    }

    @Test public void tamperedV2ArchiveAndWrongPasswordCannotResumePendingRestore() throws Exception {
        KnowledgeMigrationPackage.Verified verified = fixture();
        // Repack with valid ZIP CRCs but altered payload, leaving the
        // authenticated manifest and encrypted settings unchanged.
        final ByteArrayOutputStream rewritten = new ByteArrayOutputStream();
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8);
             ZipOutputStream output = new ZipOutputStream(rewritten, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            boolean modified = false;
            while ((entry = input.getNextEntry()) != null) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int n;
                while ((n = input.read(buffer)) != -1) data.write(buffer, 0, n);
                byte[] payload = data.toByteArray();
                if ("notebook/b.md".equals(entry.getName())) {
                    payload[0] ^= 1;
                    modified = true;
                }
                output.putNextEntry(new ZipEntry(entry.getName()));
                output.write(payload);
                output.closeEntry();
                input.closeEntry();
            }
            assertTrue(modified);
        }
        refuses(() -> KnowledgeMigrationPackage.stageAndVerify(
                new ByteArrayInputStream(rewritten.toByteArray()),
                new File(temp.getRoot(), "tampered-v2"), password, null));
        try {
            KnowledgeMigrationPackage.stageAndVerify(new ByteArrayInputStream(archive),
                    new File(temp.getRoot(), "wrong-password"), "another synthetic password".toCharArray(), null);
            fail("Incorrect password authenticated the v2 package");
        } catch (GeneralSecurityException expected) { }
        pending(verified);
        assertFalse(new File(root, "a.md").exists());
        assertFalse(new File(root, "b.md").exists());
        assertFalse(new File(roots.get("files"), "config.bin").exists());
        assertFalse(new File(roots.get("trained"), "personal.bin").exists());
        assertFalse(roots.get("databases").exists());
        final KnowledgePortableRestoreFiles.Result result = install(stage("authentic-v2"), WRITER);
        assertEquals(4, result.written);
        assertEquals(0, result.retained);
        complete(verified, true);
        pending(verified);
    }

}
