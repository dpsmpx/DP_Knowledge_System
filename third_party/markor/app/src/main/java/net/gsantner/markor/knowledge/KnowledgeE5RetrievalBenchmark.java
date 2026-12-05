/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Fixed synthetic bilingual retrieval probe. No files, network or model registry. */
final class KnowledgeE5RetrievalBenchmark {
    private static final String[] PASSAGES = {
            "The battery stores electrical energy in chemical form.",
            "Для выпечки хлеба тесто оставляют подниматься в тепле.",
            "A bicycle derailleur moves the chain between gears.",
            "При недостатке сна ухудшается концентрация внимания.",
            "A telescope collects light from distant stars.",
            "Снег образуется из кристаллов льда в облаках.",
            "A library catalogue records authors and book titles.",
            "Дождевые черви разрыхляют почву.",
            "A compass indicates the direction of magnetic north.",
            "Резервная копия позволяет восстановить потерянные файлы.",
            "A thermometer measures temperature.",
            "Для посадки дерева выкапывают яму."
    };
    private static final String[] QUERIES = {
            "Как аккумулятор сохраняет электричество?",
            "What happens to attention when a person sleeps too little?",
            "Как восстановить удалённые данные с помощью копии?",
            "Which bicycle component shifts the chain to another gear?"
    };
    private static final int[] GOLD = {0, 3, 9, 2};
    private static final long LIMIT_NANOS = 300_000_000_000L;

    interface Embedder {
        float[] embed(KnowledgeE5Text.Purpose purpose, String text) throws IOException;
    }

    static final class Report {
        final int queries, passages, samples;
        final double recall5, recall10, mrr10, precision5;
        final double passageP50Ms, passageP95Ms, queryP50Ms, queryP95Ms;
        final String corpusSha256;

        Report(int[] ranks, long[] passageTimes, long[] queryTimes) {
            queries = ranks.length;
            passages = passageTimes.length;
            samples = passages + queryTimes.length;
            int hit5 = 0, hit10 = 0;
            double reciprocal = 0;
            for (int rank : ranks) {
                if (rank <= 5) hit5++;
                if (rank <= 10) { hit10++; reciprocal += 1.0 / rank; }
            }
            recall5 = (double) hit5 / queries;
            recall10 = (double) hit10 / queries;
            mrr10 = reciprocal / queries;
            precision5 = (double) hit5 / (queries * 5);
            passageP50Ms = percentile(passageTimes, 0.50);
            passageP95Ms = percentile(passageTimes, 0.95);
            queryP50Ms = percentile(queryTimes, 0.50);
            queryP95Ms = percentile(queryTimes, 0.95);
            corpusSha256 = corpusSha256();
        }
    }

    private KnowledgeE5RetrievalBenchmark() { }

    static Report run(Embedder embedder, BooleanSupplier access) throws IOException {
        if (embedder == null) throw new IOException("Missing embedder");
        final long start = System.nanoTime();
        check(access, start);
        validate(embedder.embed(KnowledgeE5Text.Purpose.QUERY, "synthetic warm-up"));
        check(access, start);
        final float[][] passages = new float[PASSAGES.length][];
        final long[] passageTimes = new long[PASSAGES.length], queryTimes = new long[QUERIES.length];
        for (int i = 0; i < passages.length; i++) {
            check(access, start);
            long now = System.nanoTime();
            passages[i] = embedder.embed(KnowledgeE5Text.Purpose.PASSAGE, PASSAGES[i]);
            passageTimes[i] = Math.max(0, System.nanoTime() - now);
            validate(passages[i]);
            passages[i] = passages[i].clone();
            check(access, start);
        }
        final int[] ranks = new int[QUERIES.length];
        for (int i = 0; i < QUERIES.length; i++) {
            check(access, start);
            long now = System.nanoTime();
            final float[] query = embedder.embed(KnowledgeE5Text.Purpose.QUERY, QUERIES[i]);
            queryTimes[i] = Math.max(0, System.nanoTime() - now);
            ranks[i] = rank(query, passages, GOLD[i]);
            check(access, start);
        }
        return new Report(ranks, passageTimes, queryTimes);
    }

    private static void check(BooleanSupplier access, long started) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.getAsBoolean())
            throw new InterruptedIOException("Retrieval probe cancelled");
        if (System.nanoTime() - started >= LIMIT_NANOS) throw new IOException("Retrieval probe timed out");
    }

    private static double validate(float[] vector) throws IOException {
        if (vector == null || vector.length == 0 || vector.length > 65536)
            throw new IOException("Invalid vector dimensions");
        double norm = 0;
        for (float value : vector) {
            if (!Float.isFinite(value)) throw new IOException("Invalid vector value");
            norm += (double) value * value;
        }
        if (!(norm > 0) || !Double.isFinite(norm)) throw new IOException("Invalid vector norm");
        return Math.sqrt(norm);
    }

    static int rank(float[] query, float[][] passages, int gold) throws IOException {
        if (passages == null || gold < 0 || gold >= passages.length)
            throw new IOException("Invalid gold label");
        final double queryNorm = validate(query);
        final double[] scores = new double[passages.length];
        for (int i = 0; i < passages.length; i++) {
            final float[] candidate = passages[i];
            final double norm = validate(candidate);
            if (candidate.length != query.length) throw new IOException("Vector dimension mismatch");
            double dot = 0;
            for (int d = 0; d < query.length; d++) dot += (double) query[d] * candidate[d];
            scores[i] = dot / (norm * queryNorm);
        }
        int rank = 1;
        for (int i = 0; i < scores.length; i++) {
            if (scores[i] > scores[gold] || (scores[i] == scores[gold] && i < gold)) rank++;
        }
        return rank;
    }

    static double percentile(long[] samples, double quantile) {
        long[] ordered = samples.clone();
        Arrays.sort(ordered);
        return ordered[(int) Math.ceil(quantile * ordered.length) - 1] / 1_000_000.0;
    }

    static String corpusSha256() {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("dpks-e5-retrieval-v1\n".getBytes(StandardCharsets.UTF_8));
            for (String passage : PASSAGES) digest.update(("p:" + passage + "\n").getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < QUERIES.length; i++) digest.update(
                    ("q:" + GOLD[i] + ":" + QUERIES[i] + "\n").getBytes(StandardCharsets.UTF_8));
            final StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) {
                hex.append(Character.forDigit((b >>> 4) & 15, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
