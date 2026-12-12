/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KnowledgeBoundedFileReaderTest {
    private static final int CAP = KnowledgeLocalIndex.MAX_INDEX_BYTES_PER_NOTE;

    private interface CheckedAction { void run() throws Exception; }

    private static void rejects(final Class<? extends Throwable> expected,
                                final CheckedAction action) throws Exception {
        try {
            action.run();
        } catch (Exception actual) {
            if (expected.isInstance(actual)) return;
            throw actual;
        }
        fail("Expected " + expected.getSimpleName());
    }

    @Test public void exactBytesAndBoundaries() throws Exception {
        final File file = File.createTempFile("dpks-bounded-", ".md");
        try {
            for (final int n : new int[]{0, 1, 16383, 16384, 16385, CAP - 1, CAP}) {
                final byte[] bytes = new byte[n];
                new Random(42).nextBytes(bytes);
                Files.write(file.toPath(), bytes);
                assertArrayEquals(bytes, KnowledgeBoundedFileReader.read(file, n, CAP, null));
                assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
            }
            rejects(IOException.class, () -> KnowledgeBoundedFileReader.read(file, CAP - 1, CAP, null));
            Files.write(file.toPath(), new byte[CAP - 1]);
            rejects(IOException.class, () -> KnowledgeBoundedFileReader.read(file, CAP, CAP, null));
            rejects(IllegalArgumentException.class, () -> KnowledgeBoundedFileReader.read(file, CAP + 1, CAP, null));
            rejects(IllegalArgumentException.class, () -> KnowledgeBoundedFileReader.read(file, -1, CAP, null));
            Files.write(file.toPath(), new byte[]{1});
            rejects(IOException.class, () -> KnowledgeBoundedFileReader.read(file, 0, CAP, null));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void cancellationBeforeAllocationDuringReadAndAtEof() throws Exception {
        final File file = File.createTempFile("dpks-bounded-", ".md");
        try {
            Files.write(file.toPath(), new byte[CAP - 1]);
            rejects(InterruptedIOException.class,
                    () -> KnowledgeBoundedFileReader.read(file, CAP - 1, CAP, () -> true));
            final int[] checks = {0};
            rejects(InterruptedIOException.class,
                    () -> KnowledgeBoundedFileReader.read(file, CAP - 1, CAP, () -> ++checks[0] == 4));
            assertEquals(4, checks[0]);
            Thread.currentThread().interrupt();
            try {
                rejects(InterruptedIOException.class,
                        () -> KnowledgeBoundedFileReader.read(file, CAP - 1, CAP, null));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            Files.write(file.toPath(), new byte[0]);
            final int[] eof = {0};
            rejects(InterruptedIOException.class,
                    () -> KnowledgeBoundedFileReader.read(file, 0, CAP, () -> ++eof[0] == 2));
            assertEquals(2, eof[0]);
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
