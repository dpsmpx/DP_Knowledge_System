package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgeComparativeRetrievalTest {
    private static List<List<String>> ideal(){
        List<List<String>> rows=new ArrayList<>();
        for(int q=0;q<KnowledgeComparativeRetrieval.queries();q++)
            rows.add(KnowledgeComparativeRetrieval.ideal(q));
        return rows;
    }
    @Test public void qualityDenominatorsAndNegatives()throws Exception{
        List<List<String>> rows=ideal();
        long[] times=new long[14];
        for(int i=0;i<times.length;i++)times[i]=i+1;
        KnowledgeComparativeRetrieval.Metrics r=KnowledgeComparativeRetrieval.metrics(rows,times);
        assertEquals(12,r.answerable);assertEquals(2,r.noGold);assertEquals(0,r.noGoldWithHits);
        assertEquals(1,r.recall5,1e-12);assertEquals(.4,r.precision5,1e-12);
        assertEquals(1,r.mrr5,1e-12);assertEquals(1,r.ndcg5,1e-12);
        assertEquals(7,r.p50us);assertEquals(14,r.p95us);
        rows.set(12,Collections.singletonList(KnowledgeComparativeRetrieval.path(0)));
        KnowledgeComparativeRetrieval.Metrics next=KnowledgeComparativeRetrieval.metrics(rows,times);
        assertEquals(1,next.noGoldWithHits);assertEquals(r.ndcg5,next.ndcg5,1e-12);
    }
    @Test public void partialAndMissedRanksAffectQuality()throws Exception{
        List<List<String>> rows=ideal();
        rows.set(0,Arrays.asList(KnowledgeComparativeRetrieval.path(3),KnowledgeComparativeRetrieval.path(1)));
        rows.set(1,Collections.emptyList());
        KnowledgeComparativeRetrieval.Metrics r=KnowledgeComparativeRetrieval.metrics(rows,new long[14]);
        assertEquals(10.5/12,r.recall5,1e-12);
        assertEquals(10.5/12,r.mrr5,1e-12);
        assertTrue(r.ndcg5<r.recall5);
        assertTrue(KnowledgeComparativeRetrieval.corpusSha256().matches("[0-9a-f]{64}"));
    }
    @Test public void invalidRankingsRefused()throws Exception{
        for(List<String> invalid:Arrays.asList(Arrays.asList("fixture-00.md","fixture-00.md"),
                Collections.singletonList("unknown.md"),
                Arrays.asList("fixture-00.md","fixture-01.md","fixture-02.md","fixture-03.md","fixture-04.md","fixture-05.md"))){
            List<List<String>> rows=ideal();rows.set(0,invalid);
            try{KnowledgeComparativeRetrieval.metrics(rows,new long[14]);fail("Invalid ranking");}
            catch(IOException expected){}
        }
    }
}
