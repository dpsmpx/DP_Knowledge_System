/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.*;

public final class KnowledgeEmbeddingLshParityTest {
    // Frozen precomputed-hash predecessor: retain the original arithmetic,
    // loop order and seed constants independently of the production table.
    private static int[] reference(final float[] vector) {
        final int[] result = new int[4];
        for (int table = 0; table < 4; table++) {
            int signature = 0;
            for (int bit = 0; bit < 10; bit++) {
                double projection = 0;
                for (int sample = 0; sample < 24; sample++) {
                    int hash = 0x9e3779b9 * (table + 1)
                            ^ 0x85ebca6b * (bit + 1) ^ 0xc2b2ae35 * (sample + 1);
                    hash ^= hash >>> 16;
                    hash *= 0x7feb352d;
                    hash ^= hash >>> 15;
                    hash *= 0x846ca68b;
                    hash ^= hash >>> 16;
                    final int coordinate = (hash & 0x7fffffff) % vector.length;
                    projection += ((hash & 0x80000000) == 0 ? 1 : -1) * vector[coordinate];
                }
                if (projection >= 0) signature |= 1 << bit;
            }
            result[table] = table * 1024 + signature;
        }
        return result;
    }

    @Test public void projectionHashesPreserveBucketAndProbeIdentity() {
        final Random random = new Random(412);
        for (int round = 0; round < 1200; round++) {
            final int[] sizes = {8, 384, 768, 1024, 4096};
            final int length = round % 2 == 0 ? sizes[round % sizes.length]
                    : 8 + random.nextInt(4089);
            final float[] vector = new float[length];
            for (int i = 0; i < length; i++) {
                vector[i] = round % 3 == 0 ? Float.intBitsToFloat(random.nextInt())
                        : random.nextFloat() * 2 - 1;
            }
            final int[] expected = reference(vector);
            assertArrayEquals(expected, KnowledgeEmbeddingLsh.buckets(vector));
            final int[] probes = KnowledgeEmbeddingLsh.probes(vector);
            assertEquals(44, probes.length);
            for (int table = 0; table < expected.length; table++) {
                assertEquals(expected[table], probes[table * 11]);
                for (int bit = 0; bit < 10; bit++) {
                    assertEquals(expected[table] ^ (1 << bit), probes[table * 11 + bit + 1]);
                }
            }
        }
    }

    @Test public void callerCannotModifySharedProjectionState() {
        final float[] vector = {1, 0, 0, 0, 0, 0, 0, 0};
        final int[] expected = reference(vector);
        KnowledgeEmbeddingLsh.buckets(vector)[0] = -1;
        KnowledgeEmbeddingLsh.probes(vector)[0] = -1;
        assertArrayEquals(expected, KnowledgeEmbeddingLsh.buckets(vector));
    }
}
