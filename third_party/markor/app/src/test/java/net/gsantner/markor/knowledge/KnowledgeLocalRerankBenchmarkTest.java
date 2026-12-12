package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class KnowledgeLocalRerankBenchmarkTest {
    private static byte[] frame(double[] scores, long load, long pairTime) {
        final ByteBuffer out = ByteBuffer.allocate(16 + 16 * 16);
        out.putInt(0x44505231).putInt(16).putLong(load);
        for (int i = 0; i < 16; i++) out.putDouble(scores[i % 4]).putLong(pairTime);
        return out.array();
    }

    @Test public void onlyPinnedRerankRoleAndFixedPairs() {
        int count = 0;
        for (KnowledgeModelCatalog.Artifact model : KnowledgeModelCatalog.ARTIFACTS) {
            boolean eligible = model.role == KnowledgeModelPolicy.Role.RERANKING;
            assertEquals(eligible, KnowledgeLocalRerankBenchmark.approved(model.expectedSha256, 400_000_000L));
            if (eligible) count++;
        }
        assertEquals(2, count);
        assertFalse(KnowledgeLocalRerankBenchmark.approved("a".repeat(64), 100));
        assertEquals(16, KnowledgeLocalRerankBenchmark.prompts().length);
        String prompt = new String(KnowledgeLocalRerankBenchmark.prompts()[0], StandardCharsets.UTF_8);
        assertTrue(prompt.contains("<Query>: How can I restore"));
        assertTrue(prompt.contains("<Document>: Deleted files"));
        assertTrue(prompt.endsWith("</think>\n\n"));
        assertEquals("5204fd201f04b5991392359e56f257e76f9b38c1d2f297019d8221afc2e26c8e",
                KnowledgeLocalRerankBenchmark.corpusSha256());
    }

    @Test public void gradedMetricsAndTies() {
        assertArrayEquals(new int[]{3,1,0,2}, KnowledgeLocalRerankBenchmark.order(
                new double[]{0,1,0,1}, new int[]{3,0,1,2}));
        final KnowledgeLocalRerankBenchmark.Metrics ideal = KnowledgeLocalRerankBenchmark.metrics(
                new int[][]{{1,3,0,2}}, new int[][]{{0,2,0,1}});
        assertEquals(1, ideal.ndcg3, 1e-12);
        assertEquals(1, ideal.recall2, 1e-12);
        assertEquals(1, ideal.mrr4, 1e-12);
        assertEquals(1, ideal.top1, 1e-12);
        final KnowledgeLocalRerankBenchmark.Metrics bad = KnowledgeLocalRerankBenchmark.metrics(
                new int[][]{{0,2,3,1}}, new int[][]{{0,2,0,1}});
        assertEquals(0, bad.recall2, 1e-12);
        assertEquals(1.0/3, bad.mrr4, 1e-12);
        assertEquals(0, bad.top1, 1e-12);
        assertTrue(bad.ndcg3 < ideal.ndcg3);
    }

    @Test public void measuredFrameUsesSameCandidatesAndDetectsRegression() throws Exception {
        final KnowledgeLocalRerankBenchmark.Report good =
                KnowledgeLocalRerankBenchmark.decode(frame(new double[]{-5,10,-4,9}, 100, 25));
        assertEquals(16, good.pairs);
        assertEquals(1, good.reranked.recall2, 1e-12);
        assertEquals(1, good.reranked.mrr4, 1e-12);
        assertEquals(25, good.p95Millis);
        final KnowledgeLocalRerankBenchmark.Report tied =
                KnowledgeLocalRerankBenchmark.decode(frame(new double[]{0,0,0,0}, 100, 25));
        assertEquals(tied.baseline.ndcg3, tied.reranked.ndcg3, 1e-12);
        assertFalse(tied.regressed);
        final KnowledgeLocalRerankBenchmark.Report bad =
                KnowledgeLocalRerankBenchmark.decode(frame(new double[]{10,-5,9,-4}, 100, 25));
        assertTrue(bad.regressed);
        assertEquals(0, bad.reranked.recall2, 1e-12);
    }

    @Test public void rankHeadUsesExplicitBoundedProbabilityFrame() throws Exception {
        byte[] bytes=frame(new double[]{.01,.99,.02,.98},100,25);
        ByteBuffer.wrap(bytes).putInt(0x44505232);
        KnowledgeLocalRerankBenchmark.Report report=KnowledgeLocalRerankBenchmark.decode(bytes);
        assertEquals("qwen3-rank-pooling-p-yes",report.scoreKind);
        assertEquals(1,report.reranked.recall2,1e-12);
        assertEquals("causal-yes-minus-no-logit",KnowledgeLocalRerankBenchmark.decode(
                frame(new double[]{-5,10,-4,9},100,25)).scoreKind);
        for(double invalid:new double[]{-0.01,1.01,Double.NaN}){
            byte[] bad=frame(new double[]{invalid,.5,.5,.5},0,0);
            ByteBuffer.wrap(bad).putInt(0x44505232);
            try{KnowledgeLocalRerankBenchmark.decode(bad);fail("Invalid probability");}
            catch(IOException expected){}
        }
    }

    @Test public void parityEvidenceBindsEveryPromptAndScore() throws Exception {
        byte[] raw=frame(new double[]{-5,10,-4,9},100,25);
        KnowledgeLocalRerankBenchmark.Report report=KnowledgeLocalRerankBenchmark.decode(raw);
        String evidence=report.parityEvidence("a".repeat(64));
        String[] lines=evidence.split("\\n");
        assertEquals(22,lines.length);
        assertEquals("DPKS-M5-PARITY-V1",lines[0]);
        assertEquals("model_sha256="+"a".repeat(64),lines[1]);
        assertEquals("corpus_sha256="+report.corpusSha256,lines[2]);
        assertEquals("score_kind=causal-yes-minus-no-logit",lines[3]);
        assertTrue(lines[6].matches("0,0,[0-9a-f]{64},0,-5.0,25"));
        assertTrue(lines[21].matches("3,3,[0-9a-f]{64},2,9.0,25"));
        java.util.Arrays.fill(raw,(byte)0);
        assertEquals(evidence,report.parityEvidence("a".repeat(64)));
        try{report.parityEvidence("not-a-hash");fail("Invalid identity");}
        catch(IllegalArgumentException expected){}
    }

    @Test public void malformedAndIncompleteResultsAreRejected() throws Exception {
        for (byte[] bytes : new byte[][]{null, new byte[16],
                frame(new double[]{Double.NaN,0,0,0}, 0, 0),
                frame(new double[]{Double.POSITIVE_INFINITY,0,0,0}, 0, 0),
                frame(new double[]{0,0,0,0}, -1, 0),
                frame(new double[]{0,0,0,0}, 0, 180_000),
                frame(new double[]{0,0,0,0}, 0, -1)}) {
            try {
                KnowledgeLocalRerankBenchmark.decode(bytes);
                fail("Invalid frame accepted");
            } catch (IOException expected) { }
        }
        try {
            KnowledgeLocalRerankBenchmark.order(new double[]{0,1,2,3}, new int[]{0,0,2,3});
            fail("Invalid candidate permutation accepted");
        } catch (IllegalArgumentException expected) { }
    }
}
