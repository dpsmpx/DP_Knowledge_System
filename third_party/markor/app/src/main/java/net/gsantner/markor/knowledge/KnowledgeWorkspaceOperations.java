/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;

/** Process-local workspace operation barrier. All Python bridge calls, even
 * apparently read-only calls, may initialize caches or a workspace.
 * Migration and owner publication use the same monitor. Never acquire on
 * the main thread: callers run on workers. This does not serialize direct
 * filesystem users or a different process.
 */
public final class KnowledgeWorkspaceOperations {
    static final Object LOCK = new Object();
    // Even epochs are stable; odd epochs are inside a preference publication.
    private static volatile long selectionEpoch;

    private KnowledgeWorkspaceOperations() { }

    public interface Selection {
        File current();
    }

    public interface Access {
        boolean allowed();
    }

    static void requireReadAccess(final Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed())
            throw new IOException("Portable inspection cancelled");
    }

    public interface RootWriter {
        void write(File root);
    }

    public static long selectionEpoch() {
        return selectionEpoch;
    }

    public static boolean isSelectionCurrent(final long expectedEpoch) {
        return (expectedEpoch & 1L) == 0 && selectionEpoch == expectedEpoch;
    }

    public static boolean isHeldByCurrentThread() {
        return Thread.holdsLock(LOCK);
    }

    /** Worker-only. Serialize the preference write with every journal operation.
     * Return false for a stale selection or cancelled request without writing. */
    public static boolean changeSelectedRoot(final File expected, final long expectedEpoch, final File requested,
            final Selection selection, final Access access, final RootWriter writer) {
        synchronized (LOCK) {
            if (Thread.currentThread().isInterrupted() || selection == null || access == null
                    || writer == null || !access.allowed()
                    || !isSelectionCurrent(expectedEpoch)
                    || !KnowledgeVaultBinding.matches(expected, selection.current())) return false;
            final File root = KnowledgeVaultBinding.capture(requested);
            if (root == null || !root.isDirectory()) return false;
            if (Thread.currentThread().isInterrupted() || !access.allowed()
                    || !isSelectionCurrent(expectedEpoch)
                    || !KnowledgeVaultBinding.matches(expected, selection.current())) return false;
            // Invalidate before the write, including a writer that throws after
            // changing in-memory preferences. Never revive earlier sessions.
            selectionEpoch++;
            try {
                writer.write(root);
                return true;
            } finally {
                selectionEpoch++;
            }
        }
    }
}
