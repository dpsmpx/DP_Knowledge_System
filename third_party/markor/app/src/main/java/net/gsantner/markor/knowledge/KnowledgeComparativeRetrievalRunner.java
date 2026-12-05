/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.os.SystemClock;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Actual Android disposable FTS4/LSH index and RRF; only fixed synthetic files. */
final class KnowledgeComparativeRetrievalRunner {
    private static final String KEY="m7-comparative-synthetic-v1";
    private static final long TIME_LIMIT=300_000L;
    private KnowledgeComparativeRetrievalRunner(){}

    static final class Report {
        final KnowledgeComparativeRetrieval.Metrics fts,semantic,hybrid,fts12,personalized;
        final KnowledgeComparativeRetrieval.Paired paired;
        final KnowledgePersonalizationModel.Comparison trainingComparison;
        final long trainingMs;
        final int trainCount,validationCount;
        final String trainingSha256;
        final int documents,queries;
        final long indexMs,embeddingMs;
        final String corpusSha256;
        Report(KnowledgeComparativeRetrieval.Metrics fts,
                KnowledgeComparativeRetrieval.Metrics semantic,
                KnowledgeComparativeRetrieval.Metrics hybrid,long indexMs,long embeddingMs,
                KnowledgeComparativeRetrieval.Metrics fts12,KnowledgeComparativeRetrieval.Metrics personalized,
                KnowledgeComparativeRetrieval.Paired paired,KnowledgePersonalizationModel.Model model,
                KnowledgePersonalizationModel.Comparison trainingComparison)throws Exception{
            this.fts=fts;this.semantic=semantic;this.hybrid=hybrid;
            this.indexMs=indexMs;this.embeddingMs=embeddingMs;
            this.fts12=fts12;this.personalized=personalized;this.paired=paired;
            this.trainingComparison=trainingComparison;trainingMs=model.trainMillis;
            trainCount=model.trainCount;validationCount=model.validationCount;
            trainingSha256=KnowledgeComparativePersonalization.corpusSha256();
            documents=KnowledgeComparativeRetrieval.documents();
            queries=KnowledgeComparativeRetrieval.queries();
            corpusSha256=KnowledgeComparativeRetrieval.corpusSha256();
        }
    }

    private static void check(BooleanSupplier access,long started)throws IOException{
        if(Thread.currentThread().isInterrupted()||access==null||!access.getAsBoolean())
            throw new InterruptedIOException("Comparative benchmark cancelled");
        if(SystemClock.elapsedRealtime()-started>=TIME_LIMIT)throw new IOException("Benchmark deadline");
    }

    static Report run(Context context,KnowledgeE5RetrievalBenchmark.Embedder embedder,
            BooleanSupplier access)throws Exception{
        if(context==null||embedder==null)throw new IOException("Missing benchmark runtime");
        final long started=SystemClock.elapsedRealtime();
        check(access,started);
        final File sandbox=new File(context.getCacheDir(),"dpks-m7-comparative-"+UUID.randomUUID());
        if(!sandbox.mkdir())throw new IOException("Cannot create benchmark sandbox");
        try{
            final File vault=new File(sandbox,"vault");
            if(!vault.mkdir())throw new IOException("Cannot create fixture vault");
            final int count=KnowledgeComparativeRetrieval.documents();
            for(int d=0;d<count;d++){
                check(access,started);
                byte[] bytes=KnowledgeComparativeRetrieval.document(d).getBytes(StandardCharsets.UTF_8);
                try(FileOutputStream out=new FileOutputStream(new File(vault,KnowledgeComparativeRetrieval.path(d)))){
                    out.write(bytes);
                }
            }
            final KnowledgeLocalIndex index=new KnowledgeLocalIndex(new File(sandbox,"fixture.sqlite"));
            final long indexStart=SystemClock.elapsedRealtime();
            final KnowledgeVaultScanner.Snapshot snapshot=KnowledgeVaultScanner.scan(vault,count+1,
                    ()->!access.getAsBoolean()||Thread.currentThread().isInterrupted());
            if(snapshot.notes.size()!=count||snapshot.truncated||snapshot.unreadableDirectories!=0)
                throw new IOException("Incomplete fixture scan");
            final KnowledgeLocalIndex.SyncResult sync=index.synchronize(vault,snapshot,
                    ()->!access.getAsBoolean()||Thread.currentThread().isInterrupted());
            final long indexMs=SystemClock.elapsedRealtime()-indexStart;
            if(sync.indexed!=count||sync.unverified!=0||sync.oversized!=0)
                throw new IOException("Incomplete fixture index");

            check(access,started);
            final long embedStart=SystemClock.elapsedRealtime();
            int dimensions=0;
            for(KnowledgeVaultScanner.Note note:snapshot.notes){
                check(access,started);
                int d=KnowledgeComparativeRetrieval.id(note.relativePath);
                String text=KnowledgeComparativeRetrieval.document(d);
                byte[] raw=text.getBytes(StandardCharsets.UTF_8);
                final byte[] seal=MessageDigest.getInstance("SHA-256").digest(raw);
                final List<KnowledgeEmbeddingChunks.Chunk> chunks=KnowledgeEmbeddingChunks.fromNote(text);
                if(chunks.size()!=1)throw new IOException("Unexpected fixture chunk count");
                float[] vector=KnowledgeEmbeddingVectors.normalize(embedder.embed(
                        KnowledgeE5Text.Purpose.PASSAGE,chunks.get(0).text));
                check(access,started);
                if(dimensions==0)dimensions=vector.length;
                if(vector.length!=dimensions)throw new IOException("Inconsistent vector dimensions");
                if(index.beginEmbedding(note.relativePath,note.modifiedAtMillis,note.sizeBytes,
                        KEY,1,false,seal)!=0)throw new IOException("Unexpected embedding resume");
                index.appendEmbeddingBatch(note.relativePath,note.modifiedAtMillis,note.sizeBytes,
                        KEY,chunks,0,new float[][]{vector},seal);
                if(!index.hasEmbeddings(note.relativePath,note.modifiedAtMillis,note.sizeBytes,KEY))
                    throw new IOException("Incomplete fixture embedding");
            }
            final long embeddingMs=SystemClock.elapsedRealtime()-embedStart;
            if(index.embeddingNoteCount(KEY)!=count)throw new IOException("Missing fixture vectors");

            // The M6 fit uses a separate synthetic index, not test-corpus labels.
            final KnowledgePersonalizationModel.Model personal=trainPersonal(sandbox,access,started);
            final KnowledgePersonalizationModel.Comparison comparison=
                    KnowledgePersonalizationModel.compare(personal,access);
            // One unmeasured warmup, then one execution per fixed question.
            check(access,started);
            index.evidenceSearch(KnowledgeComparativeRetrieval.query(0),KnowledgeComparativeRetrieval.LIMIT);
            float[] warm=KnowledgeEmbeddingVectors.normalize(embedder.embed(KnowledgeE5Text.Purpose.QUERY,
                    KnowledgeComparativeRetrieval.query(0)));
            if(warm.length!=dimensions)throw new IOException("Query dimension mismatch");
            index.semanticSearch(KEY,warm,KnowledgeComparativeRetrieval.LIMIT);
            List<String> warmPersonal=new ArrayList<>();
            for(KnowledgeLocalIndex.Hit hit:index.evidenceSearch(KnowledgeComparativeRetrieval.query(0),12))
                warmPersonal.add(hit.relativePath);
            KnowledgeComparativePersonalization.rank(personal,KnowledgeComparativeRetrieval.query(0),warmPersonal,access);
            final int queries=KnowledgeComparativeRetrieval.queries();
            List<List<String>> lexical=new ArrayList<>(),semantic=new ArrayList<>(),hybrid=new ArrayList<>();
            List<List<String>> matched=new ArrayList<>(),reranked=new ArrayList<>(),
                    matchedFull=new ArrayList<>(),rerankedFull=new ArrayList<>();
            long[] ft=new long[queries],st=new long[queries],ht=new long[queries],
                    mt=new long[queries],pt=new long[queries];
            for(int q=0;q<queries;q++){
                check(access,started);
                final String question=KnowledgeComparativeRetrieval.query(q);
                long before=SystemClock.elapsedRealtimeNanos();
                List<String> l=new ArrayList<>();
                for(KnowledgeLocalIndex.Hit hit:index.evidenceSearch(question,KnowledgeComparativeRetrieval.LIMIT))
                    l.add(hit.relativePath);
                ft[q]=(SystemClock.elapsedRealtimeNanos()-before)/1000L;
                check(access,started);
                before=SystemClock.elapsedRealtimeNanos();
                float[] query=KnowledgeEmbeddingVectors.normalize(embedder.embed(KnowledgeE5Text.Purpose.QUERY,question));
                if(query.length!=dimensions)throw new IOException("Query dimension mismatch");
                check(access,started);
                List<String> s=new ArrayList<>();
                for(KnowledgeLocalIndex.SemanticHit hit:index.semanticSearch(KEY,query,KnowledgeComparativeRetrieval.LIMIT))
                    s.add(hit.relativePath);
                st[q]=(SystemClock.elapsedRealtimeNanos()-before)/1000L;
                before=SystemClock.elapsedRealtimeNanos();
                List<String> h=KnowledgeHybridRanking.combine(l,s,KnowledgeComparativeRetrieval.K);
                ht[q]=ft[q]+st[q]+(SystemClock.elapsedRealtimeNanos()-before)/1000L;
                lexical.add(top(l));semantic.add(top(s));hybrid.add(h);
                check(access,started);
                before=SystemClock.elapsedRealtimeNanos();
                List<String> shortlist=new ArrayList<>();
                for(KnowledgeLocalIndex.Hit hit:index.evidenceSearch(question,KnowledgeComparativePersonalization.CANDIDATES))
                    shortlist.add(hit.relativePath);
                mt[q]=(SystemClock.elapsedRealtimeNanos()-before)/1000L;
                before=SystemClock.elapsedRealtimeNanos();
                List<String> ordered=KnowledgeComparativePersonalization.rank(personal,question,shortlist,access);
                pt[q]=mt[q]+(SystemClock.elapsedRealtimeNanos()-before)/1000L;
                matched.add(top(shortlist));reranked.add(top(ordered));
                matchedFull.add(shortlist);rerankedFull.add(ordered);
                check(access,started);
            }
            final KnowledgeComparativeRetrieval.Metrics baseline=KnowledgeComparativeRetrieval.metrics(matched,mt),
                    personalized=KnowledgeComparativeRetrieval.metrics(reranked,pt);
            return new Report(KnowledgeComparativeRetrieval.metrics(lexical,ft),
                    KnowledgeComparativeRetrieval.metrics(semantic,st),
                    KnowledgeComparativeRetrieval.metrics(hybrid,ht),indexMs,embeddingMs,
                    baseline,personalized,KnowledgeComparativeRetrieval.paired(matchedFull,rerankedFull,
                            baseline,personalized),personal,comparison);
        }finally{
            // The only created files are inside this fresh private cache child.
            remove(sandbox,sandbox.getCanonicalPath());
        }
    }

    interface NeuralScorer {
        KnowledgeComparativeNeural.Scores score(int[] ids)throws Exception;
    }

    static final class NeuralReport {
        final KnowledgeComparativeRetrieval.Metrics fts,personal,neural;
        final KnowledgeComparativeRetrieval.Paired m6,m5;
        final String corpusSha,trainingSha,scoreKind;
        final long loadMs,fitMs;
        final int pairs;
        NeuralReport(KnowledgeComparativeRetrieval.Metrics f,KnowledgeComparativeRetrieval.Metrics p,
                KnowledgeComparativeRetrieval.Metrics n,KnowledgeComparativeRetrieval.Paired m6,
                KnowledgeComparativeRetrieval.Paired m5,KnowledgeComparativeNeural.Scores scores,
                KnowledgePersonalizationModel.Model model,int pairs)throws Exception{
            fts=f;personal=p;neural=n;this.m6=m6;this.m5=m5;
            corpusSha=KnowledgeComparativeRetrieval.corpusSha256();
            trainingSha=KnowledgeComparativePersonalization.corpusSha256();
            scoreKind=scores.kind;loadMs=scores.loadMs;fitMs=model.trainMillis;this.pairs=pairs;
        }
    }

    /** Independent no-E5 route; one model load, same actual FTS12 for M5/M6. */
    static NeuralReport runNeural(Context context,NeuralScorer scorer,BooleanSupplier access)throws Exception{
        long started=SystemClock.elapsedRealtime();
        check(access,started);
        File sandbox=new File(context.getCacheDir(),"dpks-m7-neural-"+UUID.randomUUID());
        if(!sandbox.mkdir())throw new IOException("Cannot create neural sandbox");
        try{
            File vault=new File(sandbox,"vault");
            if(!vault.mkdir())throw new IOException("Cannot create fixture vault");
            int count=KnowledgeComparativeRetrieval.documents(),queries=KnowledgeComparativeRetrieval.queries();
            for(int d=0;d<count;d++){
                check(access,started);
                try(FileOutputStream out=new FileOutputStream(new File(vault,KnowledgeComparativeRetrieval.path(d)))){
                    out.write(KnowledgeComparativeRetrieval.document(d).getBytes(StandardCharsets.UTF_8));
                }
            }
            KnowledgeLocalIndex index=new KnowledgeLocalIndex(new File(sandbox,"fixture.sqlite"));
            KnowledgeVaultScanner.Snapshot snapshot=KnowledgeVaultScanner.scan(vault,count+1,
                    ()->!access.getAsBoolean()||Thread.currentThread().isInterrupted());
            if(snapshot.notes.size()!=count||snapshot.truncated||snapshot.unreadableDirectories!=0)
                throw new IOException("Incomplete fixture scan");
            KnowledgeLocalIndex.SyncResult sync=index.synchronize(vault,snapshot,
                    ()->!access.getAsBoolean()||Thread.currentThread().isInterrupted());
            if(sync.indexed!=count||sync.unverified!=0||sync.oversized!=0)
                throw new IOException("Incomplete fixture index");
            KnowledgePersonalizationModel.Model model=trainPersonal(sandbox,access,started);
            List<List<String>> base=new ArrayList<>(),m6=new ArrayList<>();
            long[] ft=new long[queries],pt=new long[queries];
            index.evidenceSearch(KnowledgeComparativeRetrieval.query(0),12);
            for(int q=0;q<queries;q++){
                check(access,started);
                String question=KnowledgeComparativeRetrieval.query(q);
                long before=SystemClock.elapsedRealtimeNanos();
                List<String> rows=new ArrayList<>();
                for(KnowledgeLocalIndex.Hit hit:index.evidenceSearch(question,12)){
                    int d=KnowledgeComparativeRetrieval.id(hit.relativePath);
                    if(!index.matchesIndexedEvidenceSource(hit.relativePath,hit.modifiedAtMillis,hit.sizeBytes,
                            KnowledgeComparativeRetrieval.document(d).getBytes(StandardCharsets.UTF_8)))
                        throw new IOException("Unverified fixture source");
                    rows.add(hit.relativePath);
                }
                ft[q]=(SystemClock.elapsedRealtimeNanos()-before)/1000L;
                before=SystemClock.elapsedRealtimeNanos();
                m6.add(KnowledgeComparativePersonalization.rank(model,question,rows,access));
                pt[q]=ft[q]+(SystemClock.elapsedRealtimeNanos()-before)/1000L;
                base.add(rows);
            }
            int[] ids=KnowledgeComparativeNeural.selection(base);
            check(access,started);
            KnowledgeComparativeNeural.Scores scores=scorer.score(ids);
            if(!access.getAsBoolean()||Thread.currentThread().isInterrupted())
                throw new InterruptedIOException("Neural benchmark cancelled");
            KnowledgeComparativeNeural.Ranked m5=KnowledgeComparativeNeural.rank(base,scores);
            long[] nt=m5.elapsedUs;
            for(int q=0;q<queries;q++)nt[q]+=ft[q];
            List<List<String>> a=new ArrayList<>(),b=new ArrayList<>(),c=new ArrayList<>();
            for(int q=0;q<queries;q++){a.add(top(base.get(q)));b.add(top(m6.get(q)));c.add(top(m5.rows.get(q)));}
            KnowledgeComparativeRetrieval.Metrics f=KnowledgeComparativeRetrieval.metrics(a,ft),
                    p=KnowledgeComparativeRetrieval.metrics(b,pt),n=KnowledgeComparativeRetrieval.metrics(c,nt);
            return new NeuralReport(f,p,n,KnowledgeComparativeRetrieval.paired(base,m6,f,p),
                    KnowledgeComparativeRetrieval.paired(base,m5.rows,f,n),scores,model,ids.length);
        }finally{remove(sandbox,sandbox.getCanonicalPath());}
    }

    private static KnowledgePersonalizationModel.Model trainPersonal(File sandbox,
            BooleanSupplier access,long started)throws Exception{
        KnowledgeComparativePersonalization.ensureDisjoint();
        final File vault=new File(sandbox,"training");
        if(!vault.mkdir())throw new IOException("Cannot create training vault");
        final int count=KnowledgeComparativePersonalization.GROUPS*KnowledgeComparativePersonalization.PER_GROUP;
        for(int g=0;g<KnowledgeComparativePersonalization.GROUPS;g++)
            for(int d=0;d<KnowledgeComparativePersonalization.PER_GROUP;d++){
                check(access,started);
                byte[] bytes=KnowledgeComparativePersonalization.document(g,d).getBytes(StandardCharsets.UTF_8);
                try(FileOutputStream out=new FileOutputStream(new File(vault,KnowledgeComparativePersonalization.path(g,d)))){
                    out.write(bytes);
                }
            }
        final KnowledgeLocalIndex index=new KnowledgeLocalIndex(new File(sandbox,"training.sqlite"));
        KnowledgeVaultScanner.Snapshot snapshot=KnowledgeVaultScanner.scan(vault,count+1,
                ()->!access.getAsBoolean()||Thread.currentThread().isInterrupted());
        if(snapshot.notes.size()!=count||snapshot.truncated||snapshot.unreadableDirectories!=0)
            throw new IOException("Incomplete training scan");
        KnowledgeLocalIndex.SyncResult sync=index.synchronize(vault,snapshot,
                ()->!access.getAsBoolean()||Thread.currentThread().isInterrupted());
        if(sync.indexed!=count||sync.unverified!=0||sync.oversized!=0)
            throw new IOException("Incomplete training index");
        final List<KnowledgePersonalizationModel.Example> labels=new ArrayList<>();
        for(int g=0;g<KnowledgeComparativePersonalization.GROUPS;g++){
            check(access,started);
            List<String> paths=new ArrayList<>();
            for(KnowledgeLocalIndex.Hit hit:index.evidenceSearch(KnowledgeComparativePersonalization.query(g),
                    KnowledgeComparativePersonalization.CANDIDATES)){
                // Verify actual indexed snapshot against the fixed bytes.
                int slot=-1;
                for(int d=0;d<KnowledgeComparativePersonalization.PER_GROUP;d++)
                    if(KnowledgeComparativePersonalization.path(g,d).equals(hit.relativePath))slot=d;
                if(slot<0||!index.matchesIndexedEvidenceSource(hit.relativePath,hit.modifiedAtMillis,
                        hit.sizeBytes,KnowledgeComparativePersonalization.document(g,slot).getBytes(StandardCharsets.UTF_8)))
                    throw new IOException("Unexpected training source");
                paths.add(hit.relativePath);
            }
            labels.addAll(KnowledgeComparativePersonalization.examples(g,paths));
        }
        final KnowledgePersonalizationModel.Split split=KnowledgePersonalizationModel.split(labels);
        if(split.train.size()!=16||split.validation.size()!=8)
            throw new IOException("Unexpected M6 train/validation partition");
        check(access,started);
        return KnowledgePersonalizationModel.train(split,access);
    }

    private static List<String> top(List<String> rows){
        return new ArrayList<>(rows.subList(0,Math.min(rows.size(),KnowledgeComparativeRetrieval.K)));
    }

    private static void remove(File file,String root)throws IOException{
        String path=file.getCanonicalPath();
        if(!path.equals(root)&&!path.startsWith(root+File.separator))
            throw new IOException("Fixture cleanup escaped sandbox");
        if(file.isDirectory()){
            File[] children=file.listFiles();
            if(children==null)throw new IOException("Cannot list fixture sandbox");
            for(File child:children)remove(child,root);
        }
        if(!file.delete()&&file.exists())throw new IOException("Cannot clean fixture sandbox");
    }
}
