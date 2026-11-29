/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Map;

/** Atomic, encrypted-only note snapshot under Android's no-backup private files. */
public final class KnowledgePrivateNotesStore {
    private final AtomicFile storage;

    public KnowledgePrivateNotesStore(final Context context) {
        storage = new AtomicFile(new File(context.getNoBackupFilesDir(),
                "dpks-private-notes-v1.dpksn"));
    }

    public boolean exists() {
        // AtomicFile may need to recover a prior interrupted write. A .bak or
        // .new artifact must never be mistaken for an unconfigured vault.
        final File base = storage.getBaseFile();
        return base.isFile() || new File(base.getPath() + ".bak").isFile()
                || new File(base.getPath() + ".new").isFile();
    }

    public synchronized Map<String, byte[]> read(final char[] password)
            throws IOException, GeneralSecurityException {
        if (!exists()) throw new IOException("Private notes are not configured");
        final byte[] envelope;
        try (InputStream input = storage.openRead()) {
            envelope = readBounded(input, KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES + 64);
        }
        final byte[] plaintext = KnowledgeNotesCrypto.decrypt(envelope, password);
        try {
            return KnowledgeNotesArchive.decode(plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    public synchronized void write(final Map<String, byte[]> notes, final char[] password)
            throws IOException, GeneralSecurityException {
        final byte[] archive = KnowledgeNotesArchive.encode(notes);
        final byte[] envelope;
        try {
            envelope = KnowledgeNotesCrypto.encrypt(archive, password);
        } finally {
            Arrays.fill(archive, (byte) 0);
        }
        // Verify authentication/ZIP before replacing a previously-good vault.
        final byte[] verified = KnowledgeNotesCrypto.decrypt(envelope, password);
        try {
            if (KnowledgeNotesArchive.decode(verified).size() != notes.size()) {
                throw new IOException("Encrypted snapshot failed verification");
            }
        } finally {
            Arrays.fill(verified, (byte) 0);
        }
        FileOutputStream output = null;
        try {
            output = storage.startWrite();
            output.write(envelope);
            storage.finishWrite(output);
        } catch (IOException | RuntimeException failure) {
            if (output != null) storage.failWrite(output);
            throw failure;
        } finally {
            Arrays.fill(envelope, (byte) 0);
        }
    }

    public synchronized byte[] encryptedSnapshot(final char[] password)
            throws IOException, GeneralSecurityException {
        // A malformed or wrong-password source must never be exported as valid.
        read(password);
        try (InputStream input = storage.openRead()) {
            return readBounded(input, KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES + 64);
        }
    }

    public static byte[] readBounded(final InputStream input, final int maxBytes)
            throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted() || count > maxBytes - output.size()) {
                throw new IOException("Source exceeds limit or import cancelled");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
}
