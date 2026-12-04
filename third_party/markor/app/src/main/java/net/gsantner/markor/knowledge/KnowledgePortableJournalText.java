/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.ByteArrayOutputStream;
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
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) expectedBytes);
            try (FileInputStream input = new FileInputStream(file)) {
                final byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    KnowledgeWorkspaceOperations.requireReadAccess(access);
                    if (count > expectedBytes - bytes.size()) {
                        throw new IOException("Portable journal changed or read cancelled");
                    }
                    digest.update(buffer, 0, count);
                    bytes.write(buffer, 0, count);
                }
            }
            final StringBuilder hash = new StringBuilder(64);
            for (byte b : digest.digest()) {
                hash.append(Character.forDigit((b >>> 4) & 15, 16));
                hash.append(Character.forDigit(b & 15, 16));
            }
            if (bytes.size() != expectedBytes || !expectedHash.equals(hash.toString())) {
                throw new IOException("Portable journal changed");
            }
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            final String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            return text;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }
}
