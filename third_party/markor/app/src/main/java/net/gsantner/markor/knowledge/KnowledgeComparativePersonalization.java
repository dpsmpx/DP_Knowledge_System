/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Disjoint synthetic training fixture; uses the actual M6 feature and fit
 * contract. Test-corpus gold is never supplied to training or ranking. */
final class KnowledgeComparativePersonalization {
    static final int CANDIDATES=12, GROUPS=6, PER_GROUP=4;
    private static final String[] QUERIES={
        "orchid humidity","глина обжиг","guitar tuning",
        "керамика глазурь","solar eclipse","металл коррозия"
    };
    private static final String[][] DOCS={
        {"# Orchid humidity\nThe museum catalogue lists a painting named Orchid Humidity.",
         "# Orchid humidity\nMaintain moderate humidity around an orchid with airflow to prevent rot.",
         "# Orchid humidity\nA shop printed the words orchid and humidity on a sign.",
         "# Orchid care\nA humidity tray can raise local humidity around an orchid."},
        {"# Глина обжиг\nСлова глина и обжиг напечатаны на табличке выставки.",
         "# Глина обжиг\nГлина твердеет при обжиге; режим обжига зависит от состава массы.",
         "# Глина обжиг\nВ каталоге выставки глина и обжиг указаны в названии раздела.",
         "# Подготовка\nПеред обжигом глина должна высохнуть, чтобы уменьшить риск трещин."},
        {"# Guitar tuning\nA poster advertises a concert called Guitar Tuning.",
         "# Guitar tuning\nAdjust each string until its pitch matches the chosen guitar tuning.",
         "# Guitar tuning\nThe phrase guitar tuning is printed on an empty notebook cover.",
         "# Strings\nUse a tuner for guitar tuning and check each open string."},
        {"# Керамика глазурь\nКерамика и глазурь указаны в рекламном заголовке.",
         "# Керамика глазурь\nГлазурь покрывает керамику и образует стекловидный слой при нагреве.",
         "# Керамика глазурь\nКерамика и глазурь — название страницы магазина.",
         "# Покрытие\nГлазурь наносится на керамику перед соответствующим нагревом."},
        {"# Solar eclipse\nAn album named Solar Eclipse has a blue cover.",
         "# Solar eclipse\nA solar eclipse occurs when the Moon obscures the Sun from Earth.",
         "# Solar eclipse\nThe words solar eclipse are printed on a ticket.",
         "# Alignment\nDuring a solar eclipse the Moon passes between Earth and the Sun."},
        {"# Металл коррозия\nМеталл и коррозия — название фотографии.",
         "# Металл коррозия\nКоррозия разрушает металл при химическом или электрохимическом взаимодействии со средой.",
         "# Металл коррозия\nСлова металл и коррозия стоят в оглавлении каталога.",
         "# Защита\nКоррозия замедляется, если металл защищён подходящим покрытием."}
    };
    private KnowledgeComparativePersonalization(){}

    static String query(int group){return QUERIES[group];}
    static String document(int group,int slot){return DOCS[group][slot];}
    static String path(int group,int slot){
        return String.format(Locale.ROOT,"training-%02d-%02d.md",group,slot);
    }
    static boolean relevant(int slot){return slot==1||slot==3;}

    static void ensureDisjoint() throws IOException{
        final Set<String> queries=new HashSet<>(), docs=new HashSet<>();
        for(int q=0;q<KnowledgeComparativeRetrieval.queries();q++)
            queries.add(KnowledgePersonalizationModel.normalize(KnowledgeComparativeRetrieval.query(q)));
        for(int d=0;d<KnowledgeComparativeRetrieval.documents();d++)
            docs.add(KnowledgePersonalizationModel.normalize(KnowledgeComparativeRetrieval.document(d)));
        for(int g=0;g<GROUPS;g++){
            if(!queries.add(KnowledgePersonalizationModel.normalize(query(g))))
                throw new IOException("Overlapping training query");
            for(int d=0;d<PER_GROUP;d++)
                if(!docs.add(KnowledgePersonalizationModel.normalize(document(g,d))))
                    throw new IOException("Overlapping training document");
        }
    }

    static String sha(String text)throws Exception{
        return hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }
    private static String hex(byte[] bytes){
        StringBuilder out=new StringBuilder(64);
        for(byte b:bytes)out.append(Character.forDigit((b>>>4)&15,16))
                .append(Character.forDigit(b&15,16));
        return out.toString();
    }

    static String corpusSha256()throws Exception{
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(buffer)){
            out.writeUTF("dpks-comparative-m6-training-v1");
            out.writeInt(GROUPS);out.writeInt(PER_GROUP);out.writeInt(CANDIDATES);
            for(int g=0;g<GROUPS;g++){
                out.writeUTF(query(g));
                for(int d=0;d<PER_GROUP;d++){
                    out.writeUTF(path(g,d));out.writeUTF(document(g,d));out.writeBoolean(relevant(d));
                }
            }
        }
        return hex(MessageDigest.getInstance("SHA-256").digest(buffer.toByteArray()));
    }

    /** Actual FTS order is supplied by the isolated runner; enforce all four
     * known candidates once, not an oracle-selected subset. */
    static List<KnowledgePersonalizationModel.Example> examples(int group,List<String> ordered)
            throws Exception{
        if(group<0||group>=GROUPS||ordered==null||ordered.size()!=PER_GROUP)
            throw new IOException("Incomplete training shortlist");
        List<KnowledgePersonalizationModel.Example> result=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        final String question=query(group), qid=sha(KnowledgePersonalizationModel.normalize(question));
        for(int rank=0;rank<ordered.size();rank++){
            String candidate=ordered.get(rank);
            int slot=-1;
            for(int d=0;d<PER_GROUP;d++)if(path(group,d).equals(candidate))slot=d;
            if(slot<0||!seen.add(candidate))throw new IOException("Unexpected training candidate");
            String source=document(group,slot);
            result.add(new KnowledgePersonalizationModel.Example(qid,sha(candidate),sha(source),
                    KnowledgePersonalizationModel.features(question,
                            KnowledgeLlmEvidence.excerpt(source,question),rank+1),relevant(slot)));
        }
        return result;
    }

    static List<String> rank(KnowledgePersonalizationModel.Model model,String question,
            List<String> candidates,BooleanSupplier access)throws Exception{
        if(model==null||candidates==null||candidates.size()>CANDIDATES||access==null
                ||!access.getAsBoolean()||Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Invalid or cancelled M6 shortlist");
        if(candidates.isEmpty())return Collections.emptyList();
        List<double[]> features=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(int i=0;i<candidates.size();i++){
            if(!access.getAsBoolean()||Thread.currentThread().isInterrupted())
                throw new InterruptedIOException("M6 preview cancelled");
            String path=candidates.get(i);
            if(!seen.add(path))throw new IOException("Duplicate M6 candidate");
            String excerpt=KnowledgeLlmEvidence.excerpt(
                    KnowledgeComparativeRetrieval.document(KnowledgeComparativeRetrieval.id(path)),question);
            features.add(KnowledgePersonalizationModel.features(question,excerpt,i+1));
        }
        List<String> ranked=new ArrayList<>();
        for(KnowledgePersonalizationModel.Ranked item:
                KnowledgePersonalizationModel.preview(model,features,access))
            ranked.add(candidates.get(item.index));
        if(ranked.size()!=candidates.size()||!new HashSet<>(ranked).equals(seen))
            throw new IOException("M6 changed candidate set");
        return ranked;
    }
}
