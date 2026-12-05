/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Fixed, graded, bilingual top-K experiment. No production query, vault or setting. */
final class KnowledgeLocalRerankBenchmark {
    static final int REQUEST_FIXTURE = -1;
    private static final int K = 4, PAIRS = 16, MAGIC = 0x44505231, RANK_MAGIC = 0x44505232;
    private static final String[] QUERIES = {
        "How can I restore deleted files from a backup?",
        "Как переключатель велосипеда перемещает цепь?",
        "What happens to attention when sleep is insufficient?",
        "Для чего нужен компас?"
    };
    private static final String[][] DOCUMENTS = {
        {"Deleted files and backup folders can take up storage space.",
         "Restore a missing file by copying its earlier saved version from a backup.",
         "An editor can delete words inside a document.",
         "A versioned backup preserves past copies for recovery."},
        {"Велосипедная цепь нуждается в смазке.",
         "Переключатель перемещает цепь между звёздами при смене передачи.",
         "Переключатель света велосипеда включает фонарь.",
         "Задний переключатель направляет цепь на выбранную звезду кассеты."},
        {"People can change attention settings on a phone.",
         "При недостатке сна ухудшается концентрация внимания.",
         "Sleep duration varies across people.",
         "Sleep deprivation can reduce the ability to concentrate."},
        {"Компас продаётся в магазине туристического снаряжения.",
         "A compass indicates the direction of magnetic north.",
         "Термометр измеряет температуру.",
         "Компас помогает определить стороны света при навигации."}
    };
    // Two relevant candidates per query, graded 2 (direct) or 1 (supporting).
    private static final int[][] GOLD = {{0,2,0,1},{0,2,0,1},{0,2,0,2},{0,1,0,2}};
    private KnowledgeLocalRerankBenchmark() { }

    static boolean approved(KnowledgeModelFiles.Entry entry) {
        return entry != null && entry.role == KnowledgeModelPolicy.Role.RERANKING
                && entry.format == KnowledgeModelFiles.Format.GGUF && approved(entry.sha256, entry.bytes);
    }

    static boolean approved(String sha, long bytes) {
        if (sha == null || bytes < 16 || bytes > KnowledgeLocalGenerationContract.MAX_WEIGHT_BYTES)
            return false;
        final KnowledgeModelCatalog.Artifact model =
                KnowledgeModelCatalog.findInstalled(KnowledgeModelPolicy.Role.RERANKING, sha);
        return model != null && ("qwen3-reranker-0.6b-q4_k_m.gguf".equals(model.filename)
                || "qwen3-reranker-0.6b-q8_0.gguf".equals(model.filename));
    }

    /** Fixed official Qwen-style pair framing; no caller-supplied strings. */
    static byte[][] prompts() {
        final byte[][] result = new byte[PAIRS][];
        int i = 0;
        for (int q = 0; q < QUERIES.length; q++) {
            for (String document : DOCUMENTS[q]) {
                result[i++] = pairPrompt(QUERIES[q], document);
            }
        }
        return result;
    }

    static byte[] pairPrompt(String query,String document) {
        final String prompt = "<|im_start|>system\nJudge whether the Document meets the requirements based on the Query and the Instruct provided. Note that the answer can only be \"yes\" or \"no\".<|im_end|>\n<|im_start|>user\n"
                + "<Instruct>: Given a web search query, retrieve relevant passages that answer the query"
                + "\n<Query>: " + query + "\n<Document>: " + document
                + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        return prompt.getBytes(StandardCharsets.UTF_8);
    }

    static final class Metrics {
        final double ndcg3, recall2, mrr4, top1;
        private Metrics(double ndcg, double recall, double mrr, double top) {
            ndcg3 = ndcg; recall2 = recall; mrr4 = mrr; top1 = top;
        }
    }

    static final class Report {
        final int queries = QUERIES.length, pairs = PAIRS;
        final Metrics baseline, reranked;
        final long loadMillis, p50Millis, p95Millis;
        final String corpusSha256;
        final boolean regressed;
        final String scoreKind;
        private final double[][] scores;
        private final long[] pairTimes;

        private Report(Metrics base, Metrics ranked, long load, long[] times, boolean rankHead, double[][] values) {
            scores = new double[values.length][];
            for (int q = 0; q < values.length; q++) scores[q] = values[q].clone();
            pairTimes = times.clone();
            scoreKind = rankHead ? "qwen3-rank-pooling-p-yes" : "causal-yes-minus-no-logit";
            baseline = base; reranked = ranked; loadMillis = load;
            final long[] sorted = times.clone();
            Arrays.sort(sorted);
            p50Millis = sorted[(int)Math.ceil(sorted.length * .50) - 1];
            p95Millis = sorted[(int)Math.ceil(sorted.length * .95) - 1];
            corpusSha256 = corpusSha256();
            regressed = ranked.ndcg3 + 1e-12 < base.ndcg3 || ranked.recall2 < base.recall2
                    || ranked.mrr4 + 1e-12 < base.mrr4 || ranked.top1 < base.top1;
        }
        /** Copyable synthetic parity evidence, locale-independent and roundtrip exact. */
        String parityEvidence(String weightSha) {
            if (weightSha == null || !weightSha.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid weight identity");
            StringBuilder out = new StringBuilder(2048);
            out.append("DPKS-M5-PARITY-V1\n")
                    .append("model_sha256=").append(weightSha).append('\n')
                    .append("corpus_sha256=").append(corpusSha256).append('\n')
                    .append("score_kind=").append(scoreKind).append('\n')
                    .append("load_ms=").append(loadMillis).append('\n')
                    .append("query,document,prompt_sha256,grade,score,ms\n");
            byte[][] fixed = prompts();
            for (int q = 0; q < QUERIES.length; q++) for (int d = 0; d < K; d++) {
                out.append(q).append(',').append(d).append(',').append(sha256(fixed[q*K+d]))
                        .append(',').append(GOLD[q][d]).append(',').append(Double.toString(scores[q][d]))
                        .append(',').append(pairTimes[q*K+d]).append('\n');
            }
            return out.toString();
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            StringBuilder out = new StringBuilder(64);
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
                out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Report decode(byte[] frame) throws IOException {
        if (frame == null || frame.length != 16 + PAIRS * 16)
            throw new IOException("Invalid reranker frame size");
        final ByteBuffer in = ByteBuffer.wrap(frame);
        final int magic = in.getInt();
        if ((magic != MAGIC && magic != RANK_MAGIC) || in.getInt() != PAIRS)
            throw new IOException("Invalid reranker frame identity");
        final long load = in.getLong();
        if (load < 0 || load > KnowledgeLocalGenerationContract.WATCHDOG_MS)
            throw new IOException("Invalid model load time");
        final long[] times = new long[PAIRS];
        final double[][] scores = new double[QUERIES.length][K];
        long total = load;
        for (int i = 0; i < PAIRS; i++) {
            final double score = in.getDouble();
            final long elapsed = in.getLong();
            if (!Double.isFinite(score) || (magic == RANK_MAGIC && (score < 0 || score > 1)) || elapsed < 0
                    || elapsed > KnowledgeLocalGenerationContract.WATCHDOG_MS - total)
                throw new IOException("Invalid reranker score or timing");
            total += elapsed;
            scores[i / K][i % K] = score;
            times[i] = elapsed;
        }
        final int[][] baseline = lexicalOrder();
        final int[][] reranked = new int[QUERIES.length][];
        for (int q = 0; q < QUERIES.length; q++) {
            // Stable tie order = baseline order; tied model scores cannot invent improvement.
            reranked[q] = order(scores[q], baseline[q]);
        }
        return new Report(metrics(baseline, GOLD), metrics(reranked, GOLD), load, times, magic == RANK_MAGIC, scores);
    }

    private static Set<String> terms(String text) {
        final Set<String> words = new HashSet<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
            if (word.length() > 2) words.add(word);
        return words;
    }

    private static int[][] lexicalOrder() {
        final int[][] result = new int[QUERIES.length][];
        for (int q = 0; q < QUERIES.length; q++) {
            final Set<String> query = terms(QUERIES[q]);
            final double[] overlap = new double[K];
            for (int d = 0; d < K; d++) {
                final Set<String> words = terms(DOCUMENTS[q][d]);
                words.retainAll(query);
                overlap[d] = words.size();
            }
            result[q] = order(overlap, new int[]{0,1,2,3});
        }
        return result;
    }

    static int[] order(final double[] scores, final int[] baseline) {
        if (scores == null || baseline == null || scores.length != K || baseline.length != K)
            throw new IllegalArgumentException("Invalid bounded shortlist");
        final Integer[] indices = new Integer[K];
        final boolean[] seen = new boolean[K];
        for (int i = 0; i < K; i++) {
            int id = baseline[i];
            if (id < 0 || id >= K || seen[id] || !Double.isFinite(scores[id]))
                throw new IllegalArgumentException("Invalid score or baseline");
            seen[id] = true; indices[i] = id;
        }
        Arrays.sort(indices, Comparator.comparingDouble((Integer id) -> scores[id]).reversed());
        final int[] result = new int[K];
        for (int i = 0; i < K; i++) result[i] = indices[i];
        return result;
    }

    private static double gain(int grade, int zeroRank) {
        return (Math.pow(2, grade) - 1) / (Math.log(zeroRank + 2.0) / Math.log(2));
    }

    static Metrics metrics(int[][] orders, int[][] grades) {
        if (orders == null || grades == null || orders.length != grades.length || orders.length == 0)
            throw new IllegalArgumentException("Missing ranking or labels");
        double ndcg = 0, recall = 0, mrr = 0, top = 0;
        for (int q = 0; q < orders.length; q++) {
            if (orders[q].length != K || grades[q].length != K)
                throw new IllegalArgumentException("Invalid candidate count");
            final boolean[] seen = new boolean[K];
            final int[] ideal = grades[q].clone();
            int relevant = 0;
            for (int grade : ideal) {
                if (grade < 0 || grade > 2) throw new IllegalArgumentException("Invalid gold grade");
                if (grade > 0) relevant++;
            }
            if (relevant == 0) throw new IllegalArgumentException("No relevant gold");
            Arrays.sort(ideal);
            double dcg = 0, idcg = 0, rr = 0;
            int retrieved = 0;
            for (int pos = 0; pos < K; pos++) {
                final int id = orders[q][pos];
                if (id < 0 || id >= K || seen[id]) throw new IllegalArgumentException("Invalid permutation");
                seen[id] = true;
                final int grade = grades[q][id];
                if (pos < 3) { dcg += gain(grade, pos); idcg += gain(ideal[K-1-pos], pos); }
                if (grade > 0) {
                    if (pos == 0) top++;
                    if (pos < 2) retrieved++;
                    if (rr == 0) rr = 1.0 / (pos + 1);
                }
            }
            ndcg += dcg / idcg;
            recall += (double)retrieved / relevant;
            mrr += rr;
        }
        return new Metrics(ndcg / orders.length, recall / orders.length, mrr / orders.length, top / orders.length);
    }

    static String corpusSha256() {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("dpks-rerank-graded-v1\n".getBytes(StandardCharsets.UTF_8));
            final byte[][] data = prompts();
            for (int i = 0; i < PAIRS; i++) {
                digest.update(ByteBuffer.allocate(8).putInt(data[i].length).putInt(GOLD[i/K][i%K]).array());
                digest.update(data[i]);
            }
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
