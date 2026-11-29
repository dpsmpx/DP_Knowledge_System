/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Password-protected portable note snapshot. Never persists a password or key.
 *
 * v1: "DPKSN001" (8 bytes), random salt (16), random nonce (12), AES-256-GCM
 * ciphertext and 16-byte tag. The header/salt/nonce are authenticated as AAD.
 * PBKDF2-HMAC-SHA1 with 600,000 iterations works on Android API 24+.
 *
 * The five-character minimum is a UX policy, not a claim that a weak password
 * is resistant to offline guessing. Recommend a long, unique passphrase.
 */
public final class KnowledgeNotesCrypto {
    private static final byte[] HEADER = new byte[]{
            'D', 'P', 'K', 'S', 'N', '0', '0', '1'
    };
    private static final int SALT_BYTES = 16;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int ITERATIONS = 600_000;
    public static final int MAX_PLAINTEXT_BYTES = 32 * 1024 * 1024;
    private static final int MIN_ENVELOPE_BYTES = 8 + SALT_BYTES + NONCE_BYTES + TAG_BITS / 8;
    private static final int MAX_ENVELOPE_BYTES = MAX_PLAINTEXT_BYTES + MIN_ENVELOPE_BYTES;

    private KnowledgeNotesCrypto() {
    }

    public static byte[] encrypt(final byte[] plaintext, final char[] password)
            throws GeneralSecurityException {
        if (plaintext == null || plaintext.length == 0
                || plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new GeneralSecurityException("Invalid note snapshot size");
        }
        checkPassword(password);
        final byte[] salt = new byte[SALT_BYTES];
        final byte[] nonce = new byte[NONCE_BYTES];
        final SecureRandom random = new SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(nonce);
        final byte[] prefix = ByteBuffer.allocate(HEADER.length + salt.length + nonce.length)
                .put(HEADER).put(salt).put(nonce).array();
        final SecretKeySpec key = deriveKey(password, salt);
        final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(prefix);
        final byte[] ciphertext = cipher.doFinal(plaintext);
        return ByteBuffer.allocate(prefix.length + ciphertext.length)
                .put(prefix).put(ciphertext).array();
    }

    public static byte[] decrypt(final byte[] envelope, final char[] password)
            throws GeneralSecurityException {
        if (envelope == null || envelope.length < MIN_ENVELOPE_BYTES
                || envelope.length > MAX_ENVELOPE_BYTES) {
            throw new GeneralSecurityException("Invalid encrypted notes size");
        }
        checkPassword(password);
        final ByteBuffer input = ByteBuffer.wrap(envelope);
        final byte[] header = new byte[HEADER.length];
        input.get(header);
        if (!Arrays.equals(header, HEADER)) {
            throw new GeneralSecurityException("Unsupported encrypted notes format");
        }
        final byte[] salt = new byte[SALT_BYTES];
        final byte[] nonce = new byte[NONCE_BYTES];
        input.get(salt);
        input.get(nonce);
        final byte[] prefix = Arrays.copyOf(envelope, HEADER.length + SALT_BYTES + NONCE_BYTES);
        final byte[] ciphertext = new byte[input.remaining()];
        input.get(ciphertext);
        final SecretKeySpec key = deriveKey(password, salt);
        final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(prefix);
        final byte[] plaintext = cipher.doFinal(ciphertext);
        if (plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new GeneralSecurityException("Oversized decrypted notes");
        }
        return plaintext;
    }

    private static void checkPassword(final char[] password) throws GeneralSecurityException {
        if (password == null || Character.codePointCount(password, 0, password.length) < 5) {
            throw new GeneralSecurityException("Password requires at least five characters");
        }
    }

    private static SecretKeySpec deriveKey(final char[] password, final byte[] salt)
            throws GeneralSecurityException {
        final PBEKeySpec spec = new PBEKeySpec(password, salt, ITERATIONS, 256);
        try {
            final byte[] bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                    .generateSecret(spec).getEncoded();
            try {
                return new SecretKeySpec(bytes, "AES");
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }
}
