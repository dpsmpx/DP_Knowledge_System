/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class KnowledgeDailyBackupFilesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void verifiedPublicationRetainsThreeOnlyWithinGrant() throws Exception {
        File base = temp.newFolder("private"), root = temp.newFolder("root"), other = temp.newFolder("other");
        File ciphertext = temp.newFile("ciphertext");
        byte[] bytes = {1, 2, 3, 4};
        Files.write(ciphertext.toPath(), bytes);
        long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        String grant = KnowledgeBackupScope.confirm(base, root, KnowledgeWorkspaceRoute.rootKey(root),
                epoch, () -> root, () -> true).encode();
        String otherGrant = KnowledgeBackupScope.confirm(base, other, KnowledgeWorkspaceRoute.rootKey(other),
                epoch, () -> other, () -> true).encode();
        String newGrant = KnowledgeBackupScope.confirm(base, root, KnowledgeWorkspaceRoute.rootKey(root),
                epoch, () -> root, () -> true).encode();
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            File directory = KnowledgeDailyBackupFiles.destination(base, grant);
            File otherDir = KnowledgeDailyBackupFiles.destination(base, otherGrant);
            File newDir = KnowledgeDailyBackupFiles.destination(base, newGrant);
            File otherFile = new File(otherDir, "other.keep");
            File newFile = new File(newDir, "new.keep");
            Files.write(otherFile.toPath(), bytes); Files.write(newFile.toPath(), bytes);
            for (int i = 0; i < 4; i++) {
                File partial = KnowledgeDailyBackupFiles.copyVerified(ciphertext, directory, () -> true);
                File latest = KnowledgeDailyBackupFiles.publish(partial, () -> true,
                        (from, to) -> Files.createLink(to.toPath(), from.toPath()));
                assertArrayEquals(bytes, Files.readAllBytes(latest.toPath()));
                assertTrue(partial.delete());
                KnowledgeDailyBackupFiles.retain(latest);
            }
            assertEquals(3, directory.list().length);
            assertTrue(otherFile.isFile()); assertTrue(newFile.isFile());
        }
    }

    @Test public void revocationAndFailedPublicationNeverPruneExistingFiles() throws Exception {
        File directory = temp.newFolder("destination"), ciphertext = temp.newFile("ciphertext");
        Files.write(ciphertext.toPath(), new byte[]{5, 6, 7});
        File old = new File(directory, "DPKS_daily_1796400000000_00000000-0000-0000-0000-000000000000.dpksb");
        Files.write(old.toPath(), new byte[]{9});
        AtomicBoolean allowed = new AtomicBoolean(true);
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            File partial = KnowledgeDailyBackupFiles.copyVerified(ciphertext, directory, allowed::get);
            allowed.set(false);
            try {
                KnowledgeDailyBackupFiles.publish(partial, allowed::get, (a, b) -> fail("Revoked grant published"));
                fail("Revoked grant accepted");
            } catch (IOException expected) { }
            allowed.set(true);
            try {
                KnowledgeDailyBackupFiles.publish(partial, allowed::get, (a, b) -> { throw new IOException("synthetic"); });
                fail("Failed link accepted");
            } catch (IOException expected) { }
            assertTrue(partial.delete());
            assertArrayEquals(new byte[]{9}, Files.readAllBytes(old.toPath()));
            assertEquals(1, directory.list().length);
        }
    }
}
