/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/** An opt-in grant for exactly one notebook and authoritative route.
 * The encoded grant is an identity, not a secret or standalone permission.
 * Persistence, explicit consent, live enable/lock state and revocation
 * remain the responsibility of the caller. No selection or storage writes. */
final class KnowledgeBackupScope {
    interface GrantSelection { String current(); }

    private final String rootKey;
    private final KnowledgeWorkspaceRoute.Status status;
    private final String generation;

    private KnowledgeBackupScope(String rootKey, KnowledgeWorkspaceRoute.Status status, String generation) {
        this.rootKey = rootKey;
        this.status = status;
        this.generation = generation;
    }

    static KnowledgeBackupScope confirm(File privateDirectory, File expectedRoot, String confirmedRootKey,
            long expectedEpoch, KnowledgeWorkspaceSession.RootSelection selected,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            requireSelection(expectedRoot, expectedEpoch, selected, access);
            if (!KnowledgeWorkspaceRoute.rootKey(expectedRoot).equals(confirmedRootKey))
                throw new IOException("Backup confirmation does not match root");
            final KnowledgeWorkspaceRoute.Selection route = requireRoute(privateDirectory, expectedRoot);
            requireSelection(expectedRoot, expectedEpoch, selected, access);
            return new KnowledgeBackupScope(confirmedRootKey, route.status, UUID.randomUUID().toString());
        }
    }

    String encode() { return "v1:" + rootKey + ":" + status.name() + ":" + generation; }

    static KnowledgeBackupScope decode(String encoded) throws IOException {
        if (encoded == null || encoded.length() > 140) throw new IOException("Missing backup grant");
        final String[] fields = encoded.split(":", -1);
        if (fields.length != 4 || !"v1".equals(fields[0]) || !fields[1].matches("[0-9a-f]{64}")
                || !fields[3].matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IOException("Invalid backup grant");
        final KnowledgeWorkspaceRoute.Status status;
        if ("SCOPED".equals(fields[2])) status = KnowledgeWorkspaceRoute.Status.SCOPED;
        else if ("LEGACY_BOUND".equals(fields[2])) status = KnowledgeWorkspaceRoute.Status.LEGACY_BOUND;
        else throw new IOException("Invalid backup route");
        return new KnowledgeBackupScope(fields[1], status, fields[3]);
    }

    /** Must be called under the shared workspace monitor. Re-resolve the exact
     * route and compare the queued grant to the persisted live grant. */
    File require(File privateDirectory, File expectedRoot, long expectedEpoch,
            KnowledgeWorkspaceSession.RootSelection selected, GrantSelection liveGrant,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (!KnowledgeWorkspaceOperations.isHeldByCurrentThread())
            throw new IOException("Backup scope requires workspace monitor");
        requireSelection(expectedRoot, expectedEpoch, selected, access);
        if (liveGrant == null || !encode().equals(liveGrant.current())
                || !rootKey.equals(KnowledgeWorkspaceRoute.rootKey(expectedRoot)))
            throw new IOException("Backup grant expired or root changed");
        final KnowledgeWorkspaceRoute.Selection route = requireRoute(privateDirectory, expectedRoot);
        if (route.status != status) throw new IOException("Backup authority changed");
        requireSelection(expectedRoot, expectedEpoch, selected, access);
        if (!encode().equals(liveGrant.current())) throw new IOException("Backup grant revoked");
        return route.workspace;
    }

    private static KnowledgeWorkspaceRoute.Selection requireRoute(File base, File root) throws IOException {
        final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(base, root);
        if (route.workspace == null || (route.status != KnowledgeWorkspaceRoute.Status.SCOPED
                && route.status != KnowledgeWorkspaceRoute.Status.LEGACY_BOUND))
            throw new IOException("Backup workspace authority unavailable");
        return route;
    }

    private static void requireSelection(File root, long epoch, KnowledgeWorkspaceSession.RootSelection selected,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (root == null || !root.equals(root.getCanonicalFile()) || !root.isDirectory()
                || !KnowledgeWorkspaceOperations.isSelectionCurrent(epoch)
                || selected == null || !KnowledgeVaultBinding.matches(root, selected.current()))
            throw new IOException("Backup selected root changed");
    }
}
