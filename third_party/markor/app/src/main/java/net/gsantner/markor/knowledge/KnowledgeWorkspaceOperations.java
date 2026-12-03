/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

/** Process-local workspace operation barrier. All Python bridge calls, even
 * apparently read-only calls, may initialize caches or a workspace.
 * Migration and owner publication use the same monitor. Never acquire on
 * the main thread: callers run on workers. This does not serialize direct
 * filesystem users or a different process.
 */
final class KnowledgeWorkspaceOperations {
    static final Object LOCK = new Object();

    private KnowledgeWorkspaceOperations() { }
}
