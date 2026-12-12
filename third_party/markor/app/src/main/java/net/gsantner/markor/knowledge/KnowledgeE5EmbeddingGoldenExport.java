/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.Arrays;

/**
 * User-triggered, copy-only export of the four PUBLIC E5 reference samples.
 * The schema is consumed by scripts/e5_onnx_reference.py --compare.
 * No note text, index, journal, model weights or personal paths can enter it.
 */
final class KnowledgeE5EmbeddingGoldenExport {
    private KnowledgeE5EmbeddingGoldenExport() { }

    static String json(final String manifestSha, final String weightsSha,
                       final String tokenizerSha, final String descriptorSha,
                       final KnowledgeEmbeddingTensorContract.Inputs[] samples,
                       final float[][] vectors, final int[] paddedLengths) {
        if (!KnowledgeE5GoldenQa.validSha256(manifestSha)
                || !KnowledgeE5GoldenQa.validSha256(weightsSha)
                || !KnowledgeE5GoldenQa.validSha256(tokenizerSha)
                || !KnowledgeE5GoldenQa.validSha256(descriptorSha)
                || samples == null || vectors == null || paddedLengths == null
                || samples.length != KnowledgeE5GoldenQa.NAMES.length
                || vectors.length != samples.length || paddedLengths.length != samples.length) {
            throw new IllegalArgumentException("Invalid E5 reference export identity");
        }
        final int[][] ids = new int[samples.length][];
        final StringBuilder rows = new StringBuilder(32000);
        for (int i = 0; i < samples.length; i++) {
            final KnowledgeEmbeddingTensorContract.Inputs sample = samples[i];
            final float[] vector = vectors[i];
            if (sample == null || sample.tokenizerTruncated
                    || !KnowledgeE5LocalProtocol.normalized(vector)
                    || paddedLengths[i] < sample.sequenceLength()
                    || paddedLengths[i] > KnowledgeEmbeddingTensorContract.MAX_SEQUENCE_LENGTH
                    || sample.activeTokens() != sample.sequenceLength()) {
                throw new IllegalArgumentException("Invalid E5 reference tensor");
            }
            final long[] raw = sample.inputIds()[0];
            final long[] mask = sample.attentionMask()[0];
            ids[i] = new int[raw.length];
            for (int n = 0; n < raw.length; n++) {
                if (raw[n] < 0 || raw[n] >= KnowledgeE5ConfigProfile.VOCAB_SIZE
                        || mask[n] != 1) {
                    throw new IllegalArgumentException("Invalid E5 sample token");
                }
                ids[i][n] = (int) raw[n];
            }
            if (i > 0) rows.append(',');
            rows.append('"').append(KnowledgeE5GoldenQa.NAMES[i]).append("\":{")
                    .append("\"ids\":").append(Arrays.toString(ids[i]))
                    .append(",\"attention_mask\":").append(Arrays.toString(mask))
                    .append(",\"padded_sequence_length\":").append(paddedLengths[i])
                    .append(",\"embedding\":").append(Arrays.toString(vector))
                    .append('}');
        }
        final String fingerprint = KnowledgeE5GoldenQa.fingerprint(tokenizerSha, ids);
        return "{\"schema\":\"dpks-e5-onnx-embedding-reference-v1\","
                + "\"manifest_sha256\":\"" + manifestSha + "\","
                + "\"model_sha256\":\"" + weightsSha + "\","
                + "\"sentencepiece_sha256\":\"" + tokenizerSha + "\","
                + "\"golden_token_fingerprint_sha256\":\"" + fingerprint + "\","
                + "\"e5_io_descriptor_sha256\":\"" + descriptorSha + "\","
                + "\"samples\":{" + rows + "}}";
    }
}
