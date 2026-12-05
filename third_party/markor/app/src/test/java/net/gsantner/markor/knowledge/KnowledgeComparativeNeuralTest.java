package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgeComparativeNeuralTest {
    @Test public void fixedIdsAndMatchedRanking()throws Exception{
        List<List<String>> rows=new ArrayList<>();
        for(int q=0;q<14;q++)rows.add(Collections.emptyList());
        rows.set(0,Arrays.asList("fixture-02.md","fixture-00.md","fixture-01.md"));
        rows.set(1,Collections.singletonList("fixture-01.md"));
        int[] ids=KnowledgeComparativeNeural.selection(rows);
        assertArrayEquals(new int[]{2,0,1,25},ids);
        byte[][] prompts=KnowledgeComparativeNeural.prompts(ids);
        assertEquals(4,prompts.length);
        assertArrayEquals(KnowledgeLocalRerankBenchmark.pairPrompt(
                KnowledgeComparativeRetrieval.query(0),KnowledgeLlmEvidence.excerpt(
                        KnowledgeComparativeRetrieval.document(2),KnowledgeComparativeRetrieval.query(0))),prompts[0]);
        ByteBuffer raw=ByteBuffer.allocate(16+4*16).putInt(0x44505232).putInt(4).putLong(100);
        for(double value:new double[]{.1,.9,.9,.5})raw.putDouble(value).putLong(25);
        KnowledgeComparativeNeural.Ranked result=KnowledgeComparativeNeural.rank(rows,
                KnowledgeComparativeNeural.decode(raw.array(),4));
        assertEquals(Arrays.asList("fixture-00.md","fixture-01.md","fixture-02.md"),result.rows.get(0));
        assertEquals(rows.get(1),result.rows.get(1));assertTrue(result.rows.get(2).isEmpty());
        assertTrue(result.elapsedUs[0]>=75000);
    }

    @Test public void rejectArbitraryAndMalformedSelection()throws Exception{
        for(int[] ids:new int[][]{null,{}, {-1},{336},{1,1},{24,0},new int[169],
                {0,1,2,3,4,5,6,7,8,9,10,11,12}}){
            try{KnowledgeComparativeNeural.validate(ids);fail("Invalid IDs");}
            catch(IOException expected){}
        }
        ByteBuffer raw=ByteBuffer.allocate(32).putInt(0x44505232).putInt(1).putLong(0).putDouble(1.1).putLong(1);
        try{KnowledgeComparativeNeural.decode(raw.array(),1);fail("Invalid probability");}
        catch(IOException expected){}
        try{KnowledgeComparativeNeural.decode(raw.array(),2);fail("Invalid length");}
        catch(IOException expected){}
    }
}
