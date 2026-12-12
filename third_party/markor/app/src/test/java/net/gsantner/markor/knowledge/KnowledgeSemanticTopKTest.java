/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import static org.junit.Assert.*;

public final class KnowledgeSemanticTopKTest {
    private static KnowledgeLocalIndex.SemanticHit hit(String path, double score, int position) {
        return new KnowledgeLocalIndex.SemanticHit(path, "title-" + position,
                position, 5, score, position + 1L, position + 10L);
    }

    private static void offer(KnowledgeLocalIndex.SemanticTopK top,
                              KnowledgeLocalIndex.SemanticHit value) {
        if (top.accepts(value.relativePath, value.score)) top.addAccepted(value);
    }

    @Test public void evictionReentryTiesAndFirstPassage() {
        KnowledgeLocalIndex.SemanticTopK top = new KnowledgeLocalIndex.SemanticTopK(2);
        offer(top, hit("z", 0.3, 0));
        offer(top, hit("b", 0.3, 1));
        offer(top, hit("a", 0.3, 2));
        offer(top, hit("z", 0.3, 3));
        assertEquals("a", top.ranked().get(0).relativePath);
        assertEquals("b", top.ranked().get(1).relativePath);
        offer(top, hit("z", 0.9, 4));
        offer(top, hit("z", 0.9, 5));
        offer(top, hit("a", Double.NaN, 6));
        assertEquals("z", top.ranked().get(0).relativePath);
        assertEquals(4, top.ranked().get(0).excerptStart);
        assertEquals("a", top.ranked().get(1).relativePath);
        assertEquals(2, top.ranked().get(1).excerptStart);
        top.ranked().clear();
        assertEquals(2, top.ranked().size());
    }

    @Test public void matchesOriginalFullMapAndSortAcrossSeededCandidateStreams() {
        Random random = new Random(4217);
        Comparator<KnowledgeLocalIndex.SemanticHit> order =
                Comparator.comparingDouble((KnowledgeLocalIndex.SemanticHit h) -> h.score)
                        .reversed().thenComparing(h -> h.relativePath);
        for (int round = 0; round < 300; round++) {
            int k = 1 + random.nextInt(40);
            KnowledgeLocalIndex.SemanticTopK top = new KnowledgeLocalIndex.SemanticTopK(k);
            Map<String, KnowledgeLocalIndex.SemanticHit> all = new HashMap<>();
            int count = 50 + random.nextInt(2000);
            for (int i = 0; i < count; i++) {
                String path = "note-" + random.nextInt(150);
                double score = (random.nextInt(21) - 10) / 10.0;
                KnowledgeLocalIndex.SemanticHit h = hit(path, score, i);
                KnowledgeLocalIndex.SemanticHit previous = all.get(path);
                if (previous == null || score > previous.score) all.put(path, h);
                offer(top, h);
                assertTrue(top.ranked().size() <= k);
            }
            List<KnowledgeLocalIndex.SemanticHit> expected = new ArrayList<>(all.values());
            expected.sort(order);
            assertEquals(expected.subList(0, Math.min(k, expected.size())), top.ranked());
        }
    }
}
