/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** Scoped encrypted inbox; only explicit authenticated review delegates journal writes. */
final class KnowledgeScopedPeerInbox {
    static final String DIRECTORY = "knowledge_scoped_peer_v1";
    private static final String ALIAS = "dpks_scoped_peer_inbox_aes256_v1";
    private static final byte[] MAGIC = "DPKSI002".getBytes(StandardCharsets.US_ASCII);
    private static final String NAME = "[0-9a-f]{64}_[0-9a-f]{64}\\.dpkspeer";
    private static final int MAX = KnowledgeJournalCrypto.MAX_JOURNAL_BYTES + 8192;
    private static final int MAX_RECORDS = 100;
    private KnowledgeScopedPeerInbox() { }

    private static File directory(File parent, String name, boolean create) throws IOException {
        File dir = new File(parent, name);
        if (!dir.equals(dir.getCanonicalFile()) || (dir.exists() && !dir.isDirectory()))
            throw new IOException("Peer directory redirected");
        if (create && !dir.isDirectory() && !dir.mkdir()) throw new IOException("Cannot create peer directory");
        return dir;
    }

    static File base(Context context, boolean create) throws IOException {
        File base = context.getNoBackupFilesDir().getCanonicalFile();
        return directory(base, DIRECTORY, create);
    }

    private static File scoped(Context context, File root, String scope, boolean create,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
        return directory(base(context, create), scope, create);
    }

    static String recordName(String fingerprint, String commitment) throws IOException {
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")
                || commitment == null || !commitment.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid peer record identity");
        return fingerprint + "_" + commitment + ".dpkspeer";
    }

    private static File record(File dir, String name) throws IOException {
        if (name == null || !name.matches(NAME)) throw new IOException("Invalid peer record");
        File file = new File(dir, name);
        if (!file.equals(file.getCanonicalFile())) throw new IOException("Redirected peer record");
        return file;
    }

    static boolean hasStoredRecords(File base) throws IOException {
        if (!base.exists()) return false;
        if (!base.equals(base.getCanonicalFile()) || !base.isDirectory())
            throw new IOException("Peer inbox root unavailable");
        File[] scopes = base.listFiles();
        if (scopes == null) throw new IOException("Peer inbox inventory unavailable");
        for (File scope : scopes) {
            if (!scope.getName().matches("[0-9a-f]{64}_(SCOPED|LEGACY_BOUND)")) continue;
            if (!scope.equals(scope.getCanonicalFile()) || !scope.isDirectory())
                throw new IOException("Peer scope unavailable");
            File[] files = scope.listFiles();
            if (files == null) throw new IOException("Peer scope inventory unavailable");
            for (File file : files) if (file.getName().matches(NAME)) {
                if (!file.equals(file.getCanonicalFile()) || !file.isFile())
                    throw new IOException("Peer record unavailable");
                return true;
            }
        }
        return false;
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS)) {
            if (!create) throw new IOException("Peer inbox key unavailable");
            KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        return ((KeyStore.SecretKeyEntry) keys.getEntry(ALIAS, null)).getSecretKey();
    }

    static byte[] aad(String scope, String name) {
        return ("DPKSI002\n" + scope + "\n" + name).getBytes(StandardCharsets.US_ASCII);
    }

    static String[] list(Context context, File root, String scope,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        File dir = scoped(context, root, scope, false, access);
        if (!dir.exists()) return new String[0];
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Peer inbox unavailable");
        ArrayList<String> names = new ArrayList<>();
        for (File file : files) if (file.getName().matches(NAME)) {
            if (!file.isFile() || !file.equals(file.getCanonicalFile()))
                throw new IOException("Peer record unavailable");
            names.add(file.getName());
        }
        if (names.size() > MAX_RECORDS) throw new IOException("Peer inbox capacity exceeded");
        Collections.sort(names);
        return names.toArray(new String[0]);
    }

    private static String[] commitments(Context context, byte[] journal, KnowledgePeerTransport.Preview preview,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        JSONObject result = KnowledgePythonBridge.peerJournalCommitments(context,
                KnowledgePeerTransport.text(journal), preview.sha);
        org.json.JSONArray values = result.getJSONArray("commitments");
        if (!"dpksys.backup.v1".equals(result.getString("protocol"))
                || !preview.sha.equals(result.getString("sha256"))
                || !preview.head.equals(result.getString("head"))
                || values.length() != preview.count || values.length() < 1 || values.length() > 100000)
            throw new IOException("Peer commitment inventory changed");
        String[] commits = new String[values.length()];
        for (int i = 0; i < commits.length; i++) {
            commits[i] = values.getString(i);
            if (!commits[i].matches("[0-9a-f]{64}")) throw new IOException("Invalid peer commitment");
        }
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        return commits;
    }

    static KnowledgePeerTransport.Preview save(Context context, File root, String scope,
            KnowledgePortableArchive.PeerPayload payload, KnowledgeWorkspaceOperations.Access access) throws Exception {
        KnowledgePeerTransport.Preview preview = KnowledgePeerTransport.validatePayload(context, root, scope, payload, access);
        String[] commits = commitments(context, payload.journal, preview, access);
        String name = recordName(preview.fingerprint, commits[commits.length - 1]);
        String[] records = list(context, root, scope, access);
        File dir = scoped(context, root, scope, true, access), target = record(dir, name);
        if (target.exists()) {
            KnowledgePeerTransport.Preview existing = open(context, root, scope, name, access);
            if (!existing.head.equals(preview.head) || !existing.fingerprint.equals(preview.fingerprint))
                throw new IOException("Peer identity changed");
        } else if (records.length >= MAX_RECORDS) throw new IOException("Peer inbox full");
        KnowledgeScopedPeerHighWater.observe(context, root, scope, preview.fingerprint, commits, access);
        if (target.exists()) { preview.retention = 2; return preview; }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(payload.proof.length); out.write(payload.proof);
            out.writeInt(payload.journal.length); out.write(payload.journal);
        }
        byte[] plain = bytes.toByteArray(), sealed;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(!hasStoredRecords(base(context, false))));
        cipher.updateAAD(aad(scope, name));
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != 12) throw new IOException("Invalid peer nonce");
        try { sealed = cipher.doFinal(plain); } finally { Arrays.fill(plain, (byte) 0); }
        File temp = File.createTempFile(".peer-", ".new", dir);
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(MAGIC); out.write(iv); out.write(sealed); out.getFD().sync();
            }
            KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
            Os.link(temp.getAbsolutePath(), target.getAbsolutePath());
            KnowledgePeerTransport.Preview readback = open(context, root, scope, name, access);
            if (!preview.sha.equals(readback.sha)) throw new IOException("Peer readback differs");
            preview.retention = 1;
            return preview;
        } finally { temp.delete(); }
    }

    interface AuthenticatedRead<T> {
        T run(KnowledgePortableArchive.PeerPayload payload, KnowledgePeerTransport.Preview preview) throws Exception;
    }

    static KnowledgePeerTransport.Preview open(Context context, File root, String scope, String name,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        return readAuthenticated(context, root, scope, name, access, (payload, preview) -> preview);
    }

    static JSONObject compare(Context context, File root, String scope, String name,
            String localSha, String remoteSha, int offset, int detailSeq,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        return readAuthenticated(context, root, scope, name, access, (payload, preview) -> {
            if (!remoteSha.isEmpty() && !remoteSha.equals(preview.sha))
                throw new IOException("Foreign branch changed since review");
            KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
            File workspace = KnowledgeWorkspaceRoute.inspect(context.getNoBackupFilesDir(), root).workspace;
            File journal = new File(workspace, "data/formal/journal.jsonl");
            if (!journal.equals(journal.getCanonicalFile()) || (journal.exists() && !journal.isFile()))
                throw new IOException("Local journal path unavailable");
            JSONObject result = KnowledgePythonBridge.peerJournalCompare(context, workspace.getAbsolutePath(),
                    KnowledgePeerTransport.text(payload.journal), preview.sha, localSha, offset, detailSeq, preview.fingerprint, root.getCanonicalPath());
            if (!preview.sha.equals(result.getString("remote_sha256")) || !result.getBoolean("read_only"))
                throw new IOException("Unexpected peer comparison");
            KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
            result.put("peer_grant", preview.grant);
            return result;
        });
    }

    static JSONObject review(Context context, File root, String scope, String name,
            String localSha, String remoteSha, String grant, int seq, String verdict, String plan,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        return readAuthenticated(context, root, scope, name, access, (payload, preview) -> {
            if (!preview.sha.equals(remoteSha) || !preview.grant.equals(grant))
                throw new IOException("Foreign branch or pairing changed after confirmation");
            KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
            File workspace = KnowledgeWorkspaceRoute.inspect(context.getNoBackupFilesDir(), root).workspace;
            File journal = new File(workspace, "data/formal/journal.jsonl");
            if (!journal.equals(journal.getCanonicalFile()) || (journal.exists() && !journal.isFile()))
                throw new IOException("Local journal path unavailable");
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            JSONObject result = KnowledgePythonBridge.recordPeerReview(context, workspace.getAbsolutePath(),
                    KnowledgePeerTransport.text(payload.journal), remoteSha, localSha,
                    preview.fingerprint, seq, verdict, root.getCanonicalPath(), plan);
            if (!verdict.equals(result.getString("verdict"))) throw new IOException("Unexpected review result");
            return result;
        });
    }

    private static <T> T readAuthenticated(Context context, File root, String scope, String name,
            KnowledgeWorkspaceOperations.Access access, AuthenticatedRead<T> action) throws Exception {
        File file = record(scoped(context, root, scope, false, access), name);
        if (!file.isFile() || file.length() <= MAGIC.length + 12 + 16 || file.length() > MAX)
            throw new IOException("Peer record unavailable");
        byte[] packet = new byte[(int) file.length()];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(packet);
            if (in.read() != -1) throw new IOException("Peer record changed");
        }
        if (!Arrays.equals(MAGIC, Arrays.copyOfRange(packet, 0, MAGIC.length)))
            throw new IOException("Unknown peer record");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, packet, MAGIC.length, 12));
        cipher.updateAAD(aad(scope, name));
        byte[] plain = cipher.doFinal(packet, MAGIC.length + 12, packet.length - MAGIC.length - 12);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            int proofSize = in.readInt();
            if (proofSize < 1 || proofSize > 4096) throw new IOException("Invalid peer proof size");
            byte[] proof = new byte[proofSize];
            in.readFully(proof);
            int size = in.readInt();
            if (size < 1 || size > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES || size != in.available())
                throw new IOException("Invalid journal size");
            byte[] journal = new byte[size];
            in.readFully(journal);
            try (KnowledgePortableArchive.PeerPayload payload = new KnowledgePortableArchive.PeerPayload(journal, proof)) {
                KnowledgePeerTransport.Preview preview = KnowledgePeerTransport.validatePayload(context, root, scope, payload, access);
                String[] commits = commitments(context, payload.journal, preview, access);
                if (!name.equals(recordName(preview.fingerprint, commits[commits.length - 1])))
                    throw new IOException("Peer record identity mismatch");
                KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
                return action.run(payload, preview);
            }
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    static void delete(Context context, File root, String scope, String name,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        File file = record(scoped(context, root, scope, false, access), name);
        KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
        if (!file.isFile() || !file.delete()) throw new IOException("Cannot remove selected peer record");
        // Never mutate high-water state, even for revoked devices.
    }
}
