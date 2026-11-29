/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Single-use, process-local handoff into the encrypted notebook.
 * Android Intent receives an opaque token ONLY, never plaintext or passwords.
 * Nothing is written to external storage, saved state, or shared preferences.
 */
public final class KnowledgeBookQuoteTransfer {
    public static final String EXTRA_TOKEN = "net.gsantner.markor.dpks.BOOK_QUOTE_TOKEN";
    private static final long EXPIRES_AFTER_MS = 120_000;
    private static final int MAX_QUOTE_BYTES = 96_000;
    private static final ScheduledExecutorService cleanup = Executors.newSingleThreadScheduledExecutor(
            task -> {
                final Thread thread = new Thread(task, "dpks-private-quote-expiry");
                thread.setDaemon(true);
                return thread;
            });
    private static Pending queued;

    private KnowledgeBookQuoteTransfer() { }

    public static final class Pending {
        public final String name;
        public final byte[] markdown;
        private final String token;
        private final long createdNanos;

        private Pending(final String name, final byte[] bytes, final String token,
                        final long createdNanos) {
            this.name = name;
            markdown = bytes;
            this.token = token;
            this.createdNanos = createdNanos;
        }

        public void clear() { Arrays.fill(markdown, (byte) 0); }
    }

    public static synchronized String stage(final String filename, final byte[] markdown)
            throws IOException {
        if (!KnowledgeNotesArchive.validNotePath(filename) || markdown == null
                || markdown.length == 0 || markdown.length > MAX_QUOTE_BYTES) {
            throw new IOException("Invalid book quote handoff");
        }
        if (queued != null) queued.clear();
        final String token = UUID.randomUUID().toString();
        queued = new Pending(filename, markdown.clone(), token, System.nanoTime());
        // Expire proactively, even if the destination Activity never opens.
        // The runnable captures only the opaque token, not the plaintext.
        cleanup.schedule(() -> cancel(token), EXPIRES_AFTER_MS, TimeUnit.MILLISECONDS);
        return token;
    }

    public static synchronized Pending consume(final String token) {
        if (queued == null || token == null || !queued.token.equals(token)) return null;
        final Pending value = queued;
        queued = null;
        if (System.nanoTime() - value.createdNanos
                > TimeUnit.MILLISECONDS.toNanos(EXPIRES_AFTER_MS)) {
            value.clear();
            return null;
        }
        return value;
    }

    public static synchronized void cancel(final String token) {
        if (queued != null && token != null && token.equals(queued.token)) {
            queued.clear();
            queued = null;
        }
    }

    /** Never silently replace an existing user note, including a previous book quote. */
    public static String availableName(final String preferred, final Set<String> used)
            throws IOException {
        if (!KnowledgeNotesArchive.validNotePath(preferred) || used == null) {
            throw new IOException("Invalid quote filename");
        }
        if (!used.contains(preferred)) return preferred;
        final int dot = preferred.lastIndexOf('.');
        final String stem = preferred.substring(0, dot);
        final String extension = preferred.substring(dot);
        for (int i = 2; i <= 999; i++) {
            final String candidate = stem + "-" + i + extension;
            if (KnowledgeNotesArchive.validNotePath(candidate) && !used.contains(candidate)) {
                return candidate;
            }
        }
        throw new IOException("No available quote filename");
    }
}
