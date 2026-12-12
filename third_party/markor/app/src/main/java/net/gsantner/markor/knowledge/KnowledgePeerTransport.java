/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.util.Base64;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Arrays;

/** Explicit journal-only exchange. Original #74 proof wire format; no
 * activation, persistence, network, or trust inference from a password. */
final class KnowledgePeerTransport {
    private static final byte[] DOMAIN = "DPKS-PEER-SNAPSHOT-V1\n".getBytes(StandardCharsets.US_ASCII);
    private static final String SCHEMA = "dpks-peer-journal-proof-v1";
    private static final int MAX_PACKET = KnowledgeJournalCrypto.MAX_JOURNAL_BYTES + 65536;
    private KnowledgePeerTransport() { }

    static final class Preview {
        final String fingerprint, head, sha, grant;
        final int count;
        int retention;
        Preview(String fingerprint, String head, String sha, int count, String grant) {
            this.fingerprint = fingerprint; this.head = head; this.sha = sha; this.count = count;
            this.grant = grant;
        }
    }

    private static byte[] hash(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    static byte[] signature(PrivateKey key, byte[] journal, long issued) throws Exception {
        Signature signing = Signature.getInstance("SHA256withECDSA");
        signing.initSign(key);
        signing.update(DOMAIN);
        signing.update(hash(journal));
        signing.update(ByteBuffer.allocate(8).putLong(issued).array());
        return signing.sign();
    }

    static boolean verifySignature(PublicKey key, byte[] journal, long issued, byte[] proof) throws Exception {
        if (proof == null || proof.length < 1 || proof.length > 128) return false;
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(key);
        verifier.update(DOMAIN);
        verifier.update(hash(journal));
        verifier.update(ByteBuffer.allocate(8).putLong(issued).array());
        return verifier.verify(proof);
    }

    static String text(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static byte[] read(InputStream input, int limit, KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        int n;
        while ((n = input.read(block)) != -1) {
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            if (n > limit - out.size()) throw new IOException("Peer transport exceeds bound");
            out.write(block, 0, n);
        }
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        return out.toByteArray();
    }

    static byte[] export(Context context, File root, String scope, char[] password,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
        final File workspace = KnowledgeWorkspaceRoute.inspect(context.getNoBackupFilesDir(), root).workspace;
        final File file = new File(workspace, "data/formal/journal.jsonl");
        if (!file.equals(file.getCanonicalFile()) || !file.isFile()) throw new IOException("Journal unavailable");
        JSONObject info = KnowledgePythonBridge.journalExportInfo(context, workspace.getAbsolutePath());
        byte[] journal;
        try (InputStream input = new FileInputStream(file)) {
            journal = read(input, KnowledgeJournalCrypto.MAX_JOURNAL_BYTES, access);
        }
        try {
            String sha = KnowledgeScopedPeerIdentity.hex(hash(journal));
            if (!"dpksys.backup.v1".equals(info.getString("protocol")) || info.getInt("count") < 1
                    || !sha.equals(info.getString("sha256"))) throw new IOException("Journal changed");
            KnowledgeScopedPeerIdentity.Invitation invite = KnowledgeScopedPeerIdentity.invite(context, root, scope, access);
            long issued = System.currentTimeMillis();
            JSONObject proof = new JSONObject();
            proof.put("schema", SCHEMA);
            proof.put("invitation", invite.text);
            proof.put("journal_sha256", sha);
            proof.put("issued_ms", issued);
            proof.put("signature", Base64.encodeToString(signature(KnowledgeScopedPeerIdentity.localSigningKey(),
                    journal, issued), Base64.NO_WRAP));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            KnowledgePortableArchive.writePeerJournal(journal, proof.toString().getBytes(StandardCharsets.UTF_8),
                    KnowledgePortableCipher.encrypt(bytes, password), () -> !access.allowed());
            KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
            JSONObject again = KnowledgePythonBridge.journalExportInfo(context, workspace.getAbsolutePath());
            if (!sha.equals(again.getString("sha256")) || bytes.size() > MAX_PACKET)
                throw new IOException("Journal changed before export");
            return bytes.toByteArray();
        } finally { Arrays.fill(journal, (byte) 0); }
    }

    private static PublicKey proofKey(String invite) throws Exception {
        if (invite == null || invite.length() > 2500 || !invite.startsWith("DPKS-PEER1:"))
            throw new SecurityException("Invalid sender invitation");
        String[] parts = invite.substring("DPKS-PEER1:".length()).split(":", -1);
        if (parts.length != 2 || Base64.decode(parts[1], Base64.NO_WRAP | Base64.URL_SAFE).length != 12)
            throw new SecurityException("Invalid sender nonce");
        return KnowledgeScopedPeerIdentity.decodeKey(Base64.decode(parts[0], Base64.NO_WRAP | Base64.URL_SAFE));
    }

    static Preview validatePayload(Context context, File root, String scope,
            KnowledgePortableArchive.PeerPayload payload, KnowledgeWorkspaceOperations.Access access) throws Exception {
        JSONObject proof = new JSONObject(text(payload.proof));
        if (!SCHEMA.equals(proof.getString("schema"))) throw new SecurityException("Unknown peer proof");
        String sha = KnowledgeScopedPeerIdentity.hex(hash(payload.journal));
        PublicKey key = proofKey(proof.getString("invitation"));
        if (!sha.equals(proof.getString("journal_sha256")) || !verifySignature(key, payload.journal,
                proof.getLong("issued_ms"), Base64.decode(proof.getString("signature"), Base64.NO_WRAP)))
            throw new SecurityException("Invalid peer signature");
        String grant = KnowledgeScopedPeerIdentity.requireTrusted(context, root, scope, key, access);
        JSONObject info = KnowledgePythonBridge.portableJournalValidate(context, text(payload.journal), sha);
        if (!"dpksys.backup.v1".equals(info.getString("protocol")) || info.getInt("count") < 1
                || !sha.equals(info.getString("sha256"))
                || !grant.equals(KnowledgeScopedPeerIdentity.requireTrusted(context, root, scope, key, access)))
            throw new IOException("Peer validation changed");
        return new Preview(KnowledgeScopedPeerIdentity.fingerprint(key), info.getString("head"),
                sha, info.getInt("count"), grant);
    }

    static Preview inspect(Context context, File root, String scope, InputStream input, char[] password,
            KnowledgeWorkspaceOperations.Access access, boolean retain) throws Exception {
        KnowledgeScopedPeerIdentity.requireScope(context, root, scope, access);
        byte[] ciphertext = read(input, MAX_PACKET, access);
        File plain = null;
        try {
            plain = KnowledgePortableCipher.decryptToVerifiedStaging(new ByteArrayInputStream(ciphertext),
                    context.getCacheDir(), password, () -> !access.allowed());
            try (KnowledgePortableArchive.PeerPayload payload = KnowledgePortableArchive.readPeerJournal(
                    plain, () -> !access.allowed())) {
                return retain ? KnowledgeScopedPeerInbox.save(context, root, scope, payload, access)
                        : validatePayload(context, root, scope, payload, access);
            }
        } finally {
            Arrays.fill(ciphertext, (byte) 0);
            if (plain != null && !plain.delete()) throw new IOException("Peer plaintext cleanup failed");
        }
    }
}
