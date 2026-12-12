/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public class KnowledgeLearnBridgeTest {
    private static final String SHA =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test public void selectedExcerptHasVersionedAnchorWithoutLearningClaims() throws Exception {
        final KnowledgeBookText.Passage passage =
                new KnowledgeBookText.Passage("Глава 𝄞", 2, "Дословный <текст> для учёбы");
        final byte[] raw = KnowledgeLearnBridge.bookExcerpt("Книга [тест]", SHA, passage);
        assertTrue(raw.length < KnowledgeLearnBridge.MAX_BYTES);
        final JSONObject payload = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        final JSONObject source = payload.getJSONObject("source");
        assertEquals(KnowledgeLearnBridge.SCHEMA, payload.getString("schema"));
        assertEquals(1, payload.getInt("version"));
        assertEquals("book_excerpt", payload.getString("kind"));
        assertEquals("unreviewed_source_excerpt", payload.getString("trust"));
        assertEquals("dpks_original_checked_at_export", payload.getString("provenance"));
        assertEquals(SHA, source.getString("original_sha256"));
        assertEquals("Книга [тест]", source.getString("title"));
        assertEquals("Глава 𝄞", source.getString("section"));
        assertEquals(2, source.getInt("number"));
        assertEquals(passage.text, payload.getString("text"));
        assertEquals(KnowledgeBookNoteLink.create(SHA, passage),
                source.getString("anchor"));
        assertFalse(payload.has("mastered"));
        assertFalse(payload.has("score"));
        assertFalse(payload.has("vault"));
        assertEquals(7, payload.length());
        assertTrue(KnowledgeLearnBridge.suggestedName(SHA, passage)
                .matches("dplearn-source-[0-9a-f]{12}-[0-9a-f]{12}\\.json"));
    }

    @Test public void refusesMissingProvenanceOrUncitableExcerpt() throws Exception {
        final KnowledgeBookText.Passage valid =
                new KnowledgeBookText.Passage("Раздел", 1, "Текст");
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("", SHA, valid));
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("   ", SHA, valid));
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("Книга", SHA,
                new KnowledgeBookText.Passage("   ", 1, "Текст")));
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("Книга", SHA,
                new KnowledgeBookText.Passage("Раздел", 1, "")));
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("Книга", "invalid", valid));
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("Книга", SHA, null));
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("Книга", SHA,
                new KnowledgeBookText.Passage("Раздел", 0, "Текст")));
        invalid(() -> KnowledgeLearnBridge.bookExcerpt("Книга", SHA,
                new KnowledgeBookText.Passage("Раздел", 1, "z".repeat(20_001))));
        invalid(() -> KnowledgeLearnBridge.suggestedName("invalid", valid));
    }

    @Test public void sharedTestVectorAgreesWithTheSeparateDPLearnReceiver() throws Exception {
        final String sha = "a".repeat(64);
        final KnowledgeBookText.Passage passage =
                new KnowledgeBookText.Passage("Раздел", 2, "Точный текст");
        final JSONObject payload = new JSONObject(new String(
                KnowledgeLearnBridge.bookExcerpt("Учебник", sha, passage),
                StandardCharsets.UTF_8));
        assertEquals("dpksbook://source/" + sha + "?id="
                + "956f68ffaf648f085cf6839c483d93111b21f0e6293ed77efbecebbfd1b80e19",
                payload.getJSONObject("source").getString("anchor"));
    }

    private interface Checked { void run() throws IOException; }

    private static void invalid(final Checked checked) {
        try {
            checked.run();
            fail("Expected IOException for invalid source transfer");
        } catch (IOException expected) {
            // No invalid transfer is created.
        }
    }
}
