/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.Arrays;
import java.util.Map;

/** Private Binder protocol for a manually started, isolated E5 Small session. */
final class KnowledgeE5LocalProtocol {
    static final int OPEN = 100;
    static final int READY = 101;
    static final int INFER = 102;
    static final int VECTOR = 103;
    static final int FAILED = 104;
    static final int CANCEL = 105;
    static final String FD = "model_fd";
    static final String BYTES = "model_bytes";
    static final String SHA256 = "model_sha256";
    static final String DESCRIPTOR = "io_sha256";
    static final String IDS = "input_ids";
    static final String MASK = "attention_mask";
    static final String EMBEDDING = "embedding";
    static final String PSS_BEFORE_KIB = "worker_pss_before_kib";
    static final String PSS_CURRENT_KIB = "worker_pss_current_kib";
    static final String RSS_HIGH_WATER_KIB = "worker_rss_high_water_kib";
    static final int DIMENSIONS = KnowledgeE5ConfigProfile.HIDDEN_SIZE;
    static final long OPEN_TIMEOUT_MILLIS = 240_000;
    static final long INFER_TIMEOUT_MILLIS = 120_000;

    /** Isolated UID measurements only; PSS is sampled, VmHWM is process lifetime. */
    static final class Memory {
        static final long UNKNOWN = -1L;
        private static final long MAX_KIB = 1L << 30;
        final long beforePssKiB;
        final long currentPssKiB;
        final long rssHighWaterKiB;

        Memory(final long before, final long current, final long highWater) {
            beforePssKiB = before;
            currentPssKiB = current;
            rssHighWaterKiB = highWater;
        }

        boolean valid() {
            return validPss(beforePssKiB) && validPss(currentPssKiB)
                    && KnowledgeOnnxRssHighWater.valid(rssHighWaterKiB);
        }

        private static boolean validPss(final long kib) {
            return kib == UNKNOWN || (kib >= 0 && kib <= MAX_KIB);
        }
    }

    private KnowledgeE5LocalProtocol() { }

    /** Only byte-pinned curated E5 variants; no arbitrary ONNX graph execution. */
    static boolean supportedWeight(final long bytes, final String sha) {
        return bytes >= 16 && bytes <= KnowledgeE5DirectModelBuffer.MAX_DIRECT_BYTES
                && KnowledgeOnnxSessionPipe.validSha256(sha)
                && !KnowledgeModelCatalog.e5Companions(
                        KnowledgeModelPolicy.Role.EMBEDDING, sha).isEmpty();
    }

    static boolean approvedModel(final long bytes, final String sha,
                                 final String descriptor) {
        return supportedWeight(bytes, sha)
                && KnowledgeOnnxSessionPipe.validSha256(descriptor);
    }

    static KnowledgeEmbeddingTensorContract.Inputs fromWire(final long[] ids,
                                                            final long[] mask) {
        if (ids == null || mask == null || ids.length != mask.length
                || ids.length < 3
                || ids.length > KnowledgeEmbeddingTensorContract.MAX_SEQUENCE_LENGTH) {
            throw new IllegalArgumentException("Invalid E5 token tensor length");
        }
        final int[] token = new int[ids.length];
        final int[] attention = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] < 0 || ids[i] >= KnowledgeE5ConfigProfile.VOCAB_SIZE
                    || (mask[i] != 0 && mask[i] != 1)) {
                throw new IllegalArgumentException("Invalid E5 token tensor value");
            }
            token[i] = (int) ids[i];
            attention[i] = (int) mask[i];
        }
        return KnowledgeEmbeddingTensorContract.fromTokenizer(token, attention,
                1, 0, 2, false);
    }

    /** Pad only for a fixed-shape E5 graph; never truncate a user's content. */
    static KnowledgeEmbeddingTensorContract.Inputs padForFixedSequence(
            final KnowledgeEmbeddingTensorContract.Inputs unpadded,
            final int fixedLength) {
        if (unpadded == null || fixedLength < unpadded.sequenceLength()
                || fixedLength > KnowledgeEmbeddingTensorContract.MAX_SEQUENCE_LENGTH) {
            throw new IllegalArgumentException("Fixed E5 sequence cannot fit input tokens");
        }
        if (fixedLength == unpadded.sequenceLength()) return unpadded;
        final long[] source = unpadded.inputIds()[0];
        final long[] attention = unpadded.attentionMask()[0];
        final int[] tokens = new int[fixedLength];
        final int[] mask = new int[fixedLength];
        java.util.Arrays.fill(tokens, 1);
        for (int i = 0; i < source.length; i++) {
            if (source[i] < 0 || source[i] >= KnowledgeE5ConfigProfile.VOCAB_SIZE) {
                throw new IllegalArgumentException("Non-canonical E5 token before padding");
            }
            tokens[i] = (int) source[i];
            mask[i] = (int) attention[i];
        }
        return KnowledgeEmbeddingTensorContract.fromTokenizer(tokens, mask,
                1, 0, 2, unpadded.tokenizerTruncated);
    }

    /** Shared ONNX sequence-axis choice for native Run and the copied golden report.
     * Some exports fix only the hidden-state output axis, not the inputs.
     */
    static int fixedSequence(final Map<String, KnowledgeE5OnnxSignature.Tensor> inputs,
                             final Map<String, KnowledgeE5OnnxSignature.Tensor> outputs) {
        if (inputs == null || outputs == null) {
            throw new IllegalArgumentException("Missing E5 I/O signature");
        }
        int fixed = -1;
        for (final Map<String, KnowledgeE5OnnxSignature.Tensor> group :
                Arrays.asList(inputs, outputs)) {
            for (final Map.Entry<String, KnowledgeE5OnnxSignature.Tensor> item : group.entrySet()) {
                if ("pooler_output".equals(item.getKey())) continue;
                final long[] shape = item.getValue().shape();
                if (shape.length < 2) {
                    throw new IllegalArgumentException("Invalid E5 sequence rank");
                }
                final long sequence = shape[1];
                if (sequence == -1) continue;
                if (sequence < 3 || sequence > KnowledgeEmbeddingTensorContract.MAX_SEQUENCE_LENGTH
                        || (fixed != -1 && fixed != sequence)) {
                    throw new IllegalArgumentException("Incompatible E5 fixed sequence axes");
                }
                fixed = (int) sequence;
            }
        }
        return fixed;
    }

    static boolean normalized(final float[] vector) {
        if (vector == null || vector.length != DIMENSIONS) return false;
        double squareSum = 0;
        for (final float item : vector) {
            if (!Float.isFinite(item)) return false;
            squareSum += (double) item * item;
        }
        return squareSum >= 0.99 && squareSum <= 1.01;
    }

    static String indexKey(final String weightSha, final String manifestSha) {
        if (!KnowledgeOnnxSessionPipe.validSha256(weightSha)
                || !KnowledgeOnnxSessionPipe.validSha256(manifestSha)) {
            throw new IllegalArgumentException("Invalid local E5 package identity");
        }
        // Changing any companion byte changes the manifest digest and forces a new index.
        return "local:e5-small:v1:" + weightSha + ":" + manifestSha;
    }
}
