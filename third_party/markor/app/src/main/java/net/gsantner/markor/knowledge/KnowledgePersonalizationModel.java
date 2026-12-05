/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** M6 v1: bounded binary excerpt relevance, no journal authority. */
final class KnowledgePersonalizationModel {
    static final int MAX_LABELS = 96, DIMENSIONS = 4;
    private static final int EPOCHS = 200;
    static final int MAX_CHECKPOINT_BYTES = 32_768;
    private static final int CHECKPOINT_MAGIC = 0x44504d36, CHECKPOINT_SCHEMA = 1;
    private KnowledgePersonalizationModel() { }

    static String normalize(String text) {
        return text.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static Set<String> terms(String text) {
        final Set<String> result = new HashSet<>();
        for (String token : normalize(text).split("[^\\p{L}\\p{N}]+"))
            if (!token.isEmpty()) result.add(token);
        return result;
    }

    /** Query coverage, candidate coverage, literal phrase, reciprocal lexical rank. */
    static double[] features(String query, String excerpt, int rank) {
        if (query == null || excerpt == null || query.length() > 1200 || excerpt.length() > 1200
                || rank < 1 || rank > 12) throw new IllegalArgumentException("Invalid feature input");
        final Set<String> q = terms(query), d = terms(excerpt);
        if (q.isEmpty() || d.isEmpty()) throw new IllegalArgumentException("Empty feature input");
        final int documentSize = d.size();
        d.retainAll(q);
        return new double[]{(double)d.size()/q.size(), (double)d.size()/documentSize,
                normalize(excerpt).contains(normalize(query)) ? 1 : 0, 1.0/rank};
    }

    static final class Example {
        final String queryId, sourceId, sourceDigest;
        private final double[] x;
        final boolean relevant;
        Example(String query, String source, String digest, double[] vector, boolean label) {
            if (query == null || query.isEmpty() || source == null || source.isEmpty()
                    || digest == null || digest.isEmpty() || vector == null || vector.length != DIMENSIONS)
                throw new IllegalArgumentException("Invalid label");
            for (double value : vector)
                if (!Double.isFinite(value) || value < 0 || value > 1)
                    throw new IllegalArgumentException("Invalid feature");
            queryId = query; sourceId = source; sourceDigest = digest;
            x = vector.clone(); relevant = label;
        }
    }

    /** A relabel replaces the same query/source; any edit invalidates the caller's model. */
    static void put(List<Example> labels, Example example) {
        for (int i = 0; i < labels.size(); i++) {
            final Example old = labels.get(i);
            if (old.queryId.equals(example.queryId) && old.sourceId.equals(example.sourceId)) {
                labels.remove(i); labels.add(example); return;
            }
        }
        if (labels.size() >= MAX_LABELS) throw new IllegalArgumentException("Label limit");
        labels.add(example);
    }

    static final class Split {
        final List<Example> train, validation;
        private Split(List<Example> train, List<Example> validation) {
            this.train = Collections.unmodifiableList(train);
            this.validation = Collections.unmodifiableList(validation);
        }
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i]; }
        return i;
    }

    /** Hold out every third connected component, in collection order.
     * Connected by question, source path identity OR identical source bytes.
     * No label-dependent split search, no row-level leakage. */
    static Split split(List<Example> input) throws IOException {
        if (input == null || input.size() < 12 || input.size() > MAX_LABELS)
            throw new IOException("Insufficient independent labels");
        final int[] parent = new int[input.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        for (int i = 0; i < parent.length; i++) {
            final Example a = input.get(i);
            if (a == null) throw new IOException("Invalid label");
            for (int k = 0; k < i; k++) {
                final Example b = input.get(k);
                if (a.queryId.equals(b.queryId) && a.sourceId.equals(b.sourceId))
                    throw new IOException("Duplicate labelled pair");
                if (a.queryId.equals(b.queryId) || a.sourceId.equals(b.sourceId)
                        || a.sourceDigest.equals(b.sourceDigest)) parent[root(parent,i)] = root(parent,k);
            }
        }
        final Map<Integer,List<Example>> groups = new LinkedHashMap<>();
        for (int i = 0; i < parent.length; i++)
            groups.computeIfAbsent(root(parent,i), key -> new ArrayList<>()).add(input.get(i));
        final List<Example> train = new ArrayList<>(), validation = new ArrayList<>();
        int group = 0;
        for (List<Example> examples : groups.values()) {
            if (++group % 3 == 0) validation.addAll(examples);
            else train.addAll(examples);
        }
        if (train.size() < 8 || validation.size() < 4 || positives(train) < 2
                || train.size()-positives(train) < 2 || positives(validation) < 1
                || validation.size()-positives(validation) < 1)
            throw new IOException("Insufficient independent labels or classes");
        return new Split(train, validation);
    }

    private static int positives(List<Example> examples) {
        int count = 0;
        for (Example row : examples) if (row.relevant) count++;
        return count;
    }

    static final class Model {
        private final double[] weights;
        final int trainCount, validationCount;
        final long trainMillis;
        private final Split split;
        private Model(double[] weights, Split split, long millis) {
            this.weights = weights.clone(); this.split = split;
            trainCount = split.train.size(); validationCount = split.validation.size();
            trainMillis = millis;
        }
        double score(Example row) { return scoreFeatures(row.x); }
        double scoreFeatures(double[] features) {
            if(features==null||features.length!=DIMENSIONS)
                throw new IllegalArgumentException("Invalid feature vector");
            for(double value:features)
                if(!Double.isFinite(value)||value<0||value>1)
                    throw new IllegalArgumentException("Invalid feature value");
            return sigmoid(linear(weights,features));
        }
    }

    /** Local checkpoint codec. Only hashes, numeric features, labels and model
     * weights; no raw queries, paths or excerpts. Authenticated by the store.
     * A restored model is tied to exactly the ordered dataset and fixed schema. */
    static final class Checkpoint {
        final List<Example> labels;
        final Model model;
        final String version;
        private Checkpoint(List<Example> labels, Model model, String version) {
            this.labels = Collections.unmodifiableList(new ArrayList<>(labels));
            this.model = model; this.version = version;
        }
    }

    private static boolean sha(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static void validateRows(List<Example> labels) throws IOException {
        if (labels == null || labels.size() > MAX_LABELS) throw new IOException("Invalid checkpoint count");
        final Set<String> pairs = new HashSet<>();
        for (Example row : labels) {
            if (row == null || !sha(row.queryId) || !sha(row.sourceId) || !sha(row.sourceDigest)
                    || !pairs.add(row.queryId + row.sourceId)) throw new IOException("Invalid checkpoint label");
        }
    }

    private static void writeRows(DataOutputStream out, List<Example> labels) throws IOException {
        validateRows(labels);
        out.writeInt(labels.size());
        for (Example row : labels) {
            out.writeUTF(row.queryId); out.writeUTF(row.sourceId); out.writeUTF(row.sourceDigest);
            for (double value : row.x) out.writeDouble(value);
            out.writeBoolean(row.relevant);
        }
    }

    private static byte[] rowDigest(List<Example> labels) throws Exception {
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) { writeRows(out, labels); }
        byte[] raw = buffer.toByteArray();
        try { return MessageDigest.getInstance("SHA-256").digest(raw); }
        finally { Arrays.fill(raw, (byte)0); }
    }

    private static boolean sameRows(List<Example> a, List<Example> b) throws Exception {
        return MessageDigest.isEqual(rowDigest(a), rowDigest(b));
    }

    static byte[] encodeCheckpoint(List<Example> labels, Model model) throws Exception {
        validateRows(labels);
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeInt(CHECKPOINT_MAGIC); out.writeInt(CHECKPOINT_SCHEMA);
            writeRows(out, labels);
            out.writeBoolean(model != null);
            if (model != null) {
                final Split expected = split(labels);
                if (!sameRows(expected.train, model.split.train)
                        || !sameRows(expected.validation, model.split.validation))
                    throw new IOException("Model does not match checkpoint labels");
                for (double weight : model.weights) out.writeDouble(weight);
                out.writeLong(model.trainMillis);
            }
        }
        byte[] bytes = buffer.toByteArray();
        if (bytes.length > MAX_CHECKPOINT_BYTES) throw new IOException("Checkpoint too large");
        return bytes;
    }

    static Checkpoint decodeCheckpoint(byte[] bytes) throws Exception {
        if (bytes == null || bytes.length < 13 || bytes.length > MAX_CHECKPOINT_BYTES)
            throw new IOException("Invalid checkpoint length");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != CHECKPOINT_MAGIC || in.readInt() != CHECKPOINT_SCHEMA)
                throw new IOException("Unsupported checkpoint schema");
            final int count = in.readInt();
            if (count < 0 || count > MAX_LABELS) throw new IOException("Invalid label count");
            final List<Example> labels = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                final String q = in.readUTF(), s = in.readUTF(), d = in.readUTF();
                final double[] vector = new double[DIMENSIONS];
                for (int k = 0; k < vector.length; k++) vector[k] = in.readDouble();
                int label = in.readUnsignedByte();
                if (label > 1) throw new IOException("Invalid label value");
                labels.add(new Example(q,s,d,vector,label == 1));
            }
            validateRows(labels);
            final int present = in.readUnsignedByte();
            if (present > 1) throw new IOException("Invalid model flag");
            Model model = null;
            if (present == 1) {
                final Split partition = split(labels);
                final double[] weights = new double[DIMENSIONS+1];
                for (int i = 0; i < weights.length; i++) {
                    weights[i] = in.readDouble();
                    if (!Double.isFinite(weights[i]) || Math.abs(weights[i]) > 100)
                        throw new IOException("Invalid model coefficient");
                }
                final long elapsed = in.readLong();
                if (elapsed < 0 || elapsed > 600_000L) throw new IOException("Invalid fit time");
                model = new Model(weights, partition, elapsed);
            }
            if (in.read() != -1) throw new IOException("Trailing checkpoint bytes");
            final StringBuilder version = new StringBuilder(64);
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
                version.append(Character.forDigit((b >>> 4) & 15,16));
                version.append(Character.forDigit(b & 15,16));
            }
            return new Checkpoint(labels,model,version.toString());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid checkpoint feature",invalid);
        }
    }

    private static void check(BooleanSupplier access) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.getAsBoolean())
            throw new InterruptedIOException("Training session closed");
    }

    private static double sigmoid(double value) {
        return 1.0 / (1.0 + Math.exp(-Math.max(-40, Math.min(40,value))));
    }
    private static double linear(double[] w, double[] x) {
        double z = w[0];
        for (int i = 0; i < DIMENSIONS; i++) z += w[i+1]*x[i];
        return z;
    }

    /** Deterministic full-batch class-balanced logistic regression, fixed L2 and step.
     * No inspection of held-out feature values/labels during gradient fitting. */
    static Model train(Split split, BooleanSupplier access) throws IOException {
        if (split == null) throw new IOException("Missing split");
        check(access);
        final long started = System.nanoTime();
        final double[] w = new double[DIMENSIONS+1];
        final int n = split.train.size(), p = positives(split.train);
        for (int epoch = 0; epoch < EPOCHS; epoch++) {
            check(access);
            final double[] g = new double[w.length];
            for (Example row : split.train) {
                final double scale = row.relevant ? n/(2.0*p) : n/(2.0*(n-p));
                final double error = scale*(sigmoid(linear(w,row.x))-(row.relevant?1:0));
                g[0] += error;
                for (int i = 0; i < DIMENSIONS; i++) g[i+1] += error*row.x[i];
            }
            for (int i = 0; i < w.length; i++) {
                w[i] -= .5*(g[i]/n+(i==0?0:.01*w[i]));
                if (!Double.isFinite(w[i])) throw new IOException("Non-finite model");
            }
        }
        check(access);
        return new Model(w, split, Math.max(0,(System.nanoTime()-started)/1_000_000L));
    }

    static final class Metrics {
        final double precision, recall, f1, balancedAccuracy;
        private Metrics(int tp, int fp, int tn, int fn) {
            precision = tp+fp == 0 ? 0 : (double)tp/(tp+fp);
            recall = (double)tp/(tp+fn);
            f1 = precision+recall == 0 ? 0 : 2*precision*recall/(precision+recall);
            balancedAccuracy = (recall+(double)tn/(tn+fp))/2;
        }
    }
    static final class Comparison {
        final Metrics baseline, trained;
        final boolean regressed;
        private Comparison(Metrics b, Metrics t) {
            baseline=b; trained=t;
            regressed=t.f1+1e-12<b.f1 || t.balancedAccuracy+1e-12<b.balancedAccuracy;
        }
    }

    static final class Ranked {
        final int index;
        final double score;
        private Ranked(int index,double score){this.index=index;this.score=score;}
    }

    /** Reorder the same verified lexical candidates, never expand their set.
     * Stable ties preserve input (lexical) order. Not a calibrated probability. */
    static List<Ranked> preview(Model model, List<double[]> features, BooleanSupplier access)
            throws IOException {
        if(model==null||features==null||features.isEmpty()||features.size()>12)
            throw new IOException("Invalid preview shortlist");
        final List<Ranked> result=new ArrayList<>();
        for(int i=0;i<features.size();i++){
            check(access);
            result.add(new Ranked(i,model.scoreFeatures(features.get(i))));
        }
        result.sort((a,b)->{
            int order=Double.compare(b.score,a.score);
            return order==0?Integer.compare(a.index,b.index):order;
        });
        check(access);
        return Collections.unmodifiableList(result);
    }

    /** Separate explicit evaluation; fixed query coverage >= .5 baseline. */
    static Comparison compare(Model model, BooleanSupplier access) throws IOException {
        if (model == null) throw new IOException("Missing model");
        final int[][] counts = new int[2][4];
        for (Example row : model.split.validation) {
            check(access);
            final boolean[] predictions = {row.x[0]>=.5,model.score(row)>=.5};
            for (int i = 0; i < 2; i++) {
                int slot = predictions[i] ? (row.relevant?0:1) : (row.relevant?3:2);
                counts[i][slot]++;
            }
        }
        check(access);
        return new Comparison(new Metrics(counts[0][0],counts[0][1],counts[0][2],counts[0][3]),
                new Metrics(counts[1][0],counts[1][1],counts[1][2],counts[1][3]));
    }
}
