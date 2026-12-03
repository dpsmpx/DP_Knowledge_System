/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Versioned, explicit export to a separate DPLearn app. Never an assessment, journal event,
 * model invocation, automatic sync, or authorization to read any other DPKS material.
 */
public final class KnowledgeLearnBridge {
    public static final String SCHEMA = "dpks-dplearn.source.v1";
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 96_000;

    private KnowledgeLearnBridge() { }

    /** Caller must verify the imported original immediately before exporting these bytes. */
    public static byte[] bookExcerpt(final String bookTitle, final String originalSha256,
                                     final KnowledgeBookText.Passage passage) throws IOException {
        // Central citation validation refuses malformed, oversized or unanchorable excerpts.
        KnowledgeBookCitation.markdown(bookTitle, originalSha256, passage);
        // Mirror the receiver's mandatory-field rules before offering a file to the user.
        if (bookTitle.trim().isEmpty() || passage.section.trim().isEmpty()
                || passage.text.isEmpty()) {
            throw new IOException("Source transfer has blank mandatory fields");
        }
        final String anchor = KnowledgeBookNoteLink.create(originalSha256, passage);
        try {
            final JSONObject source = new JSONObject()
                    .put("original_sha256", originalSha256)
                    .put("title", bookTitle)
                    .put("section", passage.section)
                    .put("unit", passage.unit)
                    .put("number", passage.number)
                    .put("anchor", anchor);
            final JSONObject envelope = new JSONObject()
                    .put("schema", SCHEMA)
                    .put("version", VERSION)
                    .put("kind", "book_excerpt")
                    .put("source", source)
                    .put("text", passage.text)
                    .put("trust", "unreviewed_source_excerpt")
                    .put("provenance", "dpks_original_checked_at_export");
            final byte[] bytes = envelope.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length > MAX_BYTES) {
                throw new IOException("DPLearn transfer exceeds safe size");
            }
            return bytes;
        } catch (JSONException invalid) {
            throw new IOException("Cannot encode source transfer", invalid);
        }
    }

    public static String suggestedName(final String sha256,
                                       final KnowledgeBookText.Passage passage) throws IOException {
        final KnowledgeBookNoteLink.Reference link =
                KnowledgeBookNoteLink.parse(KnowledgeBookNoteLink.create(sha256, passage));
        if (link == null) throw new IOException("Invalid source link");
        return "dplearn-source-" + sha256.substring(0, 12) + "-"
                + link.citationSha256.substring(0, 12) + ".json";
    }
}
