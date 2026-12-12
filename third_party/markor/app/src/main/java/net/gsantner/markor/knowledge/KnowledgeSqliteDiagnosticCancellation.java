/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.os.CancellationSignal;
import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** One disposable native diagnostic scope. Watchdog never owns a DB or file. */
final class KnowledgeSqliteDiagnosticCancellation implements AutoCloseable {
    static final long LIMIT_NANOS = TimeUnit.SECONDS.toNanos(45);
    private final Thread owner = Thread.currentThread();
    private final long started = System.nanoTime();
    private final KnowledgeWorkspaceOperations.Access access;
    private final CancellationSignal signal = new CancellationSignal();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final ScheduledExecutorService watchdog;
    private volatile boolean closed;

    KnowledgeSqliteDiagnosticCancellation(KnowledgeWorkspaceOperations.Access access) throws IOException {
        this.access = access;
        check();
        watchdog = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "dpks-sqlite-cancel");
            thread.setDaemon(true);
            return thread;
        });
        try {
            watchdog.scheduleWithFixedDelay(this::poll, 0, 100, TimeUnit.MILLISECONDS);
        } catch (RuntimeException failure) {
            watchdog.shutdownNow();
            throw new IOException("SQLite cancellation monitor unavailable");
        }
    }

    static boolean shouldStop(Thread owner, KnowledgeWorkspaceOperations.Access access,
            long started, long now, long limit) {
        if (owner == null || owner.isInterrupted() || access == null || limit <= 0
                || now - started >= limit) return true;
        try { return !access.allowed(); }
        catch (RuntimeException failure) { return true; }
    }

    private boolean expired() {
        return shouldStop(owner, access, started, System.nanoTime(), LIMIT_NANOS);
    }

    private void poll() {
        if (!closed && expired() && stopped.compareAndSet(false, true)) {
            // Cancellation is best-effort; do not close the DB from this thread.
            signal.cancel();
        }
    }

    void check() throws IOException {
        if (closed || stopped.get() || expired()) throw new IOException("SQLite diagnostic cancelled or expired");
    }

    CancellationSignal signal() throws IOException {
        check();
        return signal;
    }

    @Override public void close() {
        closed = true;
        watchdog.shutdownNow();
    }
}
