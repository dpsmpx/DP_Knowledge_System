/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class KnowledgeE5LocalProtocolTest {
    private static final String O4 =
            "4654c156f3e4171abc9c716cdb771bf9116455d15ac1aab364aeeede0e3205b0";
    private static final String FP32 =
            "ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665";
    private static final String HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test public void onlyKnownPinnedE5VariantsCanBeOpened() {
        assertTrue(KnowledgeE5LocalProtocol.approvedModel(235_000_000, O4, HASH));
        assertTrue(KnowledgeE5LocalProtocol.approvedModel(470_000_000, FP32, HASH));
        assertFalse(KnowledgeE5LocalProtocol.approvedModel(235_000_000, HASH, HASH));
        assertFalse(KnowledgeE5LocalProtocol.approvedModel(235_000_000, O4, "invalid"));
        assertFalse(KnowledgeE5LocalProtocol.approvedModel(513L * 1024 * 1024, O4, HASH));
    }

    @Test public void wireTokensRequireCanonicalSpecialIdsAndMask() {
        final KnowledgeEmbeddingTensorContract.Inputs accepted =
                KnowledgeE5LocalProtocol.fromWire(new long[]{0, 17, 2, 1},
                        new long[]{1, 1, 1, 0});
        assertArrayEquals(new long[]{0, 17, 2, 1}, accepted.inputIds()[0]);
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.fromWire(new long[]{0, 17, 2}, new long[]{1, 0, 1}));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.fromWire(new long[]{0, 250037, 2}, new long[]{1, 1, 1}));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.fromWire(new long[]{0, 17, 2}, new long[]{1, 1}));
    }

    @Test public void vectorsMustBeFiniteAndUnitNormalized() {
        final float[] vector = new float[384];
        Arrays.fill(vector, (float) (1.0 / Math.sqrt(384)));
        assertTrue(KnowledgeE5LocalProtocol.normalized(vector));
        vector[0] = Float.NaN;
        assertFalse(KnowledgeE5LocalProtocol.normalized(vector));
        vector[0] = 0;
        assertFalse(KnowledgeE5LocalProtocol.normalized(new float[384]));
        assertFalse(KnowledgeE5LocalProtocol.normalized(new float[383]));
    }

    @Test public void workerMemoryDiagnosticsRejectCorruptOrNegativeIpcValues() {
        assertTrue(new KnowledgeE5LocalProtocol.Memory(-1, -1, -1).valid());
        assertTrue(new KnowledgeE5LocalProtocol.Memory(0, 12345, 50000).valid());
        assertFalse(new KnowledgeE5LocalProtocol.Memory(-2, 0, 0).valid());
        assertFalse(new KnowledgeE5LocalProtocol.Memory(0, -2, 10).valid());
        assertFalse(new KnowledgeE5LocalProtocol.Memory(0, 100, 0).valid());
        assertFalse(new KnowledgeE5LocalProtocol.Memory(0, 100,
                (1L << 30) + 1).valid());
    }

    @Test public void fixedOnnxSequencePadsWithoutTruncatingOrAffectingPooling() {
        final KnowledgeEmbeddingTensorContract.Inputs original =
                KnowledgeE5LocalProtocol.fromWire(new long[]{0, 17, 2},
                        new long[]{1, 1, 1});
        final KnowledgeEmbeddingTensorContract.Inputs fixed =
                KnowledgeE5LocalProtocol.padForFixedSequence(original, 512);
        assertEquals(3, original.sequenceLength());
        assertEquals(512, fixed.sequenceLength());
        assertEquals(3, fixed.activeTokens());
        assertArrayEquals(new long[]{0, 17, 2},
                Arrays.copyOf(fixed.inputIds()[0], 3));
        assertArrayEquals(new long[]{1, 1, 1},
                Arrays.copyOf(fixed.attentionMask()[0], 3));
        assertEquals(1L, fixed.inputIds()[0][511]);
        assertEquals(0L, fixed.attentionMask()[0][511]);
        assertSame(original, KnowledgeE5LocalProtocol.padForFixedSequence(original, 3));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.padForFixedSequence(original, 2));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.padForFixedSequence(original, 513));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.padForFixedSequence(null, 512));
    }

    @Test public void goldenReportAndNativeRunnerShareFixedOutputSequence() {
        final Map<String, KnowledgeE5OnnxSignature.Tensor> inputs = new HashMap<>();
        final Map<String, KnowledgeE5OnnxSignature.Tensor> outputs = new HashMap<>();
        inputs.put("input_ids", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.INT64, 1, -1));
        inputs.put("attention_mask", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.INT64, 1, -1));
        outputs.put("last_hidden_state", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.FLOAT32, 1, 512, 384));
        outputs.put("pooler_output", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.FLOAT32, 1, 384));
        assertEquals(512, KnowledgeE5LocalProtocol.fixedSequence(inputs, outputs));
        outputs.put("last_hidden_state", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.FLOAT32, 1, -1, 384));
        assertEquals(-1, KnowledgeE5LocalProtocol.fixedSequence(inputs, outputs));
        inputs.put("input_ids", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.INT64, 1, 128));
        assertEquals(128, KnowledgeE5LocalProtocol.fixedSequence(inputs, outputs));
        outputs.put("last_hidden_state", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.FLOAT32, 1, 512, 384));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.fixedSequence(inputs, outputs));
        outputs.put("last_hidden_state", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.FLOAT32, 1, -1, 384));
        inputs.put("input_ids", new KnowledgeE5OnnxSignature.Tensor(
                KnowledgeE5OnnxSignature.DataType.INT64, 1, 513));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.fixedSequence(inputs, outputs));
    }

    @Test public void manifestChangeCreatesNewLocalIndexNamespace() {
        final String changed = "a" + HASH.substring(1);
        final String key = KnowledgeE5LocalProtocol.indexKey(O4, HASH);
        assertTrue(key.startsWith("local:e5-small:v1:"));
        assertNotEquals(key, KnowledgeE5LocalProtocol.indexKey(O4, changed));
        assertNotEquals(key, KnowledgeE5LocalProtocol.indexKey(FP32, HASH));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5LocalProtocol.indexKey("not-sha", HASH));
    }
}
