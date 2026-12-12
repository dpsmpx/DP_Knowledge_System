package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class KnowledgeE5RetrievalBenchmarkTest {
    @Test public void actualRankMetricsAndDeterministicTies() throws Exception {
        float[][] candidates = {{1, 0}, {2, 0}, {0, 1}, {-1, 0}};
        assertEquals(2, KnowledgeE5RetrievalBenchmark.rank(new float[]{1, 0}, candidates, 1));
        assertEquals(1, KnowledgeE5RetrievalBenchmark.rank(new float[]{0, 1}, candidates, 2));
        long[] passage = {1_000_000, 3_000_000, 2_000_000, 4_000_000, 5_000_000,
                6_000_000, 7_000_000, 8_000_000, 9_000_000, 10_000_000, 11_000_000, 12_000_000};
        KnowledgeE5RetrievalBenchmark.Report report = new KnowledgeE5RetrievalBenchmark.Report(
                new int[]{1, 5, 10, 12}, passage, new long[]{1_000_000, 2_000_000, 3_000_000, 4_000_000});
        assertEquals(0.5, report.recall5, 0.000001);
        assertEquals(0.75, report.recall10, 0.000001);
        assertEquals(0.325, report.mrr10, 0.000001);
        assertEquals(0.1, report.precision5, 0.000001);
        assertEquals(6, report.passageP50Ms, 0);
        assertEquals(12, report.passageP95Ms, 0);
        assertEquals(2, report.queryP50Ms, 0);
        assertEquals(4, report.queryP95Ms, 0);
        assertEquals(16, report.samples);
        assertTrue(report.corpusSha256.matches("[0-9a-f]{64}"));
    }

    @Test public void probeUsesOneWarmupTwelvePassagesAndFourQueries() throws Exception {
        AtomicInteger passages = new AtomicInteger(), queries = new AtomicInteger();
        KnowledgeE5RetrievalBenchmark.Report report = KnowledgeE5RetrievalBenchmark.run((purpose, text) -> {
            if (purpose == KnowledgeE5Text.Purpose.PASSAGE) passages.incrementAndGet();
            else queries.incrementAndGet();
            return new float[]{1, 0};
        }, () -> true);
        assertEquals(12, passages.get());
        assertEquals(5, queries.get());
        assertEquals(16, report.samples);
        assertEquals(0.75, report.recall5, 0.000001);
        assertEquals(1.0, report.recall10, 0.000001);
    }

    @Test public void cancellationAndMalformedVectorsRefusePartialScores() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try {
            KnowledgeE5RetrievalBenchmark.run((purpose, text) -> {
                calls.incrementAndGet();
                return new float[]{1, 0};
            }, () -> calls.get() < 3);
            fail("Cancelled probe returned metrics");
        } catch (InterruptedIOException expected) { assertEquals(3, calls.get()); }
        for (float[] bad : new float[][]{{0, 0}, {Float.NaN, 1}, {1}}) {
            try {
                KnowledgeE5RetrievalBenchmark.rank(new float[]{1, 0}, new float[][]{bad}, 0);
                fail("Malformed vector accepted");
            } catch (IOException expected) { }
        }
    }
}
