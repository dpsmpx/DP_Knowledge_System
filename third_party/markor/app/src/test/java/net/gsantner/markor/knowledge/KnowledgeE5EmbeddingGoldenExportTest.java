/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import static org.junit.Assert.*;

public class KnowledgeE5EmbeddingGoldenExportTest {
    private static final String HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static KnowledgeEmbeddingTensorContract.Inputs[] tokens() {
        final KnowledgeEmbeddingTensorContract.Inputs[] samples =
                new KnowledgeEmbeddingTensorContract.Inputs[KnowledgeE5GoldenQa.NAMES.length];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = KnowledgeEmbeddingTensorContract.fromTokenizer(
                    new int[]{0, 10 + i, 2}, new int[]{1, 1, 1}, 1, 0, 2, false);
        }
        return samples;
    }

    private static float[][] vectors() {
        final float[][] values = new float[KnowledgeE5GoldenQa.NAMES.length][384];
        for (int i = 0; i < values.length; i++) values[i][i] = 1.0f;
        return values;
    }

    @Test public void exportsOnlyFourPinnablePublicEmbeddingsWithCanonicalIds() {
        final String json = KnowledgeE5EmbeddingGoldenExport.json(HASH, HASH, HASH, HASH,
                tokens(), vectors(), new int[]{512, 512, 512, 512});
        assertTrue(json.startsWith("{\"schema\":\"dpks-e5-onnx-embedding-reference-v1\""));
        for (final String name : KnowledgeE5GoldenQa.NAMES) {
            assertTrue(json.contains("\"" + name + "\":{\"ids\":"));
        }
        assertTrue(json.contains("\"manifest_sha256\":\"" + HASH + "\""));
        assertTrue(json.contains("\"model_sha256\":\"" + HASH + "\""));
        assertTrue(json.contains("\"sentencepiece_sha256\":\"" + HASH + "\""));
        assertTrue(json.contains("\"e5_io_descriptor_sha256\":\"" + HASH + "\""));
        assertTrue(json.contains("\"padded_sequence_length\":512"));
        assertTrue(json.contains("\"attention_mask\":[1, 1, 1]"));
        assertFalse(json.contains("private_note"));
        assertTrue(json.endsWith("}}"));
    }

    @Test public void neverExportsBadOrIncompleteVectorsAndSampleIdentities() {
        final KnowledgeEmbeddingTensorContract.Inputs[] samples = tokens();
        final float[][] vectors = vectors();
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5EmbeddingGoldenExport.json("wrong", HASH, HASH, HASH,
                        samples, vectors, new int[]{512, 512, 512, 512}));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5EmbeddingGoldenExport.json(HASH, HASH, HASH, HASH,
                        samples, vectors, new int[]{2, 512, 512, 512}));
        vectors[2][2] = Float.NaN;
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5EmbeddingGoldenExport.json(HASH, HASH, HASH, HASH,
                        samples, vectors, new int[]{512, 512, 512, 512}));
        vectors[2][2] = 1;
        samples[1] = null;
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5EmbeddingGoldenExport.json(HASH, HASH, HASH, HASH,
                        samples, vectors, new int[]{512, 512, 512, 512}));
    }
}
