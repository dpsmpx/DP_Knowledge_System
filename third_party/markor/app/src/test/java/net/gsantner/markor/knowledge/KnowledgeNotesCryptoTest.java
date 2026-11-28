/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class KnowledgeNotesCryptoTest {
    @Test
    public void portableArchiveRoundTripAndTamperDetection() throws Exception {
        final Map<String, byte[]> notes = new LinkedHashMap<>();
        notes.put("Work/idea.md", "Первая заметка".getBytes(StandardCharsets.UTF_8));
        notes.put("Projects/2026.markdown", "# Приватно".getBytes(StandardCharsets.UTF_8));
        final byte[] archive = KnowledgeNotesArchive.encode(notes);
        final char[] password = "secret long phrase".toCharArray();
        final byte[] encrypted1 = KnowledgeNotesCrypto.encrypt(archive, password);
        final byte[] encrypted2 = KnowledgeNotesCrypto.encrypt(archive, password);
        assertFalse("fresh salt and nonce", Arrays.equals(encrypted1, encrypted2));
        assertFalse("note body must not occur in the ciphertext",
                contains(encrypted1, notes.get("Work/idea.md")));
        final Map<String, byte[]> opened = KnowledgeNotesArchive.decode(
                KnowledgeNotesCrypto.decrypt(encrypted1, password));
        assertArrayEquals(notes.get("Work/idea.md"), opened.get("Work/idea.md"));
        assertEquals(2, opened.size());

        encrypted1[9] ^= 1; // salt is authenticated (and affects derived key)
        expectCryptoFailure(encrypted1, password);
        encrypted2[encrypted2.length - 1] ^= 1; // GCM ciphertext/tag tamper
        expectCryptoFailure(encrypted2, password);
    }

    @Test
    public void passwordPolicyAndWrongPassword() throws Exception {
        final byte[] archive = KnowledgeNotesArchive.encode(new LinkedHashMap<>());
        try {
            KnowledgeNotesCrypto.encrypt(archive, "abcd".toCharArray());
            fail("password shorter than 5 accepted");
        } catch (GeneralSecurityException expected) { /* policy */ }
        try {
            KnowledgeNotesCrypto.encrypt(archive, "😀😀😀".toCharArray());
            fail("three Unicode characters accepted as six UTF-16 units");
        } catch (GeneralSecurityException expected) { /* policy */ }
        final byte[] encrypted = KnowledgeNotesCrypto.encrypt(archive, "abcde".toCharArray());
        expectCryptoFailure(encrypted, "other".toCharArray());
        assertEquals(0, KnowledgeNotesArchive.decode(
                KnowledgeNotesCrypto.decrypt(encrypted, "abcde".toCharArray())).size());
    }

    @Test
    public void zipSlipDuplicateAndOversizeAreRejected() throws Exception {
        assertFalse(KnowledgeNotesArchive.validNotePath("../private.md"));
        assertFalse(KnowledgeNotesArchive.validNotePath("/absolute.md"));
        assertFalse(KnowledgeNotesArchive.validNotePath("sub\\private.md"));
        assertFalse(KnowledgeNotesArchive.validNotePath("hidden/.token.md"));
        assertTrue(KnowledgeNotesArchive.validNotePath("Notes/visible.md"));

        rejectZip("../escape.md", "body");
        rejectZip("absolute/../../escape.md", "body");
        rejectZip("app-settings.json", "unsafe settings");

        final Map<String, byte[]> tooLarge = new LinkedHashMap<>();
        tooLarge.put("large.md", new byte[KnowledgeNotesArchive.MAX_NOTE_BYTES + 1]);
        try {
            KnowledgeNotesArchive.encode(tooLarge);
            fail("oversized note accepted");
        } catch (IOException expected) { /* bound */ }
    }

    private static void rejectZip(final String name, final String body) throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(body.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        try {
            KnowledgeNotesArchive.decode(new ByteArrayInputStream(bytes.toByteArray()));
            fail("unsafe ZIP accepted: " + name);
        } catch (IOException expected) { /* fail closed */ }
    }

    private static void expectCryptoFailure(final byte[] data, final char[] password)
            throws Exception {
        try {
            KnowledgeNotesCrypto.decrypt(data, password);
            fail("Authentication unexpectedly succeeded");
        } catch (GeneralSecurityException expected) { /* authenticated */ }
    }

    private static boolean contains(final byte[] haystack, final byte[] needle) {
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            boolean matched = true;
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    matched = false;
                    break;
                }
            }
            if (matched) return true;
        }
        return false;
    }
}
