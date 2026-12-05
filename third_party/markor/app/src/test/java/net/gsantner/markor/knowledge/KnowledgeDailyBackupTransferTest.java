/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class KnowledgeDailyBackupTransferTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final char[] PASSWORD = "synthetic-daily-restore-fixture".toCharArray();
    private static final byte[] SETTINGS = ("{\"schema\":\"dpks-safe-settings-v2\","
            + "\"secrets_exported\":false,\"derived_indexes_exported\":false}").getBytes(StandardCharsets.UTF_8);

    private byte[] archive(boolean journal, byte[] settings) throws Exception {
        File vault = temp.newFolder();
        File note = new File(vault, "note.md");
        Files.write(note.toPath(), "Synthetic note".getBytes(StandardCharsets.UTF_8));
        File source = journal ? temp.newFile() : null;
        if (source != null) Files.write(source.toPath(), "Synthetic journal bytes".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream encrypted = new ByteArrayOutputStream();
        KnowledgePortableArchive.write(vault, source, settings,
                KnowledgePortableCipher.encrypt(encrypted, PASSWORD), () -> false);
        return encrypted.toByteArray();
    }

    private KnowledgeMigrationPackage.Verified stage(byte[] archive, char[] key) throws Exception {
        File target = new File(temp.getRoot(), "stage-" + UUID.randomUUID());
        try (PushbackInputStream input = new PushbackInputStream(new ByteArrayInputStream(archive), 8)) {
            assertTrue(KnowledgeDailyBackupRestore.isEncrypted(input));
            return KnowledgeDailyBackupRestore.stage(input, target, key, () -> true);
        }
    }

    @Test public void authenticatedDailyArchiveMapsToScopedPlanAndStableResumeBinding() throws Exception {
        byte[] encrypted = archive(true, SETTINGS);
        KnowledgeMigrationPackage.Verified first = stage(encrypted, PASSWORD);
        KnowledgeMigrationPackage.Verified second = stage(encrypted, PASSWORD);
        assertTrue(first.dailyBackup);
        assertEquals(KnowledgeMigrationPackage.WORKSPACE_FORMAT, first.format);
        assertEquals(2, first.entries.size());
        assertEquals(KnowledgePortablePackageBinding.digest(first), KnowledgePortablePackageBinding.digest(second));
        assertEquals(0, first.settingsEntries);
        assertFalse(new File(first.staging, KnowledgeMigrationPackage.PREFS).exists());
        assertArrayEquals("Synthetic note".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(new File(first.staging, "notebook/note.md").toPath()));
        for (File file : first.staging.listFiles()) assertFalse(file.getName().endsWith(".zip"));
        File root = temp.newFolder(), base = temp.newFolder();
        long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        String rootKey = KnowledgeWorkspaceRoute.rootKey(root);
        KnowledgePortableWorkspacePlan plan = KnowledgePortableWorkspacePlan.inspect(first, base, root, rootKey, epoch);
        KnowledgePortableNotebookPlan notes = KnowledgePortableNotebookPlan.inspect(first, root, () -> true);
        KnowledgePortablePrivatePlan data = KnowledgePortablePrivatePlan.inspect(first, root, prefix -> null, () -> true);
        assertEquals(1, notes.missing);
        assertEquals(0, data.settingsEntries);
        assertEquals(0, data.items.size());
        assertFalse(new File(plan.workspace).exists());
        // Construct only a synthetic pending marker and installed journal.
        File workspace = new File(plan.workspace);
        File installed = new File(workspace, "data/formal/journal.jsonl");
        assertTrue(installed.getParentFile().mkdirs());
        Files.copy(new File(first.staging, KnowledgeMigrationPackage.PORTABLE_JOURNAL).toPath(), installed.toPath());
        File marker = new File(workspace.getParentFile(),
                workspace.getName() + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        Files.write(marker.toPath(), ("v2:" + plan.journalSha256 + ":" + plan.packageSha).getBytes(StandardCharsets.UTF_8));
        KnowledgePortableWorkspacePlan resumed = KnowledgePortableWorkspacePlan.inspectPending(second, base, root, rootKey, epoch);
        assertEquals(plan.packageSha, resumed.packageSha);
        assertFalse(resumed.missingJournal);
        assertEquals(KnowledgeWorkspaceRoute.Status.RESTORE_PENDING, KnowledgeWorkspaceRoute.inspect(base, root).status);
        assertFalse(new File(root, "note.md").exists());
    }

    @Test public void rejectsWrongPasswordTamperAndUnexpectedMetadata() throws Exception {
        byte[] encrypted = archive(true, SETTINGS);
        try {
            stage(encrypted, "incorrect-password-fixture".toCharArray());
            fail("Incorrect password accepted");
        } catch (IOException | java.security.GeneralSecurityException expected) { }
        encrypted[encrypted.length - 1] ^= 1;
        try {
            stage(encrypted, PASSWORD);
            fail("Tampered archive accepted");
        } catch (IOException | java.security.GeneralSecurityException expected) { }
        for (byte[] unsupported : new byte[][]{
                archive(false, "{\"theme\":\"dark\"}".getBytes(StandardCharsets.UTF_8)),
                archive(true, "{\"theme\":\"dark\"}".getBytes(StandardCharsets.UTF_8))}) {
            try { stage(unsupported, PASSWORD); fail("Unsupported daily archive accepted"); }
            catch (IOException expected) { }
        }
        try (PushbackInputStream input = new PushbackInputStream(
                new ByteArrayInputStream(new byte[]{80, 75, 3, 4}), 8)) {
            assertFalse(KnowledgeDailyBackupRestore.isEncrypted(input));
            assertEquals(80, input.read());
        }
    }

    @Test public void manualDeleteRequiresExactScopeSealAndLiveAccess() throws Exception {
        File root = temp.newFolder(), other = temp.newFolder(), base = temp.newFolder();
        String key = KnowledgeWorkspaceRoute.rootKey(root), foreignKey = KnowledgeWorkspaceRoute.rootKey(other);
        File first = new File(new File(new File(base, KnowledgeDailyBackupFiles.DIRECTORY), key), UUID.randomUUID().toString());
        File second = new File(first.getParentFile(), UUID.randomUUID().toString());
        File foreign = new File(new File(new File(base, KnowledgeDailyBackupFiles.DIRECTORY), foreignKey), UUID.randomUUID().toString());
        assertTrue(first.mkdirs()); assertTrue(second.mkdirs()); assertTrue(foreign.mkdirs());
        String name = "DPKS_daily_1796400000000_" + UUID.randomUUID() + ".dpksb";
        byte[] bytes = {1, 2, 3, 4};
        for (File dir : new File[]{first, second, foreign}) Files.write(new File(dir, name).toPath(), bytes);
        File partial = new File(first, "dpks-copy-stale.partial");
        Files.write(partial.toPath(), bytes);
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            List<KnowledgeDailyBackupExport.Item> items = KnowledgeDailyBackupExport.list(base, root, () -> true);
            assertEquals(2, items.size());
            KnowledgeDailyBackupExport.Item item = items.get(0);
            KnowledgeDailyBackupExport.Seal seal = KnowledgeDailyBackupExport.seal(base, root, item, () -> true);
            File selected = new File(new File(first.getParentFile(), item.generation), item.name);
            File sibling = new File(selected.getParentFile().equals(first) ? second : first, name);
            try { KnowledgeDailyBackupExport.delete(base, other, seal, () -> true); fail("Foreign deletion"); }
            catch (IOException expected) { assertTrue(selected.isFile()); }
            try { KnowledgeDailyBackupExport.delete(base, root, seal, () -> false); fail("Revoked deletion"); }
            catch (IOException expected) { assertTrue(selected.isFile()); }
            Files.write(selected.toPath(), new byte[]{1, 2, 3, 5});
            Files.setLastModifiedTime(selected.toPath(), FileTime.fromMillis(item.modified));
            try { KnowledgeDailyBackupExport.delete(base, root, seal, () -> true); fail("Stale deletion"); }
            catch (IOException expected) { assertTrue(selected.isFile()); }
            KnowledgeDailyBackupExport.Item current = KnowledgeDailyBackupExport.list(base, root, () -> true)
                    .stream().filter(i -> i.generation.equals(item.generation)).findFirst().get();
            KnowledgeDailyBackupExport.Seal fresh = KnowledgeDailyBackupExport.seal(base, root, current, () -> true);
            KnowledgeDailyBackupExport.delete(base, root, fresh, () -> true);
            assertFalse(selected.exists());
            assertTrue(sibling.isFile());
            assertTrue(new File(foreign, name).isFile());
            assertTrue(partial.isFile());
            assertEquals(1, KnowledgeDailyBackupExport.list(base, root, () -> true).size());
            try { KnowledgeDailyBackupExport.delete(base, root, fresh, () -> true); fail("Expired deletion"); }
            catch (IOException expected) { assertTrue(sibling.isFile()); }
        }
    }

    @Test public void notesOnlyRestoreIsAuthenticatedScopedAndIdempotent() throws Exception {
        byte[] encrypted = archive(false, SETTINGS);
        KnowledgeMigrationPackage.Verified stage = stage(encrypted, PASSWORD);
        assertTrue(stage.dailyBackup);
        assertTrue(stage.dailyNotesOnly);
        assertEquals(1, stage.entries.size());
        assertEquals("notebook/note.md", stage.entries.get(0).path);
        File root = temp.newFolder(), other = temp.newFolder(), base = temp.newFolder();
        long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        String key = KnowledgeWorkspaceRoute.rootKey(root);
        KnowledgePortableFileInstall.ExclusiveWriter writer = (target, copy) -> {
            try (OutputStream out = Files.newOutputStream(target.toPath(),
                    java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
                copy.to(out);
            }
        };
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            KnowledgeDailyNotesRestore.Preview preview = KnowledgeDailyNotesRestore.inspect(stage, base, root,
                    key, epoch, () -> true);
            assertEquals(1, preview.notes.missing);
            assertFalse(new File(root, "note.md").exists());
            try { KnowledgeDailyNotesRestore.install(stage, base, root, preview, false, () -> true, writer);
                fail("Unconfirmed restore"); } catch (IOException expected) { }
            try { KnowledgeDailyNotesRestore.install(stage, base, other, preview, true, () -> true, writer);
                fail("Wrong root"); } catch (IOException expected) { }
            try { KnowledgeDailyNotesRestore.install(stage, base, root, preview, true, () -> false, writer);
                fail("Revoked access"); } catch (IOException expected) { }
            assertFalse(new File(root, "note.md").exists());
            Files.write(new File(root, "note.md").toPath(), new byte[]{9});
            try { KnowledgeDailyNotesRestore.install(stage, base, root, preview, true, () -> true, writer);
                fail("Conflict accepted"); } catch (IOException expected) { }
            assertArrayEquals(new byte[]{9}, Files.readAllBytes(new File(root, "note.md").toPath()));
            assertTrue(new File(root, "note.md").delete());
            KnowledgeDailyNotesRestore.Result restored = KnowledgeDailyNotesRestore.install(stage, base, root,
                    preview, true, () -> true, writer);
            assertEquals(1, restored.written);
            assertArrayEquals("Synthetic note".getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(new File(root, "note.md").toPath()));
            KnowledgeDailyNotesRestore.Preview again = KnowledgeDailyNotesRestore.inspect(stage, base, root,
                    key, epoch, () -> true);
            assertEquals(1, again.notes.identical);
            assertEquals(1, KnowledgeDailyNotesRestore.install(stage, base, root, again, true, () -> true, writer).retained);
            assertEquals(0, base.list().length);
            assertEquals(0, other.list().length);
            File namespace = new File(base, KnowledgeWorkspaceRoute.NAMESPACES);
            assertTrue(namespace.mkdir());
            assertTrue(new File(namespace, key + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX).createNewFile());
            try { KnowledgeDailyNotesRestore.inspect(stage, base, root, key, epoch, () -> true);
                fail("Pending journal restore bypass"); } catch (IOException expected) { }
        }
    }

    private static class Destination implements KnowledgeJournalExportWriter.Destination {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean opened, corrupt;
        @Override public OutputStream openWrite() { opened = true; return bytes; }
        @Override public InputStream openRead() {
            byte[] data = bytes.toByteArray();
            if (corrupt) data[0] ^= 1;
            return new ByteArrayInputStream(data);
        }
    }

    @Test public void archiveExportAcrossOldGenerationsIsScopedAndVerified() throws Exception {
        File root = temp.newFolder(), other = temp.newFolder(), base = temp.newFolder();
        String key = KnowledgeWorkspaceRoute.rootKey(root), otherKey = KnowledgeWorkspaceRoute.rootKey(other);
        byte[] bytes = archive(true, SETTINGS);
        File first = new File(new File(new File(base, KnowledgeDailyBackupFiles.DIRECTORY), key), UUID.randomUUID().toString());
        File second = new File(first.getParentFile(), UUID.randomUUID().toString());
        File foreign = new File(new File(new File(base, KnowledgeDailyBackupFiles.DIRECTORY), otherKey), UUID.randomUUID().toString());
        assertTrue(first.mkdirs()); assertTrue(second.mkdirs()); assertTrue(foreign.mkdirs());
        String name = "DPKS_daily_1796400000000_" + UUID.randomUUID() + ".dpksb";
        for (File dir : new File[]{first, second, foreign}) Files.write(new File(dir, name).toPath(), bytes);
        Files.write(new File(first, "dpks-copy-stale.partial").toPath(), bytes);
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            List<KnowledgeDailyBackupExport.Item> items = KnowledgeDailyBackupExport.list(base, root, () -> true);
            assertEquals(2, items.size());
            KnowledgeDailyBackupExport.Seal seal = KnowledgeDailyBackupExport.seal(base, root, items.get(0), () -> true);
            Destination destination = new Destination();
            KnowledgeDailyBackupExport.export(base, root, seal, destination, () -> true);
            assertArrayEquals(bytes, destination.bytes.toByteArray());
            Destination denied = new Destination();
            try { KnowledgeDailyBackupExport.export(base, other, seal, denied, () -> true); fail("Foreign copy"); }
            catch (IOException expected) { assertFalse(denied.opened); }
            Destination corrupt = new Destination();
            corrupt.corrupt = true;
            try { KnowledgeDailyBackupExport.export(base, root, seal, corrupt, () -> true); fail("Corrupt provider"); }
            catch (IOException expected) { assertTrue(corrupt.opened); }
            KnowledgeDailyBackupExport.Item item = seal.item;
            File selected = new File(new File(first.getParentFile(), item.generation), item.name);
            byte[] changed = bytes.clone();
            changed[changed.length - 1] ^= 1;
            Files.write(selected.toPath(), changed);
            Files.setLastModifiedTime(selected.toPath(), FileTime.fromMillis(item.modified));
            Destination stale = new Destination();
            try { KnowledgeDailyBackupExport.export(base, root, seal, stale, () -> true); fail("Stale seal"); }
            catch (IOException expected) { assertFalse(stale.opened); }
            assertTrue(new File(foreign, name).isFile());
        }
    }
}
