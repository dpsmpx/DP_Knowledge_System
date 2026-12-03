/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Bounded-memory SAF write and post-close verification. The ZIP writer may
 * close its wrapper; only this coordinator owns the underlying stream. */
final class KnowledgePortableExportDestination {
    interface Writer {
        void write(OutputStream output) throws IOException, GeneralSecurityException;
    }

    private KnowledgePortableExportDestination() { }

    static void writeAndVerify(final KnowledgeJournalExportWriter.Destination destination,
            final KnowledgeWorkspaceOperations.Access access, final Writer writer)
            throws IOException, GeneralSecurityException {
        check(access);
        final MessageDigest expected = digest();
        final long[] bytes = {0L};
        try (OutputStream raw = destination.openWrite()) {
            if (raw == null) throw new IOException("Destination is not writable");
            final OutputStream guarded = new OutputStream() {
                @Override public void write(int value) throws IOException {
                    write(new byte[]{(byte) value}, 0, 1);
                }
                @Override public void write(byte[] buffer, int offset, int count) throws IOException {
                    check(access);
                    raw.write(buffer, offset, count);
                    expected.update(buffer, offset, count);
                    bytes[0] += count;
                }
                @Override public void flush() throws IOException {
                    check(access);
                    raw.flush();
                }
            };
            writer.write(guarded);
            guarded.flush();
        }
        check(access);
        if (bytes[0] == 0) throw new IOException("Empty portable export");
        final MessageDigest actual = digest();
        long total = 0;
        try (InputStream input = destination.openRead()) {
            if (input == null) throw new IOException("Destination is not readable");
            final byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                check(access);
                if (count > bytes[0] - total) throw new IOException("Destination size changed");
                actual.update(buffer, 0, count);
                total += count;
            }
        }
        check(access);
        if (total != bytes[0] || !MessageDigest.isEqual(expected.digest(), actual.digest())) {
            throw new IOException("Destination does not match portable export");
        }
    }

    private static void check(final KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed()) {
            throw new IOException("Portable export cancelled");
        }
    }

    private static MessageDigest digest() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }
}
