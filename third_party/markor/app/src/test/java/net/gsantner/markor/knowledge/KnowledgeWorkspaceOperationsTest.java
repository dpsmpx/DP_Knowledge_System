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
                    return KnowledgeWorkspaceOperations.changeSelectedRoot(a, b, selected::get,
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
                    return KnowledgeWorkspaceOperations.changeSelectedRoot(a, b, selected::get,
                            allowed::get, root -> fail("Cancelled request wrote"));
                });
                assertTrue(queued.await(5, TimeUnit.SECONDS));
                allowed.set(false);
            }
            assertFalse(result.get(10, TimeUnit.SECONDS));
            assertEquals(a, selected.get());
            selected.set(b);
            assertFalse(KnowledgeWorkspaceOperations.changeSelectedRoot(a, a, selected::get,
                    () -> true, root -> fail("Stale selection wrote")));
            assertFalse(KnowledgeWorkspaceOperations.changeSelectedRoot(b, new File(b, "missing"),
                    selected::get, () -> true, root -> fail("Missing folder wrote")));
        } finally {
            pool.shutdownNow();
        }
    }
}
