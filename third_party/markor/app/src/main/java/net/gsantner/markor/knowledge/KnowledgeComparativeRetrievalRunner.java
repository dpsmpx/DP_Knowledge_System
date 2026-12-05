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
        final KnowledgeComparativeRetrieval.Metrics fts,semantic,hybrid;
        final int documents,queries;
        final long indexMs,embeddingMs;
        final String corpusSha256;
        Report(KnowledgeComparativeRetrieval.Metrics fts,
                KnowledgeComparativeRetrieval.Metrics semantic,
                KnowledgeComparativeRetrieval.Metrics hybrid,long indexMs,long embeddingMs)throws Exception{
            this.fts=fts;this.semantic=semantic;this.hybrid=hybrid;
            this.indexMs=indexMs;this.embeddingMs=embeddingMs;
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

            // One unmeasured warmup, then one execution per fixed question.
            check(access,started);
            index.evidenceSearch(KnowledgeComparativeRetrieval.query(0),KnowledgeComparativeRetrieval.LIMIT);
            float[] warm=KnowledgeEmbeddingVectors.normalize(embedder.embed(KnowledgeE5Text.Purpose.QUERY,
                    KnowledgeComparativeRetrieval.query(0)));
            if(warm.length!=dimensions)throw new IOException("Query dimension mismatch");
            index.semanticSearch(KEY,warm,KnowledgeComparativeRetrieval.LIMIT);
            final int queries=KnowledgeComparativeRetrieval.queries();
            List<List<String>> lexical=new ArrayList<>(),semantic=new ArrayList<>(),hybrid=new ArrayList<>();
            long[] ft=new long[queries],st=new long[queries],ht=new long[queries];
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
            }
            return new Report(KnowledgeComparativeRetrieval.metrics(lexical,ft),
                    KnowledgeComparativeRetrieval.metrics(semantic,st),
                    KnowledgeComparativeRetrieval.metrics(hybrid,ht),indexMs,embeddingMs);
        }finally{
            // The only created files are inside this fresh private cache child.
            remove(sandbox,sandbox.getCanonicalPath());
        }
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
