/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import static org.junit.Assert.*;

public class KnowledgePortablePendingPlanTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File root, base, stage, scoped, marker, installed;
    private String rootKey, sha;
    private KnowledgeMigrationPackage.Entry journal;
    private KnowledgeMigrationPackage.Verified verified;

    private static String hash(byte[] bytes) throws Exception {
        final StringBuilder result = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        }
        return result.toString();
    }

    private void fixture() throws Exception {
        root = temp.newFolder("notebook").getCanonicalFile();
        base = temp.newFolder("private").getCanonicalFile();
        stage = temp.newFolder("staged").getCanonicalFile();
        rootKey = KnowledgeWorkspaceRoute.rootKey(root);
        scoped = new File(new File(base, KnowledgeWorkspaceRoute.NAMESPACES), rootKey);
        installed = new File(scoped, "data/formal/journal.jsonl");
        assertTrue(installed.getParentFile().mkdirs());
        marker = new File(scoped.getParentFile(), rootKey + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
        byte[] bytes = "synthetic journal bytes".getBytes(StandardCharsets.UTF_8);
        sha = hash(bytes);
        journal = new KnowledgeMigrationPackage.Entry(KnowledgeMigrationPackage.PORTABLE_JOURNAL,
                "open", bytes.length, sha);
        File staged = new File(stage, journal.path);
        assertTrue(staged.getParentFile().mkdirs());
        Files.write(staged.toPath(), bytes);
        Files.write(installed.toPath(), bytes);
        verified = new KnowledgeMigrationPackage.Verified(stage, Arrays.asList(journal), bytes.length,
                KnowledgeMigrationPackage.WORKSPACE_FORMAT);
        Files.write(marker.toPath(), ("v2:" + sha + ":" + KnowledgePortablePackageBinding.digest(verified))
                .getBytes(StandardCharsets.US_ASCII));
    }

    private KnowledgePortableWorkspacePlan inspect(KnowledgeMigrationPackage.Verified packageData) throws IOException {
        return KnowledgePortableWorkspacePlan.inspectPending(packageData, base, root, rootKey,
                KnowledgeWorkspaceOperations.selectionEpoch());
    }

    private void reject(KnowledgeMigrationPackage.Verified packageData) throws Exception {
        try { inspect(packageData); fail("Unsafe pending plan accepted"); } catch (IOException expected) { }
    }

    @Test public void matchingPendingPlanIsReadOnlyAndRecheckable() throws Exception {
        fixture();
        byte[] before = Files.readAllBytes(marker.toPath());
        KnowledgePortableWorkspacePlan plan = inspect(verified);
        assertEquals(scoped.getAbsolutePath(), plan.workspace);
        assertEquals(sha, plan.journalSha256);
        assertFalse(plan.missingJournal);
        plan.recheck(verified, base, root);
        assertArrayEquals(before, Files.readAllBytes(marker.toPath()));
        assertEquals(KnowledgeWorkspaceRoute.Status.RESTORE_PENDING,
                KnowledgeWorkspaceRoute.inspect(base, root).status);
    }

    @Test public void differentManifestSameJournalIsRejected() throws Exception {
        fixture();
        KnowledgeMigrationPackage.Entry extra = new KnowledgeMigrationPackage.Entry(
                "notebook/other.md", "open", 1, hash(new byte[]{1}));
        reject(new KnowledgeMigrationPackage.Verified(stage, Arrays.asList(journal, extra),
                journal.bytes + 1, KnowledgeMigrationPackage.WORKSPACE_FORMAT));
        assertTrue(marker.exists());
    }

    @Test public void changedJournalAndLegacyMarkerStayBlocked() throws Exception {
        fixture();
        Files.write(installed.toPath(), new byte[]{9});
        reject(verified);
        assertTrue(installed.delete());
        assertTrue(inspect(verified).missingJournal);
        Files.write(installed.toPath(), Files.readAllBytes(new File(stage, journal.path).toPath()));
        Files.write(marker.toPath(), sha.getBytes(StandardCharsets.US_ASCII));
        reject(verified);
        assertTrue(marker.exists());
    }

    @Test public void earlyMissingPlanDoesNotCreateFilesAndRejectsChangedState() throws Exception {
        fixture();
        assertTrue(installed.delete());
        assertTrue(installed.getParentFile().delete());
        assertTrue(new File(scoped, "data").delete());
        assertTrue(scoped.delete());
        final KnowledgePortableWorkspacePlan plan = inspect(verified);
        assertTrue(plan.missingJournal);
        plan.recheck(verified, base, root);
        assertFalse(scoped.exists());
        assertTrue(installed.getParentFile().mkdirs());
        Files.write(installed.toPath(), Files.readAllBytes(new File(stage, journal.path).toPath()));
        try { plan.recheck(verified, base, root); fail("Changed publication accepted"); }
        catch (IOException expected) { }
        assertFalse(inspect(verified).missingJournal);
    }

    @Test public void earlyMissingPlanRefusesUnexpectedContentsAndNonemptyLock() throws Exception {
        fixture();
        assertTrue(installed.delete());
        final File extra = new File(scoped, "ks.json");
        Files.write(extra.toPath(), new byte[]{1});
        reject(verified);
        assertTrue(extra.delete());
        final File lock = new File(installed.getParentFile(), ".journal.jsonl.lock");
        Files.write(lock.toPath(), new byte[]{1});
        reject(verified);
        assertTrue(lock.delete());
        assertTrue(lock.createNewFile());
        assertTrue(inspect(verified).missingJournal);
        assertFalse(installed.exists());
    }
}
