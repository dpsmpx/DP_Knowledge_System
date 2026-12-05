/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import static org.junit.Assert.*;

public class KnowledgeScopedPeerIdentityTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static PublicKey key(String curve) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec(curve));
        return generator.generateKeyPair().getPublic();
    }

    @Test public void exactP256AndIndependentCode() throws Exception {
        PublicKey a = key("secp256r1"), b = key("secp256r1");
        PublicKey decoded = KnowledgeScopedPeerIdentity.decodeKey(a.getEncoded());
        assertEquals(KnowledgeScopedPeerIdentity.fingerprint(a), KnowledgeScopedPeerIdentity.fingerprint(decoded));
        byte[] nonce = new byte[12];
        String code = KnowledgeScopedPeerIdentity.verificationCode(a, nonce);
        assertEquals(12, code.length());
        KnowledgeScopedPeerIdentity.requireCode(decoded, nonce, code);
        nonce[0] = 1;
        try { KnowledgeScopedPeerIdentity.requireCode(decoded, nonce, code); fail("Wrong nonce"); }
        catch (SecurityException expected) { }
        try { KnowledgeScopedPeerIdentity.requireCode(b, new byte[12], code); fail("Wrong key"); }
        catch (SecurityException expected) { }
        try { KnowledgeScopedPeerIdentity.decodeKey(key("secp384r1").getEncoded()); fail("Wrong curve"); }
        catch (SecurityException expected) { }
    }

    @Test public void trustKeysSeparateRootsAndRoutesAndRefusePending() throws Exception {
        File base = temp.newFolder(), first = temp.newFolder(), second = temp.newFolder();
        String fingerprint = KnowledgeScopedPeerIdentity.fingerprint(key("secp256r1"));
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            String a = KnowledgeScopedPeerIdentity.scope(base, first, () -> true);
            String b = KnowledgeScopedPeerIdentity.scope(base, second, () -> true);
            assertNotEquals(KnowledgeScopedPeerIdentity.trustKey(a, fingerprint),
                    KnowledgeScopedPeerIdentity.trustKey(b, fingerprint));
            assertNotEquals(KnowledgeScopedPeerIdentity.trustKey(a, fingerprint),
                    KnowledgeScopedPeerIdentity.trustKey(a.replace("SCOPED", "LEGACY_BOUND"), fingerprint));
            try { KnowledgeScopedPeerIdentity.scope(base, first, () -> false); fail("Revoked access"); }
            catch (IOException expected) { }
            File ns = new File(base, KnowledgeWorkspaceRoute.NAMESPACES);
            assertTrue(ns.mkdir());
            assertTrue(new File(ns, KnowledgeWorkspaceRoute.rootKey(first)
                    + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX).createNewFile());
            try { KnowledgeScopedPeerIdentity.scope(base, first, () -> true); fail("Pending restore"); }
            catch (IOException expected) { }
            assertEquals(b, KnowledgeScopedPeerIdentity.scope(base, second, () -> true));
        }
    }
}
