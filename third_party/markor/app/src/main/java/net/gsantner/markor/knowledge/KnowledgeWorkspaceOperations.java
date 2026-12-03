/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;

/** Process-local workspace operation barrier. All Python bridge calls, even
 * apparently read-only calls, may initialize caches or a workspace.
 * Migration and owner publication use the same monitor. Never acquire on
 * the main thread: callers run on workers. This does not serialize direct
 * filesystem users or a different process.
 */
public final class KnowledgeWorkspaceOperations {
    static final Object LOCK = new Object();

    private KnowledgeWorkspaceOperations() { }

    public interface Selection {
        File current();
    }

    public interface Access {
        boolean allowed();
    }

    public interface RootWriter {
        void write(File root);
    }

    public static boolean isHeldByCurrentThread() {
        return Thread.holdsLock(LOCK);
    }

    /** Worker-only. Serialize the preference write with every journal operation.
     * Return false for a stale selection or cancelled request without writing. */
    public static boolean changeSelectedRoot(final File expected, final File requested,
            final Selection selection, final Access access, final RootWriter writer) {
        synchronized (LOCK) {
            if (Thread.currentThread().isInterrupted() || selection == null || access == null
                    || writer == null || !access.allowed()
                    || !KnowledgeVaultBinding.matches(expected, selection.current())) return false;
            final File root = KnowledgeVaultBinding.capture(requested);
            if (root == null || !root.isDirectory()) return false;
            if (Thread.currentThread().isInterrupted() || !access.allowed()
                    || !KnowledgeVaultBinding.matches(expected, selection.current())) return false;
            writer.write(root);
            return true;
        }
    }
}
