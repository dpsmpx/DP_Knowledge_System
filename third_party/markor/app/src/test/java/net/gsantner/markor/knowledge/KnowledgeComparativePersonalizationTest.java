package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgeComparativePersonalizationTest {
    @Test public void disjointTrainingAndRealFit()throws Exception{
        KnowledgeComparativePersonalization.ensureDisjoint();
        List<KnowledgePersonalizationModel.Example> labels=new ArrayList<>();
        for(int g=0;g<6;g++){
            List<String> paths=new ArrayList<>();
            for(int d=0;d<4;d++)paths.add(KnowledgeComparativePersonalization.path(g,d));
            labels.addAll(KnowledgeComparativePersonalization.examples(g,paths));
        }
        KnowledgePersonalizationModel.Split split=KnowledgePersonalizationModel.split(labels);
        assertEquals(16,split.train.size());assertEquals(8,split.validation.size());
        KnowledgePersonalizationModel.Model model=KnowledgePersonalizationModel.train(split,()->true);
        assertNotNull(KnowledgePersonalizationModel.compare(model,()->true));
        List<String> candidates=Arrays.asList("fixture-02.md","fixture-00.md","fixture-01.md");
        List<String> ranked=KnowledgeComparativePersonalization.rank(model,
                KnowledgeComparativeRetrieval.query(0),candidates,()->true);
        assertEquals(3,ranked.size());
        assertTrue(ranked.containsAll(candidates));
        assertEquals(ranked,KnowledgeComparativePersonalization.rank(model,
                KnowledgeComparativeRetrieval.query(0),candidates,()->true));
        assertTrue(KnowledgeComparativePersonalization.corpusSha256().matches("[0-9a-f]{64}"));
        assertNotEquals(KnowledgeComparativeRetrieval.corpusSha256(),
                KnowledgeComparativePersonalization.corpusSha256());
        try{KnowledgeComparativePersonalization.rank(model,"test",candidates,()->false);fail("Cancelled");}
        catch(java.io.InterruptedIOException expected){}
    }

    @Test public void malformedTrainingCandidatesRefused()throws Exception{
        try{KnowledgeComparativePersonalization.examples(0,Arrays.asList("training-00-00.md",
                "training-00-00.md","training-00-02.md","training-00-03.md"));fail("Duplicate");}
        catch(IOException expected){}
        try{KnowledgeComparativePersonalization.examples(0,Collections.emptyList());fail("Incomplete");}
        catch(IOException expected){}
    }

    @Test public void pairedWinsLossesAndCeiling()throws Exception{
        List<List<String>> before=new ArrayList<>(),after=new ArrayList<>();
        for(int q=0;q<14;q++){
            List<String> ideal=KnowledgeComparativeRetrieval.ideal(q);
            before.add(new ArrayList<>(ideal));after.add(new ArrayList<>(ideal));
        }
        Collections.reverse(before.get(0));
        Collections.reverse(after.get(1));
        KnowledgeComparativeRetrieval.Metrics b=KnowledgeComparativeRetrieval.metrics(before,new long[14]),
                a=KnowledgeComparativeRetrieval.metrics(after,new long[14]);
        KnowledgeComparativeRetrieval.Paired paired=KnowledgeComparativeRetrieval.paired(before,after,b,a);
        assertEquals(1,paired.wins);assertEquals(1,paired.losses);assertEquals(10,paired.ties);
        assertEquals(1,paired.candidateRecall,1e-12);assertFalse(paired.regressed);
        after.get(0).set(0,"fixture-03.md");
        try{KnowledgeComparativeRetrieval.paired(before,after,b,a);fail("Changed candidate set");}
        catch(IOException expected){}
    }
}
