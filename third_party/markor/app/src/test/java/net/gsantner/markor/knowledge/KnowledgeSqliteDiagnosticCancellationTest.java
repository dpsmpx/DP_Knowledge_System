/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import static org.junit.Assert.*;

public class KnowledgeSqliteDiagnosticCancellationTest {
    @Test public void monotonicDeadlineAndAccessAreFailClosed() {
        Thread owner = Thread.currentThread();
        assertFalse(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, () -> true, 10, 19, 10));
        assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, () -> true, 10, 20, 10));
        assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, () -> false, 10, 11, 10));
        assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, null, 10, 11, 10));
        assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, () -> { throw new IllegalStateException(); }, 10, 11, 10));
        assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(null, () -> true, 10, 11, 10));
        assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, () -> true, 10, 11, 0));
        assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, () -> true,
                Long.MAX_VALUE - 4, Long.MIN_VALUE + 5, 10));
    }

    @Test public void ownerInterruptionIsObserved() throws Exception {
        Thread owner = Thread.currentThread();
        owner.interrupt();
        try {
            assertTrue(KnowledgeSqliteDiagnosticCancellation.shouldStop(owner, () -> true, 0, 1, 10));
        } finally {
            Thread.interrupted();
        }
    }
}
