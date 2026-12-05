/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Explicit device-local checkpoint. Separate from vault, journal, automatic backup,
 * settings transfer and downloaded model shelf. No default save or load. */
final class KnowledgePersonalizationStore {
    private static final String ALIAS = "dpks_personalization_checkpoint_v1";
    private static final int NONCE = 12, TAG = 16;
    private static final int MAX_PACKET = KnowledgePersonalizationHistory.MAX_BYTES + NONCE + TAG;
    private KnowledgePersonalizationStore() { }

    private static void require(BooleanSupplier live) throws IOException {
        if (Thread.currentThread().isInterrupted() || live == null || !live.getAsBoolean())
            throw new IOException("Personalization access expired");
    }

    private static AtomicFile record(Context context, String rootKey) throws IOException {
        if (rootKey == null || !rootKey.matches("[0-9a-f]{64}")) throw new IOException("Invalid workspace");
        final File base = context.getNoBackupFilesDir().getCanonicalFile();
        final File file = new File(base,"dpks-personalization-v1-"+rootKey+".bin");
        if (!file.equals(file.getCanonicalFile())) throw new IOException("Invalid checkpoint path");
        return new AtomicFile(file);
    }

    private static byte[] aad(String rootKey) {
        return ("dpks-personalization-checkpoint-v1\n"+rootKey).getBytes(StandardCharsets.US_ASCII);
    }

    private static SecretKey key(boolean create) throws Exception {
        final KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS) && create) {
            final KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            gen.generateKey();
        }
        final KeyStore.Entry entry = store.getEntry(ALIAS,null);
        if (!(entry instanceof KeyStore.SecretKeyEntry)) throw new IOException("Checkpoint key unavailable");
        return ((KeyStore.SecretKeyEntry)entry).getSecretKey();
    }

    static synchronized String save(Context context, String rootKey,
            List<KnowledgePersonalizationModel.Example> labels, KnowledgePersonalizationModel.Model model,
            BooleanSupplier live) throws Exception {
        require(live);
        final AtomicFile file = record(context,rootKey);
        // Read old authenticated history first. Corruption/key loss is not
        // treated as an empty history; only an actually absent record is.
        final List<KnowledgePersonalizationModel.Checkpoint> old;
        if (hasRecord(file)) old = read(file,rootKey,live);
        else old = java.util.Collections.emptyList();
        final byte[] current = KnowledgePersonalizationModel.encodeCheckpoint(labels,model);
        final KnowledgePersonalizationModel.Checkpoint checkpoint;
        try { checkpoint = KnowledgePersonalizationModel.decodeCheckpoint(current); }
        finally { Arrays.fill(current,(byte)0); }
        final byte[] plain = KnowledgePersonalizationHistory.encode(
                KnowledgePersonalizationHistory.prepend(old,checkpoint));
        byte[] sealed = null;
        FileOutputStream stream = null;
        try {
            final String version = checkpoint.version;
            final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key(true));
            cipher.updateAAD(aad(rootKey));
            final byte[] iv = cipher.getIV();
            if (iv == null || iv.length != NONCE) throw new IOException("Invalid nonce");
            sealed = cipher.doFinal(plain);
            require(live);
            stream = file.startWrite();
            stream.write(iv); stream.write(sealed);
            stream.getFD().sync();
            require(live);
            file.finishWrite(stream); stream = null;
            return version;
        } finally {
            if (stream != null) file.failWrite(stream);
            Arrays.fill(plain,(byte)0);
            if (sealed != null) Arrays.fill(sealed,(byte)0);
        }
    }

    static synchronized List<KnowledgePersonalizationModel.Checkpoint> load(Context context,
            String rootKey, BooleanSupplier live) throws Exception {
        require(live);
        return read(record(context,rootKey),rootKey,live);
    }

    private static boolean hasRecord(AtomicFile file) {
        final File base = file.getBaseFile();
        return base.exists() || new File(base.getPath()+".bak").exists()
                || new File(base.getPath()+".new").exists();
    }

    private static List<KnowledgePersonalizationModel.Checkpoint> read(AtomicFile file,
            String rootKey, BooleanSupplier live) throws Exception {
        require(live);
        final byte[] packet;
        try (FileInputStream in = file.openRead()) {
            final long size = in.getChannel().size();
            if (size < NONCE+TAG+13 || size > MAX_PACKET) throw new IOException("Invalid encrypted checkpoint size");
            packet = new byte[(int)size];
            int offset=0;
            while (offset<packet.length) {
                require(live);
                int n=in.read(packet,offset,packet.length-offset);
                if(n<=0)throw new IOException("Truncated checkpoint");
                offset+=n;
            }
            if(in.read()!=-1)throw new IOException("Checkpoint changed");
        }
        byte[] plain=null;
        try {
            final Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,packet,0,NONCE));
            cipher.updateAAD(aad(rootKey));
            plain=cipher.doFinal(packet,NONCE,packet.length-NONCE);
            require(live);
            return KnowledgePersonalizationHistory.decode(plain);
        } finally {
            Arrays.fill(packet,(byte)0);
            if(plain!=null)Arrays.fill(plain,(byte)0);
        }
    }

    static synchronized void delete(Context context, String rootKey, BooleanSupplier live) throws Exception {
        require(live);
        final AtomicFile file=record(context,rootKey);
        file.delete();
        final File base=file.getBaseFile();
        if(base.exists() || new File(base.getPath()+".bak").exists()
                || new File(base.getPath()+".new").exists())
            throw new IOException("Checkpoint deletion incomplete");
    }
}
