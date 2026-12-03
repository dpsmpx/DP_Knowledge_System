/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class KnowledgeModelFilesTest {
    private static byte[] gguf() {
        final byte[] bytes = new byte[64];
        bytes[0] = 'G'; bytes[1] = 'G'; bytes[2] = 'U'; bytes[3] = 'F';
        bytes[4] = 3;
        for (int i = 8; i < bytes.length; i++) bytes[i] = (byte) i;
        return bytes;
    }

    @Test public void importIsPrivateImmutableAndMultipleVariantsRemainIndependent()
            throws Exception {
        final File root = Files.createTempDirectory("dpks-model-test").toFile();
        try {
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
            final KnowledgeModelFiles.Entry one = store.importFile(
                    new ByteArrayInputStream(gguf()), "../../Model\u202E.gguf",
                    KnowledgeModelPolicy.Role.GENERATION);
            assertEquals(64, one.bytes);
            assertEquals(KnowledgeModelFiles.Format.GGUF, one.format);
            assertFalse(one.name.contains("/"));
            assertFalse(one.name.contains("\u202E"));
            assertEquals(64, one.sha256.length());
            assertEquals(1, store.installed().size());
            final File orphan = new File(root, "model-previous-crash.part");
            assertTrue(orphan.createNewFile());
            assertTrue("New part files must survive a concurrent list", orphan.exists());
            assertEquals(1, store.installed().size());
            assertTrue("Fresh temp file needs a lock-acquisition grace period", orphan.exists());
            assertTrue(orphan.setLastModified(System.currentTimeMillis() - 120_000L));
            assertEquals(1, store.installed().size());
            assertFalse(orphan.exists());

            // Different class can reference the same private immutable blob.
            final KnowledgeModelFiles.Entry same = store.importFile(
                    new ByteArrayInputStream(gguf()), "same.gguf",
                    KnowledgeModelPolicy.Role.RERANKING);
            assertEquals(one.sha256, same.sha256);
            assertEquals(2, store.installed().size());
            assertTrue(store.delete(one));
            assertEquals(1, store.installed().size());
            assertTrue(store.delete(same));
            assertEquals(0, store.installed().size());
        } finally { cleanup(root); }
    }

    @Test public void listingThroughAnotherShelfCannotDeleteActiveModelImport()
            throws Exception {
        final File root = Files.createTempDirectory("dpks-model-active-import").toFile();
        final CountDownLatch firstChunk = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final KnowledgeModelFiles writer = new KnowledgeModelFiles(root);
        final KnowledgeModelFiles observer = new KnowledgeModelFiles(root);
        final Thread importThread = new Thread(() -> {
            try {
                writer.importFile(new ByteArrayInputStream(gguf()), "live.gguf",
                        KnowledgeModelPolicy.Role.GENERATION, "", written -> {
                            firstChunk.countDown();
                            try {
                                if (!release.await(10, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("Timed out waiting for list");
                                }
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(interrupted);
                            }
                        });
            } catch (Throwable problem) {
                failure.set(problem);
            }
        }, "dpks-active-model-import-test");
        importThread.start();
        try {
            try {
                assertTrue("Import did not reach a partial write",
                        firstChunk.await(10, TimeUnit.SECONDS));
                final File[] partials = root.listFiles((dir, name) ->
                        name.startsWith("model-") && name.endsWith(".part"));
                assertNotNull(partials);
                assertEquals(1, partials.length);
                assertTrue(partials[0].length() > 0);
                // Age the file while its real writer still holds the OS lock.
                assertTrue(partials[0].setLastModified(System.currentTimeMillis() - 120_000L));
                assertTrue(observer.installed().isEmpty());
                assertTrue("Cross-instance cleanup removed an active transfer", partials[0].exists());
            } finally {
                release.countDown();
                importThread.join(10_000L);
            }
            assertFalse("Model import worker never finished", importThread.isAlive());
            if (failure.get() != null) {
                throw new AssertionError("Import failed during concurrent list", failure.get());
            }
            assertEquals(1, observer.installed().size());
            assertEquals(64, observer.installed().get(0).bytes);
            final File[] leftovers = root.listFiles((dir, name) ->
                    name.startsWith("model-") && name.endsWith(".part"));
            assertNotNull(leftovers);
            assertEquals(0, leftovers.length);
        } finally {
            release.countDown();
            if (importThread.isAlive()) importThread.interrupt();
            importThread.join(2_000L);
            if (!importThread.isAlive()) cleanup(root);
        }
    }

    @Test public void secondShelfCannotRestartOrDiscardActiveTrustedCheckpoint()
            throws Exception {
        final File root = Files.createTempDirectory("dpks-model-active-resume").toFile();
        final byte[] bytes = gguf();
        final String trusted = sha256(bytes);
        final KnowledgeModelFiles writer = new KnowledgeModelFiles(root);
        final KnowledgeModelFiles other = new KnowledgeModelFiles(root);
        final CountDownLatch firstChunk = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread download = new Thread(() -> {
            try {
                writer.importResumed(new ByteArrayInputStream(bytes), "q4.gguf",
                        KnowledgeModelPolicy.Role.GENERATION, trusted, 0, written -> {
                            firstChunk.countDown();
                            try {
                                if (!release.await(10, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("Timed out waiting for other shelf");
                                }
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(interrupted);
                            }
                        });
            } catch (Throwable problem) {
                failure.set(problem);
            }
        }, "dpks-active-trusted-checkpoint-test");
        download.start();
        try {
            try {
                assertTrue("Trusted transfer did not reach a partial write",
                        firstChunk.await(10, TimeUnit.SECONDS));
                assertEquals(64, other.resumeBytes(trusted, "q4.gguf"));
                try {
                    other.discardResume(trusted, "q4.gguf");
                    fail("A second shelf discarded an active checkpoint");
                } catch (IOException expected) {
                    assertEquals("TRANSFER_BUSY", KnowledgeModelTransferDiagnostic.code(expected));
                }
                try {
                    other.importResumed(new ByteArrayInputStream(bytes), "q4.gguf",
                            KnowledgeModelPolicy.Role.RERANKING, trusted, 0, null);
                    fail("A second shelf restarted an active checkpoint");
                } catch (IOException expected) {
                    assertEquals("TRANSFER_BUSY", KnowledgeModelTransferDiagnostic.code(expected));
                }
                assertEquals(64, other.resumeBytes(trusted, "q4.gguf"));
                assertTrue(other.installed().isEmpty());
            } finally {
                release.countDown();
                download.join(10_000L);
            }
            assertFalse("Trusted transfer did not finish", download.isAlive());
            if (failure.get() != null) {
                throw new AssertionError("Trusted transfer was damaged", failure.get());
            }
            assertEquals(1, other.installed().size());
            assertEquals(trusted, other.installed().get(0).sha256);
            assertEquals(0, other.resumeBytes(trusted, "q4.gguf"));
        } finally {
            release.countDown();
            if (download.isAlive()) download.interrupt();
            download.join(2_000L);
            if (!download.isAlive()) cleanup(root);
        }
    }

    @Test public void corruptAndUnknownFilesNeverAppearAsInstalled() throws Exception {
        final File root = Files.createTempDirectory("dpks-model-reject").toFile();
        try {
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
            for (final String name : Arrays.asList("model.bin", "bad.apk", "data.zip")) {
                try {
                    store.importFile(new ByteArrayInputStream(gguf()), name,
                            KnowledgeModelPolicy.Role.EMBEDDING);
                    fail("Accepted unsupported extension: " + name);
                } catch (IOException expected) { }
            }
            final byte[] fake = gguf(); fake[0] = 'X';
            try {
                store.importFile(new ByteArrayInputStream(fake), "wrong.gguf",
                        KnowledgeModelPolicy.Role.EMBEDDING);
                fail("Accepted invalid GGUF magic");
            } catch (IOException expected) { }
            assertTrue(store.installed().isEmpty());
            assertEquals(0, countMetadata(root));
            final KnowledgeModelFiles.Entry onnx = store.importFile(
                    new ByteArrayInputStream(new byte[32]), "unverified.onnx",
                    KnowledgeModelPolicy.Role.EMBEDDING);
            assertEquals(KnowledgeModelFiles.Format.ONNX_UNVERIFIED, onnx.format);
            assertEquals(1, store.installed().size());
        } finally { cleanup(root); }
    }

    @Test public void cancellationLeavesNoVisibleModel() throws Exception {
        final File root = Files.createTempDirectory("dpks-model-cancel").toFile();
        try {
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
            Thread.currentThread().interrupt();
            try {
                store.importFile(new ByteArrayInputStream(gguf()), "stop.gguf",
                        KnowledgeModelPolicy.Role.GENERATION);
                fail("Interrupted model import completed");
            } catch (InterruptedIOException expected) { }
            finally { Thread.interrupted(); }
            assertTrue(store.installed().isEmpty());
            assertEquals(0, countMetadata(root));
        } finally { cleanup(root); }
    }

    @Test public void expectedDigestIsCheckedBeforeModelBecomesVisible() throws Exception {
        final File root = Files.createTempDirectory("dpks-model-checksum").toFile();
        try {
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
            final long[] observed = {0};
            try {
                store.importFile(new ByteArrayInputStream(gguf()), "weights.gguf",
                        KnowledgeModelPolicy.Role.GENERATION, repeat('0', 64),
                        size -> observed[0] = size);
                fail("Incorrect expected SHA-256 accepted");
            } catch (IOException expected) { }
            assertEquals(64, observed[0]);
            assertTrue(store.installed().isEmpty());
            assertEquals(0, countMetadata(root));

            final String digest = sha256(gguf());
            final KnowledgeModelFiles.Entry verified = store.importFile(
                    new ByteArrayInputStream(gguf()), "weights.gguf",
                    KnowledgeModelPolicy.Role.GENERATION, digest, null);
            assertEquals(digest, verified.sha256);
            assertEquals(1, store.installed().size());
        } finally { cleanup(root); }
    }

    @Test public void emptyTrustedCheckpointCanBeRestartedOrDiscarded() throws Exception {
        final File root = Files.createTempDirectory("dpks-empty-resume").toFile();
        try {
            final String digest = sha256(gguf());
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
            final File zero = new File(root, "resume-" + digest + ".gguf.part");
            assertTrue(zero.createNewFile());
            assertEquals(0, store.resumeBytes(digest, "q4.gguf"));
            store.discardResume(digest, "q4.gguf");
            assertFalse(zero.exists());
            assertTrue(store.installed().isEmpty());
        } finally { cleanup(root); }
    }

    @Test public void interruptedTrustedTransferResumesAndWrongDigestRemovesCheckpoint()
            throws Exception {
        final File root = Files.createTempDirectory("dpks-model-resume-qa").toFile();
        try {
            final byte[] bytes = gguf();
            final String trusted = sha256(bytes);
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
            try (InputStream broken = new FilterInputStream(
                    new ByteArrayInputStream(Arrays.copyOf(bytes, 20))) {
                @Override public int read(final byte[] target, final int offset, final int length)
                        throws IOException {
                    final int result = super.read(target, offset, length);
                    if (result < 0) throw new IOException("Synthetic interrupted source");
                    return result;
                }
            }) {
                store.importResumed(broken, "qa.gguf", KnowledgeModelPolicy.Role.EMBEDDING,
                        trusted, 0, null);
                fail("Interrupted transfer was accepted");
            } catch (IOException expected) { }
            assertEquals(20, store.resumeBytes(trusted, "qa.gguf"));
            assertTrue(store.installed().isEmpty());

            try {
                store.importResumed(new ByteArrayInputStream(bytes), "qa.gguf",
                        KnowledgeModelPolicy.Role.EMBEDDING, trusted, 19, null);
                fail("Wrong offset was accepted");
            } catch (IOException expected) { }
            assertEquals(20, store.resumeBytes(trusted, "qa.gguf"));

            final long[] progress = {0};
            final KnowledgeModelFiles.Entry result = store.importResumed(
                    new ByteArrayInputStream(Arrays.copyOfRange(bytes, 20, bytes.length)),
                    "qa.gguf", KnowledgeModelPolicy.Role.EMBEDDING, trusted, 20,
                    copied -> progress[0] = copied);
            assertEquals(64, result.bytes);
            assertEquals(trusted, result.sha256);
            assertEquals(64, progress[0]);
            assertEquals(0, store.resumeBytes(trusted, "qa.gguf"));
            assertEquals(1, store.installed().size());

            final String invalid = repeat('0', 64);
            try {
                store.importResumed(new ByteArrayInputStream(bytes), "wrong.gguf",
                        KnowledgeModelPolicy.Role.RERANKING, invalid, 0, null);
                fail("Bad digest was accepted");
            } catch (IOException expected) { }
            assertEquals(0, store.resumeBytes(invalid, "wrong.gguf"));
            assertEquals(1, store.installed().size());
            assertTrue(store.delete(result));
            assertTrue(store.installed().isEmpty());
        } finally { cleanup(root); }
    }

    @Test public void importedModelNamesCannotInjectUnicodeLineSeparators() {
        final String normalized = KnowledgeModelFiles.safeName(
                "safe\u2028[forged model]\u2029\u202E.gguf");
        assertFalse(normalized.contains("\u2028"));
        assertFalse(normalized.contains("\u2029"));
        assertFalse(normalized.contains("\u202E"));
    }

    @Test public void unknownSizeImportChecksReserveBeforeEveryChunk() throws Exception {
        final File root = Files.createTempDirectory("dpks-model-space-stream").toFile();
        try {
            final long reserve = 16L * 1024L * 1024L;
            final int[] checks = {0};
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root,
                    folder -> ++checks[0] <= 2 ? reserve + 40 : reserve + 8);
            try {
                store.importFile(new ByteArrayInputStream(gguf()) {
                    @Override public synchronized int read(final byte[] target,
                                                           final int offset, final int length) {
                        return super.read(target, offset, Math.min(16, length));
                    }
                }, "unknown.gguf", KnowledgeModelPolicy.Role.GENERATION);
                fail("Unknown-size stream bypassed reserve before second chunk");
            } catch (IOException expected) {
                assertEquals("Insufficient space for safe model transfer", expected.getMessage());
            }
            assertEquals(3, checks[0]);
            assertTrue(store.installed().isEmpty());
            assertEquals(0, root.listFiles().length);
        } finally { cleanup(root); }
    }

    @Test public void capacityGateRejectsAnnouncedOverflowWithoutWriting() throws Exception {
        final File root = Files.createTempDirectory("dpks-model-space-preflight").toFile();
        try {
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root,
                    folder -> 16L * 1024L * 1024L + 128);
            store.requireAdditionalCapacity(128);
            for (final long impossible : new long[]{129, Long.MAX_VALUE}) {
                try {
                    store.requireAdditionalCapacity(impossible);
                    fail("Allowed transfer larger than reserve-safe available space");
                } catch (IOException expected) {
                    assertEquals("Insufficient space for safe model transfer", expected.getMessage());
                }
            }
            assertEquals(0, root.listFiles().length);
        } finally { cleanup(root); }
    }

    @Test public void repeatedZeroReadsCannotSpinForeverOrRegisterModels() throws Exception {
        for (final boolean resumed : new boolean[]{false, true}) {
            final File root = Files.createTempDirectory("dpks-model-zero-reads").toFile();
            try {
                final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
                final int[] reads = {0};
                try (InputStream stalled = zeroReadStream(reads)) {
                    if (resumed) {
                        store.importResumed(stalled, "stalled.gguf",
                                KnowledgeModelPolicy.Role.EMBEDDING, sha256(gguf()), 0, null);
                    } else {
                        store.importFile(stalled, "stalled.gguf",
                                KnowledgeModelPolicy.Role.EMBEDDING);
                    }
                    fail("A stalled model stream was accepted");
                } catch (IOException expected) {
                    assertEquals("Model stream stalled", expected.getMessage());
                }
                assertEquals(KnowledgeModelFiles.MAX_ZERO_READS, reads[0]);
                assertTrue(store.installed().isEmpty());
                assertEquals(0, root.listFiles().length);
            } finally { cleanup(root); }
        }
    }

    @Test public void transientZeroReadsDoNotRejectValidModelBytes() throws Exception {
        final File root = Files.createTempDirectory("dpks-model-transient-zero").toFile();
        try {
            final KnowledgeModelFiles store = new KnowledgeModelFiles(root);
            final int[] attempts = {0};
            try (InputStream flaky = new FilterInputStream(new ByteArrayInputStream(gguf())) {
                @Override public int read(final byte[] target, final int offset, final int length)
                        throws IOException {
                    if (++attempts[0] <= 3) return 0;
                    return super.read(target, offset, length);
                }
            }) {
                final KnowledgeModelFiles.Entry result = store.importFile(flaky, "valid.gguf",
                        KnowledgeModelPolicy.Role.EMBEDDING);
                assertEquals(64, result.bytes);
                assertEquals(1, store.installed().size());
                assertTrue(store.delete(result));
            }
        } finally { cleanup(root); }
    }

    private static InputStream zeroReadStream(final int[] reads) {
        return new InputStream() {
            @Override public int read() {
                reads[0]++;
                return 0;
            }

            @Override public int read(final byte[] buffer, final int offset, final int length) {
                reads[0]++;
                return 0;
            }
        };
    }

    private static String repeat(final char ch, final int length) {
        final char[] chars = new char[length];
        Arrays.fill(chars, ch);
        return new String(chars);
    }

    private static String sha256(final byte[] bytes) throws Exception {
        final byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        final StringBuilder result = new StringBuilder();
        for (final byte b : digest) result.append(String.format("%02x", b & 0xff));
        return result.toString();
    }

    private static int countMetadata(final File root) {
        int n = 0;
        final File[] files = root.listFiles();
        if (files != null) for (final File file : files) {
            if (file.getName().endsWith(".meta")) n++;
        }
        return n;
    }

    private static void cleanup(final File root) {
        final File[] children = root.listFiles();
        if (children != null) for (final File child : children) child.delete();
        root.delete();
    }
}
