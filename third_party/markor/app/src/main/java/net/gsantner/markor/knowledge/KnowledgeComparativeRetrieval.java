/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Versioned, fixed synthetic corpus and shared ranked-list metric contract. */
final class KnowledgeComparativeRetrieval {
    static final int K=5, LIMIT=24;
    private static final String[] DOCUMENTS={
        "# Backup and restore\nRestore a deleted file from a verified backup copy.",
        "# File recovery\nVersioned backups preserve older files for recovery after accidental deletion.",
        "# Backup space\nOld backup folders occupy disk space; check their size before deletion.",
        "# File editor\nDelete a selected line in a text editor.",
        "# Переключатель велосипеда\nЗадний переключатель перемещает цепь между звёздами кассеты.",
        "# Смена передач\nПри смене передачи цепь переходит на соседнюю звезду.",
        "# Обслуживание цепи\nЦепь велосипеда необходимо очистить и смазать.",
        "# Переключатель света\nПереключатель включает велосипедный фонарь.",
        "# Sleep and attention\nInsufficient sleep reduces sustained attention and concentration.",
        "# Отдых\nПри недосыпании становится труднее концентрироваться на задаче.",
        "# Phone attention\nAttention notifications can be disabled in phone settings.",
        "# Sleep schedule\nThe sleep diary records bedtime and wake time.",
        "# Compass navigation\nA compass indicates magnetic north and helps determine direction.",
        "# Ориентирование\nПо компасу определяют стороны света и направление движения.",
        "# Compass shop\nA compass is sold in the outdoor equipment shop.",
        "# Thermometer\nA thermometer measures temperature, not direction.",
        "# Аккумулятор\nАккумулятор хранит энергию в химической форме и отдаёт её как электричество.",
        "# Energy storage\nA rechargeable battery converts chemical energy to electrical energy.",
        "# Battery label\nThe battery label displays its serial number and capacity.",
        "# Электричество\nЭлектричество используется для освещения помещения.",
        "# Bread dough\nYeast dough rises in a warm place before baking bread.",
        "# Выпечка хлеба\nТесто оставляют в тепле, чтобы оно поднялось перед выпеканием.",
        "# Bread shop\nThe shop sells freshly baked bread at the counter.",
        "# Тепло\nТёплый воздух поднимается вверх в комнате."
    };
    private static final String[] QUERIES={
        "How to restore a deleted file from backup?",
        "Как вернуть случайно удалённые файлы из копии?",
        "Как переключатель велосипеда перемещает цепь?",
        "Which part moves the bicycle chain to another gear?",
        "What happens to attention when sleep is insufficient?",
        "Почему после недосыпания трудно сосредоточиться?",
        "What is a compass used for?",
        "Как определить стороны света при навигации?",
        "Как аккумулятор хранит энергию?",
        "How does a battery store electricity?",
        "Почему тесто для хлеба поднимается в тепле?",
        "How is bread dough prepared before baking?",
        "What is the exact orbital period of Neptune?",
        "Какова температура плавления титана?"
    };
    // Two relevant sources for every answerable query; last two have no gold.
    // Relevance is to the question, not a judgment of source truth.
    private static final int[][] POSITIVE={
        {0,1},{0,1},{4,5},{4,5},{8,9},{8,9},{12,13},{12,13},
        {16,17},{16,17},{20,21},{20,21},{},{}
    };
    private KnowledgeComparativeRetrieval(){}

    static int documents(){return DOCUMENTS.length;}
    static int queries(){return QUERIES.length;}
    static String document(int i){return DOCUMENTS[i];}
    static String query(int i){return QUERIES[i];}
    static String path(int i){return String.format(Locale.ROOT,"fixture-%02d.md",i);}
    static int grade(int q,int d){
        for(int i=0;i<POSITIVE[q].length;i++)if(POSITIVE[q][i]==d)return 2-i;
        return 0;
    }

    static int id(String path)throws IOException{
        for(int i=0;i<documents();i++)if(path(i).equals(path))return i;
        throw new IOException("Unexpected fixture path");
    }

    static final class Metrics {
        final double recall5,precision5,mrr5,ndcg5;
        final int answerable,noGold,noGoldWithHits;
        final long p50us,p95us;
        private Metrics(double recall,double precision,double mrr,double ndcg,
                int positive,int negative,int falseReturns,long[] times){
            recall5=recall;precision5=precision;mrr5=mrr;ndcg5=ndcg;
            answerable=positive;noGold=negative;noGoldWithHits=falseReturns;
            long[] sorted=times.clone();Arrays.sort(sorted);
            p50us=sorted[(int)Math.ceil(sorted.length*.50)-1];
            p95us=sorted[(int)Math.ceil(sorted.length*.95)-1];
        }
    }

    private static double gain(int grade,int pos){
        return (Math.pow(2,grade)-1)/(Math.log(pos+2.0)/Math.log(2));
    }

    /** Fixed denominator P@5, no-gold queries reported separately. */
    static Metrics metrics(List<List<String>> rankings,long[] times)throws IOException{
        if(rankings==null||times==null||rankings.size()!=queries()||times.length!=queries())
            throw new IOException("Incomplete benchmark");
        double recall=0,precision=0,mrr=0,ndcg=0;
        int positive=0,negative=0,falseReturns=0;
        for(int q=0;q<queries();q++){
            List<String> rows=rankings.get(q);
            if(rows==null||rows.size()>K||times[q]<0)throw new IOException("Invalid ranked list");
            Set<String> seen=new HashSet<>();
            int hits=0;double rr=0,dcg=0;
            for(int i=0;i<rows.size();i++){
                String key=rows.get(i);
                if(!seen.add(key))throw new IOException("Duplicate ranked candidate");
                int grade=grade(q,id(key));
                if(grade>0){hits++;if(rr==0)rr=1.0/(i+1);}
                dcg+=gain(grade,i);
            }
            if(POSITIVE[q].length==0){negative++;if(!rows.isEmpty())falseReturns++;continue;}
            positive++;
            double ideal=0;
            for(int i=0;i<POSITIVE[q].length&&i<K;i++)ideal+=gain(2-i,i);
            recall+=(double)hits/POSITIVE[q].length;
            precision+=(double)hits/K;
            mrr+=rr;ndcg+=dcg/ideal;
        }
        if(positive==0)throw new IOException("No answerable cases");
        return new Metrics(recall/positive,precision/positive,mrr/positive,ndcg/positive,
                positive,negative,falseReturns,times);
    }

    static final class Paired {
        final int wins,ties,losses;
        final double candidateRecall;
        final boolean regressed;
        private Paired(int wins,int ties,int losses,double ceiling,boolean regressed){
            this.wins=wins;this.ties=ties;this.losses=losses;
            candidateRecall=ceiling;this.regressed=regressed;
        }
    }

    private static double ndcg(int q,List<String> rows)throws IOException{
        double dcg=0,ideal=0;
        for(int i=0;i<rows.size()&&i<K;i++)dcg+=gain(grade(q,id(rows.get(i))),i);
        for(int i=0;i<POSITIVE[q].length&&i<K;i++)ideal+=gain(2-i,i);
        return ideal==0?0:dcg/ideal;
    }

    /** Pair the exact same candidate set; no-gold returns cannot change. */
    static Paired paired(List<List<String>> baseline,List<List<String>> ranked,
            Metrics base,Metrics model)throws IOException{
        if(baseline.size()!=queries()||ranked.size()!=queries()||base==null||model==null)
            throw new IOException("Incomplete paired ranking");
        int wins=0,ties=0,losses=0,positive=0;
        double ceiling=0;
        for(int q=0;q<queries();q++){
            List<String> before=baseline.get(q),after=ranked.get(q);
            Set<String> set=new HashSet<>(before);
            if(before.size()>KnowledgeComparativePersonalization.CANDIDATES
                    ||before.size()!=set.size()||after.size()!=before.size()
                    ||!set.equals(new HashSet<>(after)))throw new IOException("Changed candidate set");
            int hits=0;
            for(String key:before)if(grade(q,id(key))>0)hits++;
            if(POSITIVE[q].length==0)continue;
            positive++;ceiling+=(double)hits/POSITIVE[q].length;
            double delta=ndcg(q,after)-ndcg(q,before);
            if(delta>1e-12)wins++;else if(delta< -1e-12)losses++;else ties++;
        }
        if(positive==0)throw new IOException("No paired answerable queries");
        boolean regression=model.recall5+1e-12<base.recall5
                ||model.precision5+1e-12<base.precision5
                ||model.mrr5+1e-12<base.mrr5||model.ndcg5+1e-12<base.ndcg5;
        return new Paired(wins,ties,losses,ceiling/positive,regression);
    }

    static String corpusSha256()throws Exception{
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(buffer)){
            out.writeUTF("dpks-comparative-retrieval-v1");
            out.writeInt(K);out.writeInt(LIMIT);
            out.writeInt(documents());
            for(int d=0;d<documents();d++){out.writeUTF(path(d));out.writeUTF(document(d));}
            out.writeInt(queries());
            for(int q=0;q<queries();q++){
                out.writeUTF(query(q));
                for(int d=0;d<documents();d++)out.writeByte(grade(q,d));
            }
        }
        StringBuilder hex=new StringBuilder(64);
        for(byte b:MessageDigest.getInstance("SHA-256").digest(buffer.toByteArray()))
            hex.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        return hex.toString();
    }

    static List<String> ideal(int q){
        List<String> result=new ArrayList<>();
        for(int d:POSITIVE[q])result.add(path(d));
        return result;
    }
}
