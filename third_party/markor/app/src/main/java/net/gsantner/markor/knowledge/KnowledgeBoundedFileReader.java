/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;

/** Read exactly the scanned byte length without a growing buffer or final copy. */
final class KnowledgeBoundedFileReader {
    private static final int BLOCK_BYTES = 16 * 1024;

    private KnowledgeBoundedFileReader() { }

    static byte[] read(final File file, final long expectedSize, final int maxBytes,
                       final BooleanSupplier cancelled) throws IOException {
        if (expectedSize < 0 || expectedSize > maxBytes) {
            throw new IllegalArgumentException("Invalid bounded read size");
        }
        checkCancelled(cancelled);
        try (FileInputStream input = new FileInputStream(file)) {
            final byte[] bytes = new byte[(int) expectedSize];
            int offset = 0;
            while (offset < bytes.length) {
                final int count = input.read(bytes, offset,
                        Math.min(BLOCK_BYTES, bytes.length - offset));
                checkCancelled(cancelled);
                if (count <= 0) throw changed();
                offset += count;
            }
            // A length snapshot is not a read limit: reject a growing source,
            // including an originally empty file, rather than silently truncate.
            final int extra = input.read();
            checkCancelled(cancelled);
            if (extra != -1) throw changed();
            return bytes;
        }
    }

    private static IOException changed() {
        return new IOException("Source changed during indexing; retry scan");
    }

    private static void checkCancelled(final BooleanSupplier cancelled) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean())) {
            throw new InterruptedIOException("Index update cancelled");
        }
    }
}
