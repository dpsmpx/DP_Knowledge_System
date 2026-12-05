/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.File;
import java.io.IOException;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.UUID;

/** Device-local identity and explicitly scoped trust. Invitation wire format from PR #74.
 * No automatic trust, journal writes or network calls. All storage operations are worker-only. */
final class KnowledgeScopedPeerIdentity {
    static final String PREF = "dpks_scoped_peers_v1";
    private static final String ALIAS = "dpks_peer_signing_p256_v1";
    private static final String PREFIX = "DPKS-PEER1:";
    private static final int MAX_PEERS = 100;
    private KnowledgeScopedPeerIdentity() { }

    static final class Invitation {
        final String text, code, fingerprint;
        Invitation(String text, String code, String fingerprint) {
            this.text = text; this.code = code; this.fingerprint = fingerprint;
        }
    }

    static final class State {
        final String scope;
        final String[] peers, grants;
        State(String scope, String[] peers, String[] grants) {
            this.scope = scope; this.peers = peers; this.grants = grants;
        }
    }

    static String scope(File base, File root, KnowledgeWorkspaceOperations.Access access) throws IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (!KnowledgeWorkspaceOperations.isHeldByCurrentThread() || root == null
                || !root.equals(root.getCanonicalFile())) throw new IOException("Peer scope unavailable");
        KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(base, root);
        if (route.workspace == null || (route.status != KnowledgeWorkspaceRoute.Status.SCOPED
                && route.status != KnowledgeWorkspaceRoute.Status.LEGACY_BOUND))
            throw new IOException("Peer workspace unavailable");
        return KnowledgeWorkspaceRoute.rootKey(root) + "_" + route.status.name();
    }

    static void requireScope(Context context, File root, String expected,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (!scope(context.getNoBackupFilesDir(), root, access).equals(expected))
            throw new IOException("Peer scope changed");
        KnowledgeWorkspaceOperations.requireReadAccess(access);
    }

    static String trustKey(String scope, String fingerprint) throws IOException {
        if (scope == null || !scope.matches("[0-9a-f]{64}_(SCOPED|LEGACY_BOUND)")
                || fingerprint == null || !fingerprint.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid peer trust key");
        return "peer_" + scope + "_" + fingerprint;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static State inspect(Context context, File root, KnowledgeWorkspaceOperations.Access access) throws IOException {
        String scope = scope(context.getNoBackupFilesDir(), root, access);
        String prefix = "peer_" + scope + "_";
        ArrayList<String> names = new ArrayList<>();
        SharedPreferences store = prefs(context);
        for (String name : store.getAll().keySet()) {
            if (name.startsWith(prefix) && name.substring(prefix.length()).matches("[0-9a-f]{64}"))
                names.add(name.substring(prefix.length()));
        }
        Collections.sort(names);
        if (names.size() > MAX_PEERS) throw new IOException("Peer trust limit exceeded");
        String[] peers = names.toArray(new String[0]), grants = new String[peers.length];
        for (int i = 0; i < peers.length; i++) grants[i] = store.getString(trustKey(scope, peers[i]), null);
        requireScope(context, root, scope, access);
        return new State(scope, peers, grants);
    }

    static PublicKey localPublic() throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build());
            generator.generateKeyPair();
        }
        return keys.getCertificate(ALIAS).getPublicKey();
    }

    static PublicKey decodeKey(byte[] der) throws Exception {
        if (der == null || der.length < 75 || der.length > 300)
            throw new SecurityException("Invalid peer key length");
        PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
        if (!(key instanceof ECPublicKey)) throw new SecurityException("Invalid peer key");
        ECParameterSpec actual = ((ECPublicKey) key).getParams();
        AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec expected = parameters.getParameterSpec(ECParameterSpec.class);
        if (!actual.getCurve().equals(expected.getCurve()) || !actual.getGenerator().equals(expected.getGenerator())
                || !actual.getOrder().equals(expected.getOrder()) || actual.getCofactor() != expected.getCofactor())
            throw new SecurityException("Unsupported peer curve");
        return key;
    }

    static String fingerprint(PublicKey key) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
    }

    static String verificationCode(PublicKey key, byte[] nonce) throws Exception {
        if (nonce == null || nonce.length != 12) throw new SecurityException("Invalid pairing nonce");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(key.getEncoded());
        digest.update(nonce);
        return hex(digest.digest()).substring(0, 12);
    }

    static void requireCode(PublicKey key, byte[] nonce, String code) throws Exception {
        if (code == null || !code.matches("[0-9a-fA-F]{12}")
                || !verificationCode(key, nonce).equalsIgnoreCase(code))
            throw new SecurityException("Peer code differs");
    }

    static String hex(byte[] value) {
        StringBuilder out = new StringBuilder(value.length * 2);
        for (byte b : value) {
            out.append(Character.forDigit((b >>> 4) & 15, 16));
            out.append(Character.forDigit(b & 15, 16));
        }
        return out.toString();
    }

    private static String encode(byte[] bytes) { return Base64.encodeToString(bytes, Base64.NO_WRAP | Base64.URL_SAFE); }

    static Invitation invite(Context context, File root, String scope,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        requireScope(context, root, scope, access);
        PublicKey key = localPublic();
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        requireScope(context, root, scope, access);
        return new Invitation(PREFIX + encode(key.getEncoded()) + ":" + encode(nonce),
                verificationCode(key, nonce), fingerprint(key));
    }

    static void pair(Context context, File root, String scope, String invitation, String code,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        requireScope(context, root, scope, access);
        if (invitation == null || invitation.length() > 2500 || !invitation.startsWith(PREFIX))
            throw new SecurityException("Invalid peer invitation");
        String[] parts = invitation.substring(PREFIX.length()).split(":", -1);
        if (parts.length != 2) throw new SecurityException("Invalid peer invitation");
        PublicKey key = decodeKey(Base64.decode(parts[0], Base64.NO_WRAP | Base64.URL_SAFE));
        byte[] nonce = Base64.decode(parts[1], Base64.NO_WRAP | Base64.URL_SAFE);
        requireCode(key, nonce, code);
        String fingerprint = fingerprint(key);
        if (fingerprint.equals(fingerprint(localPublic()))) throw new SecurityException("Own device");
        String name = trustKey(scope, fingerprint);
        SharedPreferences store = prefs(context);
        String existing = store.getString(name, null);
        if (existing == null && inspect(context, root, access).peers.length >= MAX_PEERS)
            throw new IOException("Peer trust limit reached");
        // New explicit confirmation rotates the grant, invalidating previously queued approvals.
        String grant = UUID.randomUUID().toString() + ":" + encode(key.getEncoded());
        requireScope(context, root, scope, access);
        if (!store.edit().putString(name, grant).commit()) throw new IOException("Peer trust write failed");
    }

    static java.security.PrivateKey localSigningKey() throws Exception {
        localPublic();
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        return (java.security.PrivateKey) keys.getKey(ALIAS, null);
    }

    static String requireTrusted(Context context, File root, String scope, PublicKey key,
            KnowledgeWorkspaceOperations.Access access) throws Exception {
        requireScope(context, root, scope, access);
        final String fingerprint = fingerprint(key);
        final String grant = prefs(context).getString(trustKey(scope, fingerprint), null);
        if (grant == null || !grant.matches("[0-9a-f-]{36}:[A-Za-z0-9_=-]+")
                || !encode(key.getEncoded()).equals(grant.substring(grant.indexOf(':') + 1)))
            throw new SecurityException("Peer is not trusted in selected notebook");
        requireScope(context, root, scope, access);
        return grant;
    }

    static void revoke(Context context, File root, String scope, String fingerprint, String expectedGrant,
            KnowledgeWorkspaceOperations.Access access) throws IOException {
        requireScope(context, root, scope, access);
        String name = trustKey(scope, fingerprint);
        SharedPreferences store = prefs(context);
        if (expectedGrant == null || !expectedGrant.equals(store.getString(name, null)))
            throw new IOException("Peer grant changed");
        requireScope(context, root, scope, access);
        if (!store.edit().remove(name).commit()) throw new IOException("Peer revocation failed");
    }
}
