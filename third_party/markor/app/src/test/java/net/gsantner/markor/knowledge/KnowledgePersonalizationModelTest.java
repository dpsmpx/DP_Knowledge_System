package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgePersonalizationModelTest {
    private static List<KnowledgePersonalizationModel.Example> corpus(){
        final List<KnowledgePersonalizationModel.Example> rows=new ArrayList<>();
        for(int q=0;q<3;q++)for(int i=0;i<4;i++){
            boolean relevant=i%2==0;
            rows.add(new KnowledgePersonalizationModel.Example("q"+q,"s"+q+"-"+i,"d"+q+"-"+i,
                    new double[]{.6,relevant?.9:.05,relevant?1:0,.25},relevant));
        }
        return rows;
    }
    @Test public void actualFitAndIndependentEvaluation()throws Exception{
        final KnowledgePersonalizationModel.Split split=KnowledgePersonalizationModel.split(corpus());
        assertEquals(8,split.train.size());
        assertEquals(4,split.validation.size());
        final KnowledgePersonalizationModel.Model model=KnowledgePersonalizationModel.train(split,()->true);
        final KnowledgePersonalizationModel.Comparison result=KnowledgePersonalizationModel.compare(model,()->true);
        assertEquals(1,result.trained.f1,1e-12);
        assertEquals(1,result.trained.balancedAccuracy,1e-12);
        assertTrue(result.trained.f1>result.baseline.f1);
        assertFalse(result.regressed);
        assertEquals(model.score(split.validation.get(0)),
                KnowledgePersonalizationModel.train(split,()->true).score(split.validation.get(0)),1e-12);
    }
    @Test public void sharedSourceOrDuplicateBytesDoNotLeak()throws Exception{
        final List<KnowledgePersonalizationModel.Example> rows=corpus();
        final KnowledgePersonalizationModel.Example old=rows.get(8);
        rows.set(8,new KnowledgePersonalizationModel.Example(old.queryId,"s0-0",old.sourceDigest,
                new double[]{1,1,1,1},true));
        try{KnowledgePersonalizationModel.split(rows);fail("Overlapping source split");}catch(IOException expected){}
        final List<KnowledgePersonalizationModel.Example> copy=corpus();
        copy.set(8,new KnowledgePersonalizationModel.Example("q2","new","d0-0",new double[]{1,1,1,1},true));
        try{KnowledgePersonalizationModel.split(copy);fail("Duplicate bytes split");}catch(IOException expected){}
    }
    @Test public void relabelAndBoundsAndCancellation()throws Exception{
        final List<KnowledgePersonalizationModel.Example> rows=corpus();
        KnowledgePersonalizationModel.put(rows,new KnowledgePersonalizationModel.Example("q0","s0-0","new",
                new double[]{0,0,0,1},false));
        assertEquals(12,rows.size());
        assertFalse(rows.get(11).relevant);
        try{KnowledgePersonalizationModel.train(KnowledgePersonalizationModel.split(corpus()),()->false);
            fail("Cancelled training ran");}catch(java.io.InterruptedIOException expected){}
        try{KnowledgePersonalizationModel.split(rows.subList(0,5));fail("Tiny dataset accepted");}catch(IOException expected){}
        double[] x=KnowledgePersonalizationModel.features("МЕДНЫЙ мост","Медный мост открыт",2);
        assertEquals(1,x[0],1e-12);assertEquals(1,x[2],1e-12);assertEquals(.5,x[3],1e-12);
    }
}
