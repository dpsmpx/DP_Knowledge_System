/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class KnowledgeWorkspaceOperationsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void rootWriteWaitsForJournalAndPublishesUnderMonitor() throws Exception {
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final AtomicReference<File> selected = new AtomicReference<>(a);
        final CountDownLatch queued = new CountDownLatch(1);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            final Future<Boolean> result;
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                result = pool.submit(() -> {
                    queued.countDown();
                    return KnowledgeWorkspaceOperations.changeSelectedRoot(a, KnowledgeWorkspaceOperations.selectionEpoch(), b, selected::get,
                            () -> true, root -> {
                                assertTrue(KnowledgeWorkspaceOperations.isHeldByCurrentThread());
                                selected.set(root);
                            });
                });
                assertTrue(queued.await(5, TimeUnit.SECONDS));
                assertEquals(a, selected.get());
                assertFalse(result.isDone());
            }
            assertTrue(result.get(10, TimeUnit.SECONDS));
            assertEquals(b, selected.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void queuedCancellationAndStaleRootNeverWrite() throws Exception {
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final AtomicReference<File> selected = new AtomicReference<>(a);
        final AtomicBoolean allowed = new AtomicBoolean(true);
        final CountDownLatch queued = new CountDownLatch(1);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            final Future<Boolean> result;
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                result = pool.submit(() -> {
                    queued.countDown();
                    return KnowledgeWorkspaceOperations.changeSelectedRoot(a, KnowledgeWorkspaceOperations.selectionEpoch(), b, selected::get,
                            allowed::get, root -> fail("Cancelled request wrote"));
                });
                assertTrue(queued.await(5, TimeUnit.SECONDS));
                allowed.set(false);
            }
            assertFalse(result.get(10, TimeUnit.SECONDS));
            assertEquals(a, selected.get());
            selected.set(b);
            assertFalse(KnowledgeWorkspaceOperations.changeSelectedRoot(a, KnowledgeWorkspaceOperations.selectionEpoch(), a, selected::get,
                    () -> true, root -> fail("Stale selection wrote")));
            assertFalse(KnowledgeWorkspaceOperations.changeSelectedRoot(b, KnowledgeWorkspaceOperations.selectionEpoch(), new File(b, "missing"),
                    selected::get, () -> true, root -> fail("Missing folder wrote")));
        } finally {
            pool.shutdownNow();
        }
    }
    @Test public void roundTripInvalidatesOldSessionsAndQueuedSelection() throws Exception {
        final File base = temporary.newFolder("private");
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final AtomicReference<File> selected = new AtomicReference<>(a);
        final long original = KnowledgeWorkspaceOperations.selectionEpoch();
        final KnowledgeWorkspaceSession oldLegacy = KnowledgeWorkspaceSession.captureLegacy(base, a, original);
        final KnowledgeWorkspaceSession oldScoped = KnowledgeWorkspaceSession.openSelected(base, a, original, selected::get);
        assertTrue(KnowledgeWorkspaceOperations.changeSelectedRoot(a, original, b, selected::get,
                () -> true, selected::set));
        assertTrue(KnowledgeWorkspaceOperations.changeSelectedRoot(b,
                KnowledgeWorkspaceOperations.selectionEpoch(), a, selected::get, () -> true, selected::set));
        assertEquals(a, selected.get());
        assertFalse(oldLegacy.selectionCurrent());
        assertFalse(oldScoped.selectionCurrent());
        for (KnowledgeWorkspaceSession session : new KnowledgeWorkspaceSession[]{oldLegacy, oldScoped}) {
            try {
                session.withPath(selected::get, path -> { fail("Old session revived"); return path; });
                fail("Expected stale session");
            } catch (java.io.IOException expected) { }
        }
        assertFalse(KnowledgeWorkspaceOperations.changeSelectedRoot(a, original, b, selected::get,
                () -> true, root -> fail("Old picker revived")));
        try {
            KnowledgeWorkspaceSession.openSelected(base, a, original, selected::get);
            fail("Old activation revived");
        } catch (java.io.IOException expected) { }
        assertTrue(KnowledgeWorkspaceSession.openSelected(base, a,
                KnowledgeWorkspaceOperations.selectionEpoch(), selected::get).selectionCurrent());
    }

    @Test public void failedWriterAndInFlightCaptureCannotReviveSession() throws Exception {
        final File base = temporary.newFolder("private");
        final File a = temporary.newFolder("a");
        final File b = temporary.newFolder("b");
        final long original = KnowledgeWorkspaceOperations.selectionEpoch();
        final AtomicReference<KnowledgeWorkspaceSession> inFlight = new AtomicReference<>();
        try {
            KnowledgeWorkspaceOperations.changeSelectedRoot(a, original, b, () -> a, () -> true, root -> {
                inFlight.set(KnowledgeWorkspaceSession.captureLegacy(base, a));
                assertFalse(inFlight.get().selectionCurrent());
                throw new IllegalStateException("synthetic writer failure");
            });
            fail("Expected writer exception");
        } catch (IllegalStateException expected) { }
        assertFalse(KnowledgeWorkspaceOperations.isSelectionCurrent(original));
        assertFalse(inFlight.get().selectionCurrent());
        assertTrue(KnowledgeWorkspaceOperations.isSelectionCurrent(KnowledgeWorkspaceOperations.selectionEpoch()));
    }

}
