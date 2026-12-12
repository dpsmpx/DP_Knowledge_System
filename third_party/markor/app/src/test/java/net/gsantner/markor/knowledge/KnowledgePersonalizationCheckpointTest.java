package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
import java.io.IOException;
import java.nio.ByteBuffer;
import static org.junit.Assert.*;

public class KnowledgePersonalizationCheckpointTest {
    private static String hash(int n){return String.format(java.util.Locale.ROOT,"%064x",n);}
    private static List<KnowledgePersonalizationModel.Example> corpus(){
        List<KnowledgePersonalizationModel.Example> rows=new ArrayList<>();
        for(int q=0;q<3;q++)for(int i=0;i<4;i++){
            boolean relevant=i%2==0;
            rows.add(new KnowledgePersonalizationModel.Example(hash(q+1),hash(20+q*4+i),
                    hash(40+q*4+i),new double[]{.6,relevant?.9:.05,relevant?1:0,.25},relevant));
        }
        return rows;
    }
    @Test public void exactRoundTripAndSeparateEvaluation()throws Exception{
        List<KnowledgePersonalizationModel.Example> rows=corpus();
        KnowledgePersonalizationModel.Model fit=KnowledgePersonalizationModel.train(
                KnowledgePersonalizationModel.split(rows),()->true);
        byte[] bytes=KnowledgePersonalizationModel.encodeCheckpoint(rows,fit);
        KnowledgePersonalizationModel.Checkpoint restored=KnowledgePersonalizationModel.decodeCheckpoint(bytes);
        assertEquals(12,restored.labels.size());
        assertNotNull(restored.model);
        assertTrue(restored.version.matches("[0-9a-f]{64}"));
        assertArrayEquals(bytes,KnowledgePersonalizationModel.encodeCheckpoint(restored.labels,restored.model));
        assertEquals(KnowledgePersonalizationModel.compare(fit,()->true).trained.f1,
                KnowledgePersonalizationModel.compare(restored.model,()->true).trained.f1,1e-12);
        assertNull(KnowledgePersonalizationModel.decodeCheckpoint(
                KnowledgePersonalizationModel.encodeCheckpoint(rows,null)).model);
    }
    @Test public void staleFitCannotBeSavedWithEditedLabels()throws Exception{
        List<KnowledgePersonalizationModel.Example> rows=corpus();
        KnowledgePersonalizationModel.Model fit=KnowledgePersonalizationModel.train(
                KnowledgePersonalizationModel.split(rows),()->true);
        rows.set(0,new KnowledgePersonalizationModel.Example(hash(1),hash(20),hash(40),
                new double[]{0,0,0,1},false));
        try{KnowledgePersonalizationModel.encodeCheckpoint(rows,fit);fail("Stale fit");}
        catch(IOException expected){}
    }
    @Test public void malformedFramesRejected()throws Exception{
        byte[] bytes=KnowledgePersonalizationModel.encodeCheckpoint(corpus(),null);
        byte[] badSchema=bytes.clone();ByteBuffer.wrap(badSchema).putInt(4,2);
        byte[] excessive=bytes.clone();ByteBuffer.wrap(excessive).putInt(8,97);
        byte[] badFlag=bytes.clone();badFlag[badFlag.length-1]=2;
        for(byte[] invalid:new byte[][]{badSchema,excessive,badFlag,
                Arrays.copyOf(bytes,bytes.length-1),Arrays.copyOf(bytes,bytes.length+1),new byte[32769]}){
            try{KnowledgePersonalizationModel.decodeCheckpoint(invalid);fail("Invalid checkpoint");}
            catch(IOException expected){}
        }
    }
}
