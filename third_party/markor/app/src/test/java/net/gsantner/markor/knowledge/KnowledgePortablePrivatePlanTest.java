/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;

public class KnowledgePortablePrivatePlanTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private File stage, notebook, files;
    private final Map<String, File> roots = new HashMap<>();
    private final List<KnowledgeMigrationPackage.Entry> entries = new ArrayList<>();

    private void setup() throws Exception {
        stage = temp.newFolder("stage").getCanonicalFile();
        notebook = temp.newFolder("notebook").getCanonicalFile();
        files = temp.newFolder("files").getCanonicalFile();
        roots.put("files", files);
        roots.put("trained", new File(files, KnowledgeMigrationInventory.TRAINED_DIR));
        roots.put("databases", new File(temp.getRoot().getCanonicalFile(), "db"));
        add(KnowledgeMigrationPackage.PREFS, "encrypted", "ciphertext fixture");
    }

    private void add(final String path, final String kind, final String content) throws Exception {
        addBytes(path, kind, content.getBytes(StandardCharsets.UTF_8));
    }

    private void addBytes(final String path, final String kind, final byte[] bytes) throws Exception {
        final File file = new File(stage, path);
        if (!file.getParentFile().isDirectory()) assertTrue(file.getParentFile().mkdirs());
        Files.write(file.toPath(), bytes);
        final StringBuilder sha = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            sha.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        }
        entries.add(new KnowledgeMigrationPackage.Entry(path, kind, bytes.length, sha.toString()));
    }

    private KnowledgePortablePrivatePlan inspect() throws IOException {
        return KnowledgePortablePrivatePlan.inspect(new KnowledgeMigrationPackage.Verified(
                stage, entries, 0, KnowledgeMigrationPackage.WORKSPACE_FORMAT, 2, 5, 3),
                notebook, roots::get, () -> true);
    }

    private interface Checked { void run() throws Exception; }
    private static void rejects(final Checked action) throws Exception {
        try { action.run(); fail("Expected refusal"); } catch (IOException expected) { }
    }

    @Test public void classifyPrivatePayloadAndDatabaseWithoutCreatingRoots() throws Exception {
        setup();
        add("files/a", "open", "same");
        add("files/b", "open", "new");
        add("trained/model", "trained", "weights");
        add("databases/demo.db", "open", "db");
        Files.write(new File(files, "a").toPath(), "same".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(files, "b").toPath(), "old".getBytes(StandardCharsets.UTF_8));
        final KnowledgePortablePrivatePlan plan = inspect();
        assertEquals(1, plan.identical);
        assertEquals(1, plan.conflicts);
        assertEquals(2, plan.missing);
        assertEquals(1, plan.databaseFiles);
        assertEquals(2, plan.settingsGroups);
        assertEquals(5, plan.settingsEntries);
        assertEquals(3, plan.portableSettingsEntries);
        assertEquals(2, plan.deferredSettingsEntries);
        assertFalse(roots.get("trained").exists());
        assertFalse(roots.get("databases").exists());
        plan.requireUnchanged(inspect());
    }

    @Test public void privateDatabaseSidecarsAreDeferredOutsideDatabaseRoot() throws Exception {
        setup();
        add("files/a.sqlite", "open", "db");
        add("files/a.sqlite-wal", "open", "wal");
        add("files/a.sqlite-shm", "open", "shm");
        add("files/readme.md", "open", "note");
        assertEquals(3, inspect().databaseFiles);
        assertEquals(4, inspect().missing);
    }

    @Test public void changedSettingsEnvelopeIsRejected() throws Exception {
        setup();
        Files.write(new File(stage, KnowledgeMigrationPackage.PREFS).toPath(), new byte[]{1});
        rejects(() -> inspect());
    }

    @Test public void noFallbackForUnknownExternalVolume() throws Exception {
        setup();
        add("external/vol9/x", "open", "x");
        rejects(() -> inspect());
    }

    @Test public void notebookOverlapAndAliasedDestinationsAreRejected() throws Exception {
        setup();
        add("files/a", "open", "a");
        roots.put("files", notebook);
        rejects(() -> inspect());
        roots.put("files", files);
        roots.put("databases", files);
        add("databases/a", "open", "b");
        rejects(() -> inspect());
    }

    @Test public void changedDestinationInvalidatesPriorPlan() throws Exception {
        setup();
        add("files/a", "open", "a");
        final KnowledgePortablePrivatePlan before = inspect();
        Files.write(new File(files, "a").toPath(), new byte[]{97});
        rejects(() -> before.requireUnchanged(inspect()));
    }

    @Test public void fileDirectoryCollisionAndRawLegacyRejected() throws Exception {
        setup();
        roots.put("databases", files);
        add("files/a", "open", "a");
        add("databases/a/b", "open", "b");
        rejects(() -> inspect());
        entries.remove(entries.size() - 1);
        roots.put("nobackup", files);
        add("nobackup/knowledge_workspace_v1/journal", "open", "raw");
        rejects(() -> inspect());
    }

    @Test public void finalizationRequiresExactFilesAndSeparateDeferredAcknowledgement() throws Exception {
        setup();
        add("notebook/n.md", "open", "note");
        add("files/a", "open", "private");
        add("databases/demo.db", "open", "db");
        final KnowledgeMigrationPackage.Verified verified = new KnowledgeMigrationPackage.Verified(
                stage, entries, 0, KnowledgeMigrationPackage.WORKSPACE_FORMAT, 2, 5, 3);
        final Checked gate = () -> KnowledgePortableRestoreFinish.requireComplete(
                KnowledgePortableNotebookPlan.inspect(verified, notebook, () -> true), inspect(), true);
        rejects(gate);
        Files.write(new File(notebook, "n.md").toPath(), "note".getBytes(StandardCharsets.UTF_8));
        rejects(gate);
        Files.write(new File(files, "a").toPath(), "private".getBytes(StandardCharsets.UTF_8));
        rejects(() -> KnowledgePortableRestoreFinish.requireComplete(
                KnowledgePortableNotebookPlan.inspect(verified, notebook, () -> true), inspect(), false));
        gate.run();
        assertFalse(roots.get("databases").exists());
        Files.write(new File(files, "a").toPath(), "changed".getBytes(StandardCharsets.UTF_8));
        rejects(gate);
    }

    private byte[] sqliteHeader(int mode) {
        final byte[] bytes = new byte[512];
        final byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, bytes, 0, magic.length);
        bytes[16] = 2;
        bytes[18] = (byte) mode;
        bytes[19] = (byte) mode;
        return bytes;
    }

    @Test public void classifyDatabaseFamiliesAndDeferExtensionlessMainFiles() throws Exception {
        setup();
        roots.put("nobackup", new File(temp.getRoot().getCanonicalFile(), "private"));
        addBytes("files/extensionless", "open", sqliteHeader(1));
        add("files/opaque", "open", "unknown main");
        add("files/opaque-wal", "open", "wal");
        add("files/orphan-shm", "open", "shm");
        addBytes("databases/wal.db", "open", sqliteHeader(2));
        add("databases/invalid.db", "open", "not sqlite");
        add("files/plain.md", "open", "text");
        final KnowledgePortablePrivatePlan plan = inspect();
        assertEquals(6, plan.databaseFiles);
        assertEquals(5, plan.databasePlan.families.size());
        assertEquals(1, plan.databasePlan.offlineCheck);
        assertEquals(2, plan.databasePlan.recovery);
        assertEquals(1, plan.databasePlan.orphan);
        assertEquals(1, plan.databasePlan.unknown);
        assertEquals(0, plan.databasePlan.derived);
        assertFalse(roots.get("databases").exists());
        plan.requireUnchanged(inspect());
    }

    @Test public void derivedIndexFamilyIsExcludedFromPackagesAndDefensivelyClassified() throws Exception {
        setup();
        roots.put("nobackup", new File(temp.getRoot().getCanonicalFile(), "private"));
        final String base = "nobackup/knowledge_index_v1.sqlite";
        for (String suffix : new String[]{"", "-wal", "-shm", "-journal"}) {
            assertFalse(KnowledgeMigrationPackage.validPath(base + suffix));
        }
        // Synthetic family tests the defensive classifier independently of the
        // authenticated package path policy, which must reject this payload.
        final String path = base + "-journal";
        add(path, "open", "journal");
        rejects(() -> inspect());
        final KnowledgeMigrationPackage.Entry entry = entries.get(entries.size() - 1);
        final KnowledgePortablePrivatePlan.Item item = new KnowledgePortablePrivatePlan.Item(
                entry, new File(roots.get("nobackup"), "knowledge_index_v1.sqlite-journal"),
                KnowledgePortableNotebookPlan.Status.MISSING,
                KnowledgePortableDatabasePlan.Header.OTHER, false);
        final KnowledgePortableDatabasePlan plan = KnowledgePortableDatabasePlan.inspect(
                java.util.Collections.singletonList(item));
        assertTrue(item.databaseDeferred);
        assertEquals(1, plan.derived);
        assertEquals(0, plan.orphan);
        assertEquals(0, plan.offlineCheck);
        assertFalse(roots.get("nobackup").exists());
    }

    @Test public void detachedJournalsAreOrphansEvenWithNonstandardNames() throws Exception {
        setup();
        addBytes("files/first", "open", java.nio.ByteBuffer.allocate(8)
                .putInt(0x377f0682).putInt(3007000).array());
        addBytes("files/second.bin", "open", java.nio.ByteBuffer.allocate(32)
                .putInt(0x377f0683).putInt(3007000).array());
        addBytes("files/third", "open", java.nio.ByteBuffer.allocate(8)
                .putLong(0xd9d505f920a163d7L).array());
        addBytes("files/short", "open", java.nio.ByteBuffer.allocate(7).putInt(0x377f0682).array());
        addBytes("files/different", "open", java.nio.ByteBuffer.allocate(100)
                .putInt(0x377f0682).putInt(0).array());
        addBytes("files/unrelated", "open", java.nio.ByteBuffer.allocate(8)
                .putLong(0xd9d505f920a163d6L).array());
        KnowledgePortablePrivatePlan plan = inspect();
        assertEquals(3, plan.databaseFiles);
        assertEquals(3, plan.databasePlan.orphan);
        assertEquals(0, plan.databasePlan.recovery);
        assertEquals(0, plan.databasePlan.offlineCheck);
        assertEquals(6, plan.items.size());
        for (KnowledgePortablePrivatePlan.Item item : plan.items) {
            assertEquals(item.entry.path, item.databaseDeferred,
                    item.databaseHeader == KnowledgePortableDatabasePlan.Header.JOURNAL);
        }
    }

    @Test public void matchingWalNameStillGroupsWithMainAndRequiresCheckedRecovery() throws Exception {
        setup();
        addBytes("files/index", "open", sqliteHeader(2));
        addBytes("files/index-wal", "open", java.nio.ByteBuffer.allocate(32)
                .putInt(0x377f0682).putInt(3007000).array());
        KnowledgePortablePrivatePlan plan = inspect();
        assertEquals(2, plan.databaseFiles);
        assertEquals(1, plan.databasePlan.families.size());
        assertEquals(1, plan.databasePlan.recovery);
        assertEquals(0, plan.databasePlan.orphan);
    }

    @Test public void malformedSqliteMagicIsDeferredEvenWithoutExtension() throws Exception {
        setup();
        addBytes("files/raw", "open", "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII));
        final KnowledgePortablePrivatePlan plan = inspect();
        assertEquals(1, plan.databaseFiles);
        assertEquals(1, plan.databasePlan.unknown);
        assertTrue(plan.items.get(0).databaseDeferred);
    }
}
