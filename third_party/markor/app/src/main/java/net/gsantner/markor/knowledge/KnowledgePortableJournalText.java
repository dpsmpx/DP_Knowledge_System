/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Load exactly one authenticated journal snapshot; never decode with replacement. */
final class KnowledgePortableJournalText {
    private KnowledgePortableJournalText() { }

    static String read(final KnowledgeMigrationPackage.Verified verified,
            final String expectedHash) throws IOException {
        return read(verified, expectedHash, () -> true);
    }

    static String read(final KnowledgeMigrationPackage.Verified verified,
            final String expectedHash, final KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)) {
            throw new IOException("Portable workspace package required");
        }
        KnowledgeMigrationPackage.Entry journal = null;
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            if (KnowledgeMigrationPackage.PORTABLE_JOURNAL.equals(entry.path)) {
                if (journal != null) throw new IOException("Duplicate portable journal");
                journal = entry;
            }
        }
        if (journal == null || !journal.sha256.equals(expectedHash)) {
            throw new IOException("Portable journal preview changed");
        }
        return readSnapshot(verified.stagedFile(journal), journal.bytes, expectedHash, access);
    }

    static String readSnapshot(final File file, final long expectedBytes,
            final String expectedHash) throws IOException {
        return readSnapshot(file, expectedBytes, expectedHash, () -> true);
    }

    static String readSnapshot(final File file, final long expectedBytes,
            final String expectedHash, final KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (file == null || !file.isFile() || expectedBytes < 1
                || expectedBytes > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES
                || expectedHash == null || !expectedHash.matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid portable journal snapshot");
        }
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            // One bounded byte array, shared by SHA-256 and strict UTF-8 decode.
            // No ByteArrayOutputStream growth or toByteArray copy.
            final byte[] bytes = new byte[(int) expectedBytes];
            int offset = 0;
            try (FileInputStream input = new FileInputStream(file)) {
                while (offset < bytes.length) {
                    KnowledgeWorkspaceOperations.requireReadAccess(access);
                    final int count = input.read(bytes, offset, Math.min(8192, bytes.length - offset));
                    if (count <= 0) throw new IOException("Portable journal truncated");
                    digest.update(bytes, offset, count);
                    offset += count;
                }
                KnowledgeWorkspaceOperations.requireReadAccess(access);
                if (input.read() != -1) throw new IOException("Portable journal grew");
            }
            final StringBuilder hash = new StringBuilder(64);
            for (byte b : digest.digest()) {
                hash.append(Character.forDigit((b >>> 4) & 15, 16));
                hash.append(Character.forDigit(b & 15, 16));
            }
            if (offset != expectedBytes || !expectedHash.equals(hash.toString())) {
                throw new IOException("Portable journal changed");
            }
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            final String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            return text;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }
}
