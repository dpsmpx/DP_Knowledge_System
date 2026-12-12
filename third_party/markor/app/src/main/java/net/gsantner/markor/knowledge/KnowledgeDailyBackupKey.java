/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Password packet is bound to the exact device-local grant by GCM AAD. */
final class KnowledgeDailyBackupKey {
    private static final String ALIAS = "dpks_scoped_daily_backup_v1";
    private KnowledgeDailyBackupKey() { }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS) && create) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            generator.generateKey();
        }
        KeyStore.Entry entry = store.getEntry(ALIAS, null);
        if (!(entry instanceof KeyStore.SecretKeyEntry)) throw new IllegalStateException("Backup key unavailable");
        return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
    }

    static synchronized String seal(String grant, char[] password) throws Exception {
        KnowledgeBackupScope.decode(grant);
        if (password == null || password.length < 12 || password.length > 512)
            throw new IllegalArgumentException("Invalid password");
        byte[] plain = new byte[password.length * 2];
        ByteBuffer chars = ByteBuffer.wrap(plain);
        for (char c : password) chars.putChar(c);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(grant.getBytes(StandardCharsets.US_ASCII));
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != 12) throw new IllegalStateException("Invalid nonce");
            byte[] sealed = cipher.doFinal(plain);
            byte[] packet = ByteBuffer.allocate(12 + sealed.length).put(iv).put(sealed).array();
            try { return Base64.encodeToString(packet, Base64.NO_WRAP); }
            finally { Arrays.fill(packet, (byte) 0); Arrays.fill(sealed, (byte) 0); }
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    static synchronized char[] open(String grant, String encoded) throws Exception {
        KnowledgeBackupScope.decode(grant);
        if (encoded == null || encoded.length() > 1500) throw new IllegalStateException("Backup secret unavailable");
        byte[] packet = Base64.decode(encoded, Base64.NO_WRAP);
        try {
            if (packet.length < 52 || packet.length > 1052) throw new IllegalStateException("Bad sealed packet");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, packet, 0, 12));
            cipher.updateAAD(grant.getBytes(StandardCharsets.US_ASCII));
            byte[] plain = cipher.doFinal(packet, 12, packet.length - 12);
            try {
                if (plain.length < 24 || plain.length > 1024 || (plain.length & 1) != 0)
                    throw new IllegalStateException("Bad sealed password");
                char[] result = new char[plain.length / 2];
                ByteBuffer chars = ByteBuffer.wrap(plain);
                for (int i = 0; i < result.length; i++) result[i] = chars.getChar();
                return result;
            } finally { Arrays.fill(plain, (byte) 0); }
        } finally { Arrays.fill(packet, (byte) 0); }
    }
}
