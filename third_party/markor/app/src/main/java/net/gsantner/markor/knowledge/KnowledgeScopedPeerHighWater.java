/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Independent, non-clearable-via-inbox high-water history for paired journal
 * signatures. Store full SHA-256 commitments of all proper ancestors, not only the most
 * recent head: this rejects old signed prefixes without misclassifying forks.
 * Persisted in noBackupFilesDir with a separate Android Keystore AES-GCM key.
 */
final class KnowledgeScopedPeerHighWater {
    private static final String ALIAS = "dpks_scoped_peer_highwater_aes256_v1";
    private static final String FILE = "highwater.dat";
    private static final byte[] MAGIC = "DPKSHW02".getBytes(StandardCharsets.US_ASCII);
    private static final int VERSION = 2;
    private static final int IV_BYTES = 12;
    private static final int MAX_PREFIXES = 100_000;
    private static final int MAX_ENCRYPTED_BYTES = 18_000_000;
    private static final String DIGEST_PATTERN = "[0-9a-f]{64}";

    private KnowledgeScopedPeerHighWater() { }

    private static String hex(final byte[] bytes) {
        final char[] digits = "0123456789abcdef".toCharArray();
        final char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            chars[2 * i] = digits[(bytes[i] >>> 4) & 15];
            chars[2 * i + 1] = digits[bytes[i] & 15];
        }
        return new String(chars);
    }

    private static String digest(final byte[] source) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(source));
    }

    static String signer(String scope, String fingerprint) throws Exception {
        KnowledgeScopedPeerIdentity.trustKey(scope, fingerprint);
        return digest((scope + ":" + fingerprint).getBytes(StandardCharsets.US_ASCII));
    }

    /** Full commitments are computed from the validated journal chain.
     * Alternate whitespace/JSON serialization cannot evade this rule. */
    static void recordAncestors(Map<String, Set<String>> history, String signer, String[] ids) throws IOException {
        if (signer == null || !signer.matches(DIGEST_PATTERN) || ids == null
                || ids.length < 1 || ids.length > MAX_PREFIXES) throw new IOException("Invalid peer history");
        Set<String> seen = history.get(signer);
        Set<String> updated = seen == null ? new HashSet<>() : new HashSet<>(seen);
        for (String id : ids) if (id == null || !id.matches(DIGEST_PATTERN))
            throw new IOException("Invalid authenticated history commitment");
        if (updated.contains(ids[ids.length - 1]))
            throw new IOException("Observed peer rollback");
        for (int i = 0; i < ids.length - 1; i++) updated.add(ids[i]);
        int total = updated.size();
        for (Map.Entry<String, Set<String>> entry : history.entrySet())
            if (!signer.equals(entry.getKey())) total += entry.getValue().size();
        if (total > MAX_PREFIXES) throw new IOException("Protected high-water history full");
        if (!updated.isEmpty()) history.put(signer, updated);
    }

    private static KeyStore store() throws Exception {
        final KeyStore value = KeyStore.getInstance("AndroidKeyStore");
        value.load(null);
        return value;
    }

    private static SecretKey secret(final KeyStore store, final boolean allowCreate)
            throws Exception {
        if (!store.containsAlias(ALIAS)) {
            if (!allowCreate) throw new SecurityException("Protected high-water key missing");
            final KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        return ((KeyStore.SecretKeyEntry) store.getEntry(ALIAS, null)).getSecretKey();
    }

    private static Map<String, Set<String>> read(final File file, final SecretKey key)
            throws Exception {
        if (!file.isFile() || file.length() <= MAGIC.length + IV_BYTES + 16
                || file.length() > MAX_ENCRYPTED_BYTES)
            throw new SecurityException("Protected high-water ledger missing or invalid");
        final byte[] packet = new byte[(int) file.length()];
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            input.readFully(packet);
            if (input.read() != -1) throw new IOException("High-water ledger changed during read");
        }
        if (!Arrays.equals(MAGIC, Arrays.copyOfRange(packet, 0, MAGIC.length)))
            throw new SecurityException("Unknown high-water ledger version");
        final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key,
                new GCMParameterSpec(128, packet, MAGIC.length, IV_BYTES));
        cipher.updateAAD(MAGIC);
        final byte[] plain = cipher.doFinal(packet, MAGIC.length + IV_BYTES,
                packet.length - MAGIC.length - IV_BYTES);
        try {
            return decode(plain);
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    static Map<String, Set<String>> decode(final byte[] plain) throws Exception {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(plain))) {
            if (input.readInt() != VERSION) throw new SecurityException("Unknown high-water version");
            final int count = input.readInt();
            if (count < 0 || count > MAX_PREFIXES) throw new IOException("Invalid ledger count");
            final Map<String, Set<String>> result = new HashMap<>();
            for (int i = 0; i < count; i++) {
                final String fingerprint = input.readUTF();
                final String hash = input.readUTF();
                if (!fingerprint.matches(DIGEST_PATTERN) || !hash.matches(DIGEST_PATTERN)
                        || !result.computeIfAbsent(fingerprint, unused -> new HashSet<>()).add(hash))
                    throw new SecurityException("Invalid or duplicate high-water marker");
            }
            if (input.available() != 0) throw new SecurityException("Trailing high-water data");
            return result;
        }
    }

    static byte[] encode(final Map<String, Set<String>> history) throws Exception {
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(data)) {
            output.writeInt(VERSION);
            int count = 0;
            for (final Set<String> prefixes : history.values()) count += prefixes.size();
            if (count > MAX_PREFIXES) throw new IOException("High-water ledger full");
            output.writeInt(count);
            for (final Map.Entry<String, Set<String>> entry : history.entrySet()) {
                for (final String hash : entry.getValue()) {
                    output.writeUTF(entry.getKey());
                    output.writeUTF(hash);
                }
            }
        }
        final byte[] result = data.toByteArray();
        if (result.length > MAX_ENCRYPTED_BYTES - MAGIC.length - IV_BYTES - 16)
            throw new IOException("High-water history exceeds portable bound");
        return result;
    }

    private static void commit(final File destination, final SecretKey key,
                               final Map<String, Set<String>> history) throws Exception {
        final byte[] plain = encode(history);
        final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new SecureRandom());
        cipher.updateAAD(MAGIC);
        final byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_BYTES) throw new IOException("Bad high-water nonce");
        final byte[] sealed;
        try { sealed = cipher.doFinal(plain); }
        finally { Arrays.fill(plain, (byte) 0); }
        if (MAGIC.length + iv.length + sealed.length > MAX_ENCRYPTED_BYTES)
            throw new IOException("High-water ledger exceeds size bound");
        final File temp = File.createTempFile(".dpks-highwater-", ".new",
                destination.getParentFile());
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) {
                output.write(MAGIC);
                output.write(iv);
                output.write(sealed);
                output.getFD().sync();
            }
            if (!temp.renameTo(destination)) throw new IOException("Cannot commit high-water ledger");
        } finally { temp.delete(); }
    }

    /** No portable recovery/reset in this slice. Missing device state fails closed. */
    static void observe(Context context, File root, String scope, String fingerprint,
            String[] ids, KnowledgeWorkspaceOperations.Access access) throws Exception {
        KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
        File file = new File(KnowledgeScopedPeerInbox.base(context, true), FILE);
        if (!file.equals(file.getCanonicalFile())) throw new IOException("Redirected high-water ledger");
        KeyStore keys = store();
        boolean hasKey = keys.containsAlias(ALIAS);
        if (hasKey != file.isFile() || (!hasKey && file.exists()))
            throw new SecurityException("Protected high-water key or ledger unavailable");
        // Validate and check capacity before allocating any durable key.
        Map<String, Set<String>> history = hasKey ? read(file, secret(keys, false)) : new HashMap<>();
        recordAncestors(history, signer(scope, fingerprint), ids);
        KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
        commit(file, secret(keys, !hasKey), history);
    }
}
