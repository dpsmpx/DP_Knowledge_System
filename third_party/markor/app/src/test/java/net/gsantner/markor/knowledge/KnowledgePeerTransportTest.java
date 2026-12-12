/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import static org.junit.Assert.*;

public class KnowledgePeerTransportTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    @Test public void proofBindsBytesTimeAndKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair a = generator.generateKeyPair(), b = generator.generateKeyPair();
        byte[] journal = "synthetic journal bytes".getBytes(StandardCharsets.UTF_8);
        byte[] proof = KnowledgePeerTransport.signature(a.getPrivate(), journal, 123L);
        assertTrue(KnowledgePeerTransport.verifySignature(a.getPublic(), journal, 123L, proof));
        assertFalse(KnowledgePeerTransport.verifySignature(a.getPublic(), journal, 124L, proof));
        assertFalse(KnowledgePeerTransport.verifySignature(b.getPublic(), journal, 123L, proof));
        journal[0] ^= 1;
        assertFalse(KnowledgePeerTransport.verifySignature(a.getPublic(), journal, 123L, proof));
    }

    @Test public void encryptedJournalOnlyRoundTripAndExtraPayloadRefused() throws Exception {
        byte[] journal = "synthetic journal".getBytes(StandardCharsets.UTF_8), proof = {1, 2, 3};
        char[] password = "synthetic-peer-password".toCharArray();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        KnowledgePortableArchive.writePeerJournal(journal, proof,
                KnowledgePortableCipher.encrypt(bytes, password), () -> false);
        File plain = KnowledgePortableCipher.decryptToVerifiedStaging(new ByteArrayInputStream(bytes.toByteArray()),
                temp.getRoot(), password, () -> false);
        try (KnowledgePortableArchive.PeerPayload payload = KnowledgePortableArchive.readPeerJournal(plain, () -> false)) {
            assertArrayEquals(journal, payload.journal);
            assertArrayEquals(proof, payload.proof);
        }
        byte[] encrypted = bytes.toByteArray();
        encrypted[encrypted.length - 1] ^= 1;
        try {
            KnowledgePortableCipher.decryptToVerifiedStaging(new ByteArrayInputStream(encrypted),
                    temp.getRoot(), password, () -> false);
            fail("Tampered encrypted peer archive");
        } catch (java.security.GeneralSecurityException | IOException expected) { }
        File vault = temp.newFolder(), source = temp.newFile();
        Files.write(source.toPath(), journal);
        Files.write(new File(vault, "extra.md").toPath(), journal);
        ByteArrayOutputStream extra = new ByteArrayOutputStream();
        KnowledgePortableArchive.write(vault, source, null, proof, extra, () -> false);
        File invalid = temp.newFile();
        Files.write(invalid.toPath(), extra.toByteArray());
        try { KnowledgePortableArchive.readPeerJournal(invalid, () -> false); fail("Unexpected notes accepted"); }
        catch (IOException expected) { }
    }
}
