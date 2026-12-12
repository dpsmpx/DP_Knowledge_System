/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Only numeric IDs of fixed M7 query/document pairs cross the Binder boundary. */
final class KnowledgeComparativeNeural {
    static final int REQUEST_FIXTURE = -2, MAX_PAIRS = 168;
    static final long WATCHDOG_MS = 900_000L;
    private KnowledgeComparativeNeural(){}

    static int[] validate(int[] ids)throws IOException{
        if(ids==null||ids.length<1||ids.length>MAX_PAIRS)throw new IOException("Invalid pair count");
        final int docs=KnowledgeComparativeRetrieval.documents(),queries=KnowledgeComparativeRetrieval.queries();
        final Set<Integer> seen=new HashSet<>();
        final int[] counts=new int[queries];
        int previous=-1;
        for(int id:ids){
            if(id<0||id>=docs*queries||id/docs<previous||!seen.add(id)
                    ||++counts[id/docs]>KnowledgeComparativePersonalization.CANDIDATES)
                throw new IOException("Invalid fixed pair selection");
            previous=id/docs;
        }
        return ids.clone();
    }

    static byte[][] prompts(int[] ids)throws IOException{
        ids=validate(ids);
        final int docs=KnowledgeComparativeRetrieval.documents();
        byte[][] result=new byte[ids.length][];
        for(int i=0;i<ids.length;i++){
            int q=ids[i]/docs,d=ids[i]%docs;
            String question=KnowledgeComparativeRetrieval.query(q);
            result[i]=KnowledgeLocalRerankBenchmark.pairPrompt(question,
                    KnowledgeLlmEvidence.excerpt(KnowledgeComparativeRetrieval.document(d),question));
        }
        return result;
    }

    static final class Scores {
        final long loadMs;
        final String kind;
        private final double[] values;
        private final long[] times;
        private Scores(long load,String kind,double[] values,long[] times){
            loadMs=load;this.kind=kind;this.values=values;this.times=times;
        }
    }

    static Scores decode(byte[] frame,int count)throws IOException{
        if(count<1||count>MAX_PAIRS||frame==null||frame.length!=16+16*count)
            throw new IOException("Invalid comparative result size");
        ByteBuffer in=ByteBuffer.wrap(frame);
        int magic=in.getInt();
        if((magic!=0x44505231&&magic!=0x44505232)||in.getInt()!=count)
            throw new IOException("Invalid comparative result identity");
        long load=in.getLong(),total=load;
        if(load<0||load>WATCHDOG_MS)throw new IOException("Invalid load timing");
        double[] scores=new double[count];long[] times=new long[count];
        for(int i=0;i<count;i++){
            double value=in.getDouble();long time=in.getLong();
            if(!Double.isFinite(value)||(magic==0x44505232&&(value<0||value>1))
                    ||time<0||time>WATCHDOG_MS-total)throw new IOException("Invalid comparative score");
            scores[i]=value;times[i]=time;total+=time;
        }
        return new Scores(load,magic==0x44505232?"qwen3-rank-pooling-p-yes":"causal-yes-minus-no-logit",scores,times);
    }

    static int[] selection(List<List<String>> rows)throws IOException{
        if(rows.size()!=KnowledgeComparativeRetrieval.queries())throw new IOException("Incomplete shortlist");
        List<Integer> ids=new ArrayList<>();
        for(int q=0;q<rows.size();q++)for(String path:rows.get(q))
            ids.add(q*KnowledgeComparativeRetrieval.documents()+KnowledgeComparativeRetrieval.id(path));
        int[] out=new int[ids.size()];
        for(int i=0;i<out.length;i++)out[i]=ids.get(i);
        return validate(out);
    }

    static final class Ranked {
        final List<List<String>> rows;
        final long[] elapsedUs;
        Ranked(List<List<String>> rows,long[] elapsed){this.rows=rows;elapsedUs=elapsed;}
    }

    static Ranked rank(List<List<String>> candidates,Scores scores)throws IOException{
        final int[] ids=selection(candidates);
        if(scores==null||scores.values.length!=ids.length)throw new IOException("Mismatched scores");
        int offset=0;
        List<List<String>> result=new ArrayList<>();
        long[] times=new long[candidates.size()];
        for(int q=0;q<candidates.size();q++){
            List<String> rows=candidates.get(q);
            final int start=offset;
            List<Integer> order=new ArrayList<>();
            for(int i=0;i<rows.size();i++){order.add(i);times[q]+=scores.times[offset+i]*1000L;}
            long rankStart=System.nanoTime();
            // Stable ties retain the exact FTS order.
            order.sort(Comparator.comparingDouble((Integer i)->scores.values[start+i]).reversed());
            List<String> sorted=new ArrayList<>();
            for(int i:order)sorted.add(rows.get(i));
            times[q]+=(System.nanoTime()-rankStart)/1000L;
            result.add(Collections.unmodifiableList(sorted));
            offset+=rows.size();
        }
        return new Ranked(Collections.unmodifiableList(result),times);
    }
}
