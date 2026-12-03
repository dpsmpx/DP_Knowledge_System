/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static net.gsantner.markor.knowledge.KnowledgeWorkspaceRoute.Status.*;

public class KnowledgeWorkspaceOwnerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private File legacy(final File base) throws IOException {
        final File legacy = new File(base, KnowledgeWorkspaceRoute.LEGACY);
        assertTrue(legacy.mkdir());
        Files.write(new File(legacy, "journal").toPath(), new byte[]{1, 2, 3});
        return legacy;
    }

    private static void publish(final File from, final File to) throws IOException {
        Files.createLink(to.toPath(), from.toPath());
    }

    private static void rejected(final File base, final File root, final String key,
            final KnowledgeWorkspaceOwner.Publisher publisher) throws Exception {
        try {
            KnowledgeWorkspaceOwner.confirm(base, root, key, publisher);
            fail("Expected refusal");
        } catch (IOException expected) {
            // No authority is returned to the caller.
        }
    }

    @Test public void exactOwnerIsIdempotentAndJournalIsNotMoved() throws Exception {
        final File base = temporary.newFolder("private");
        final File legacy = legacy(base);
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final String key = KnowledgeWorkspaceRoute.rootKey(a);
        assertEquals(LEGACY_BOUND, KnowledgeWorkspaceOwner.confirm(base, a, key,
                KnowledgeWorkspaceOwnerTest::publish).status);
        final File marker = new File(base, KnowledgeWorkspaceRoute.OWNER);
        assertArrayEquals(key.getBytes(StandardCharsets.US_ASCII), Files.readAllBytes(marker.toPath()));
        assertEquals(legacy, KnowledgeWorkspaceOwner.confirm(base, a, key,
                (from, to) -> fail("Already bound must not publish")).workspace);
        rejected(base, b, KnowledgeWorkspaceRoute.rootKey(b), KnowledgeWorkspaceOwnerTest::publish);
        assertEquals(SCOPED, KnowledgeWorkspaceRoute.inspect(base, b).status);
        assertArrayEquals(new byte[]{1, 2, 3},
                Files.readAllBytes(new File(legacy, "journal").toPath()));
        assertEquals(2, base.list().length);
    }

    @Test public void staleConfirmationAndCompetingStoreAreRejected() throws Exception {
        final File base = temporary.newFolder("private");
        legacy(base);
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final String key = KnowledgeWorkspaceRoute.rootKey(a);
        rejected(base, b, key, (from, to) -> fail("Wrong root must not publish"));
        assertTrue(new File(new File(base, KnowledgeWorkspaceRoute.NAMESPACES), key).mkdirs());
        rejected(base, a, key, (from, to) -> fail("Competing store must not publish"));
        assertFalse(new File(base, KnowledgeWorkspaceRoute.OWNER).exists());
        assertEquals(LEGACY_UNBOUND, KnowledgeWorkspaceRoute.inspect(base, a).status);
    }

    @Test public void failedPublicationLeavesNoPartialOwner() throws Exception {
        final File base = temporary.newFolder("private");
        legacy(base);
        final File root = temporary.newFolder("a");
        final String key = KnowledgeWorkspaceRoute.rootKey(root);
        rejected(base, root, key, (from, to) -> { throw new IOException("synthetic"); });
        assertFalse(new File(base, KnowledgeWorkspaceRoute.OWNER).exists());
        assertEquals(1, base.list().length);
        assertEquals(LEGACY_UNBOUND, KnowledgeWorkspaceRoute.inspect(base, root).status);
    }

    @Test public void racingConfirmationsCannotReplaceWinner() throws Exception {
        final File base = temporary.newFolder("private");
        legacy(base);
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final CountDownLatch ready = new CountDownLatch(2);
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final KnowledgeWorkspaceOwner.Publisher racing = (from, to) -> {
            ready.countDown();
            try {
                if (!ready.await(5, TimeUnit.SECONDS)) throw new IOException("timeout");
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException(stopped);
            }
            publish(from, to);
        };
        try {
            final Future<Boolean> first = pool.submit(() -> tryConfirm(base, a, racing));
            final Future<Boolean> second = pool.submit(() -> tryConfirm(base, b, racing));
            final boolean aWon = first.get(10, TimeUnit.SECONDS);
            final boolean bWon = second.get(10, TimeUnit.SECONDS);
            assertTrue(aWon ^ bWon);
            assertEquals(LEGACY_BOUND, KnowledgeWorkspaceRoute.inspect(base, aWon ? a : b).status);
            assertEquals(SCOPED, KnowledgeWorkspaceRoute.inspect(base, aWon ? b : a).status);
            assertEquals(2, base.list().length);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void selectedConfirmationRejectsQueuedRootChange() throws Exception {
        final File base = temporary.newFolder("private");
        legacy(base);
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final java.util.concurrent.atomic.AtomicReference<File> selected =
                new java.util.concurrent.atomic.AtomicReference<>(a);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        final CountDownLatch queued = new CountDownLatch(1);
        try {
            final Future<Boolean> result;
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                result = pool.submit(() -> {
                    queued.countDown();
                    try {
                        KnowledgeWorkspaceOwner.confirmSelected(base, a,
                                KnowledgeWorkspaceRoute.rootKey(a), KnowledgeWorkspaceOperations.selectionEpoch(), selected::get, () -> true,
                                (from, to) -> fail("Stale selection must not publish"));
                        return false;
                    } catch (IOException expected) {
                        return true;
                    }
                });
                assertTrue(queued.await(5, TimeUnit.SECONDS));
                selected.set(b);
            }
            assertTrue(result.get(10, TimeUnit.SECONDS));
            assertFalse(new File(base, KnowledgeWorkspaceRoute.OWNER).exists());
            assertEquals(1, base.list().length);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void selectedConfirmationRechecksAccessAfterStaging() throws Exception {
        final File base = temporary.newFolder("private");
        legacy(base);
        final File a = temporary.newFolder("a");
        final java.util.concurrent.atomic.AtomicInteger checks =
                new java.util.concurrent.atomic.AtomicInteger();
        try {
            KnowledgeWorkspaceOwner.confirmSelected(base, a, KnowledgeWorkspaceRoute.rootKey(a), KnowledgeWorkspaceOperations.selectionEpoch(),
                    () -> a, () -> checks.incrementAndGet() < 3,
                    (from, to) -> fail("Revoked access must not publish"));
            fail("Expected access refusal");
        } catch (IOException expected) {
            assertEquals(3, checks.get());
        }
        assertFalse(new File(base, KnowledgeWorkspaceRoute.OWNER).exists());
        assertEquals(1, base.list().length);
        assertEquals(LEGACY_UNBOUND, KnowledgeWorkspaceRoute.inspect(base, a).status);
    }

    @Test public void selectedConfirmationPublishesUnderMonitorAndChecksIdempotentAccess() throws Exception {
        final File base = temporary.newFolder("private");
        legacy(base);
        final File a = temporary.newFolder("a");
        final String key = KnowledgeWorkspaceRoute.rootKey(a);
        assertEquals(LEGACY_BOUND, KnowledgeWorkspaceOwner.confirmSelected(base, a, key, KnowledgeWorkspaceOperations.selectionEpoch(),
                () -> a, () -> true, (from, to) -> {
                    assertTrue(Thread.holdsLock(KnowledgeWorkspaceOperations.LOCK));
                    publish(from, to);
                }).status);
        try {
            KnowledgeWorkspaceOwner.confirmSelected(base, a, key, KnowledgeWorkspaceOperations.selectionEpoch(), () -> a, () -> false,
                    (from, to) -> fail("Denied access must not publish"));
            fail("Already-bound route must still check access");
        } catch (IOException expected) {
            assertEquals(LEGACY_BOUND, KnowledgeWorkspaceRoute.inspect(base, a).status);
        }
    }

    @Test public void originalOwnerConfirmationCannotReviveAfterRoundTrip() throws Exception {
        final File base = temporary.newFolder("private");
        legacy(base);
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final java.util.concurrent.atomic.AtomicReference<File> selected =
                new java.util.concurrent.atomic.AtomicReference<>(a);
        final long original = KnowledgeWorkspaceOperations.selectionEpoch();
        final String key = KnowledgeWorkspaceRoute.rootKey(a);
        assertTrue(KnowledgeWorkspaceOperations.changeSelectedRoot(a, original, b,
                selected::get, () -> true, selected::set));
        assertTrue(KnowledgeWorkspaceOperations.changeSelectedRoot(b,
                KnowledgeWorkspaceOperations.selectionEpoch(), a, selected::get, () -> true, selected::set));
        try {
            KnowledgeWorkspaceOwner.confirmSelected(base, a, key, original, selected::get,
                    () -> true, (from, to) -> fail("Expired confirmation must not publish"));
            fail("Expected stale epoch refusal");
        } catch (IOException expected) { }
        assertFalse(new File(base, KnowledgeWorkspaceRoute.OWNER).exists());
        assertEquals(LEGACY_UNBOUND, KnowledgeWorkspaceRoute.inspect(base, a).status);
        assertEquals(LEGACY_BOUND, KnowledgeWorkspaceOwner.confirmSelected(base, a, key,
                KnowledgeWorkspaceOperations.selectionEpoch(), selected::get, () -> true,
                KnowledgeWorkspaceOwnerTest::publish).status);
    }

    private static boolean tryConfirm(final File base, final File root,
            final KnowledgeWorkspaceOwner.Publisher publisher) throws IOException {
        try {
            return KnowledgeWorkspaceOwner.confirm(base, root,
                    KnowledgeWorkspaceRoute.rootKey(root), publisher).status == LEGACY_BOUND;
        } catch (IOException refused) {
            return false;
        }
    }
}
