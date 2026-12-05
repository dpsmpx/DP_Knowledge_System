/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.Arrays;

/** Authenticated DPKSB002 import adapter. No note or journal destination
 * writes: after staging, existing portable preflight/commit/pending gates
 * must still replay the exact journal and check the selected SAF root. */
final class KnowledgeDailyBackupRestore {
    private static final byte[] MAGIC = {'D', 'P', 'K', 'S', 'B', '0', '0', '2'};
    private static final long RESERVE = 128L * 1024 * 1024;
    private KnowledgeDailyBackupRestore() { }

    static boolean isEncrypted(PushbackInputStream input) throws IOException {
        final byte[] header = new byte[MAGIC.length];
        int count = 0;
        while (count < header.length) {
            int n = input.read(header, count, header.length - count);
            if (n <= 0) break;
            count += n;
        }
        if (count != 0) input.unread(header, 0, count);
        return count == header.length && Arrays.equals(MAGIC, header);
    }

    /** Caller owns cleanup of the newly allocated migration staging tree
     * on every failure, as with ordinary migration stageAndVerify. */
    static KnowledgeMigrationPackage.Verified stage(InputStream encrypted, File target, char[] key,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (target.exists() || !target.equals(target.getCanonicalFile()) || !target.mkdir())
            throw new IOException("Cannot create isolated backup staging");
        final long[] lastSpace = {0L};
        final boolean[] enough = {false};
        final KnowledgePortableArchive.Cancellation cancelled = () -> {
            if (Thread.currentThread().isInterrupted() || access == null || !access.allowed()) return true;
            long now = System.nanoTime();
            if (lastSpace[0] == 0L || now - lastSpace[0] >= 1_000_000_000L) {
                enough[0] = target.getUsableSpace() >= RESERVE;
                lastSpace[0] = now;
            }
            return !enough[0];
        };
        File plain = null;
        try {
            plain = KnowledgePortableCipher.decryptToVerifiedStaging(encrypted, target, key, cancelled);
            final KnowledgeMigrationPackage.Verified result = KnowledgePortableArchive.stageDailyRestore(
                    plain, target, cancelled);
            if (cancelled.cancelled()) throw new IOException("Backup restore approval expired");
            if (!plain.delete()) throw new IOException("Cannot clean decrypted archive");
            plain = null;
            return result;
        } finally {
            if (plain != null) plain.delete();
        }
    }
}
