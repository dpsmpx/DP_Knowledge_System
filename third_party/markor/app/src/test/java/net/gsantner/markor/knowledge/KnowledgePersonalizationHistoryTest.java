package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgePersonalizationHistoryTest {
    private static String hash(int n){return String.format(java.util.Locale.ROOT,"%064x",n);}
    private static KnowledgePersonalizationModel.Checkpoint checkpoint(int n)throws Exception{
        List<KnowledgePersonalizationModel.Example> rows=Collections.singletonList(
                new KnowledgePersonalizationModel.Example(hash(n),hash(20),hash(40),
                        new double[]{.5,.4,0,1},true));
        return KnowledgePersonalizationModel.decodeCheckpoint(
                KnowledgePersonalizationModel.encodeCheckpoint(rows,null));
    }
    @Test public void legacyReadAndBoundedHistoryRoundTrip()throws Exception{
        KnowledgePersonalizationModel.Checkpoint a=checkpoint(1),b=checkpoint(2),c=checkpoint(3),d=checkpoint(4);
        byte[] old=KnowledgePersonalizationModel.encodeCheckpoint(a.labels,a.model);
        List<KnowledgePersonalizationModel.Checkpoint> history=KnowledgePersonalizationHistory.decode(old);
        assertEquals(a.version,history.get(0).version);
        history=KnowledgePersonalizationHistory.prepend(history,b);
        history=KnowledgePersonalizationHistory.prepend(history,c);
        history=KnowledgePersonalizationHistory.prepend(history,d);
        assertEquals(3,history.size());assertEquals(d.version,history.get(0).version);
        assertEquals(b.version,history.get(2).version);
        byte[] bytes=KnowledgePersonalizationHistory.encode(history);
        List<KnowledgePersonalizationModel.Checkpoint> restored=KnowledgePersonalizationHistory.decode(bytes);
        assertArrayEquals(bytes,KnowledgePersonalizationHistory.encode(restored));
        history=KnowledgePersonalizationHistory.prepend(restored,b);
        assertEquals(b.version,history.get(0).version);
        assertEquals(d.version,history.get(1).version);
        assertEquals(c.version,history.get(2).version);
    }

    @Test public void malformedAndDuplicateHistoryRejected()throws Exception{
        KnowledgePersonalizationModel.Checkpoint a=checkpoint(1);
        byte[] bytes=KnowledgePersonalizationHistory.encode(Collections.singletonList(a));
        byte[] badSchema=bytes.clone();ByteBuffer.wrap(badSchema).putInt(4,2);
        byte[] badCount=bytes.clone();ByteBuffer.wrap(badCount).putInt(8,4);
        byte[] badLength=bytes.clone();ByteBuffer.wrap(badLength).putInt(12,Integer.MAX_VALUE);
        for(byte[] invalid:new byte[][]{badSchema,badCount,badLength,
                Arrays.copyOf(bytes,bytes.length-1),Arrays.copyOf(bytes,bytes.length+1)}){
            try{KnowledgePersonalizationHistory.decode(invalid);fail("Invalid history accepted");}
            catch(IOException expected){}
        }
        try{KnowledgePersonalizationHistory.encode(Arrays.asList(a,a));fail("Duplicate version accepted");}
        catch(IOException expected){}
    }

    @Test public void realModelPreviewKeepsCandidateSetAndStableTies()throws Exception{
        List<KnowledgePersonalizationModel.Example> rows=new ArrayList<>();
        for(int q=0;q<3;q++)for(int i=0;i<4;i++){
            boolean relevant=i%2==0;
            rows.add(new KnowledgePersonalizationModel.Example(hash(q+1),hash(20+q*4+i),
                    hash(40+q*4+i),new double[]{.6,relevant?.9:.05,relevant?1:0,.25},relevant));
        }
        KnowledgePersonalizationModel.Model model=KnowledgePersonalizationModel.train(
                KnowledgePersonalizationModel.split(rows),()->true);
        List<double[]> input=Arrays.asList(new double[]{.6,.05,0,.25},
                new double[]{.6,.9,1,.25},new double[]{.6,.9,1,.25});
        List<KnowledgePersonalizationModel.Ranked> order=KnowledgePersonalizationModel.preview(model,input,()->true);
        assertEquals(3,order.size());assertEquals(1,order.get(0).index);
        assertEquals(2,order.get(1).index);assertEquals(0,order.get(2).index);
        assertTrue(order.get(0).score>order.get(2).score);
        try{KnowledgePersonalizationModel.preview(model,input,()->false);fail("Cancelled preview");}
        catch(java.io.InterruptedIOException expected){}
        try{KnowledgePersonalizationModel.preview(model,Collections.singletonList(new double[]{Double.NaN,0,0,0}),()->true);
            fail("Invalid features");}catch(IllegalArgumentException expected){}
    }
}
