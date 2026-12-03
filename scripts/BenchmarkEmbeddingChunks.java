/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import com.sun.management.ThreadMXBean;

/** Opt-in desktop JVM benchmark; allocation totals are not peak heap or Android RSS. */
public final class BenchmarkEmbeddingChunks {
    private static volatile Object sink;
    private static final int WARMUP = 5, SAMPLES = 9;

    private static void verify(final String text) {
        final List<KnowledgeEmbeddingChunksV2Reference.Chunk> old =
                KnowledgeEmbeddingChunksV2Reference.fromNote(text);
        final List<KnowledgeEmbeddingChunks.Chunk> now = KnowledgeEmbeddingChunks.fromNote(text);
        if (old.size() != now.size() || KnowledgeEmbeddingChunksV2Reference.coverageTruncated(text, old)
                != KnowledgeEmbeddingChunks.coverageTruncated(text, now)) {
            throw new AssertionError("Segmentation parity failed");
        }
        for (int i = 0; i < old.size(); i++) {
            if (old.get(i).start != now.get(i).start || !old.get(i).text.equals(now.get(i).text)) {
                throw new AssertionError("Chunk parity failed at " + i);
            }
        }
    }

    private static void run(final String text, final boolean legacy) {
        if (legacy) sink = KnowledgeEmbeddingChunksV2Reference.fromNote(text);
        else sink = KnowledgeEmbeddingChunks.fromNote(text);
    }

    private static long median(final long[] samples) {
        Arrays.sort(samples);
        return samples[samples.length / 2];
    }

    private static void benchmark(final ThreadMXBean bean, final String name, final String text) {
        verify(text);
        for (int i = 0; i < WARMUP; i++) {
            run(text, true);
            run(text, false);
        }
        final long[][] nanos = new long[2][SAMPLES], bytes = new long[2][SAMPLES];
        final long tid = Thread.currentThread().getId();
        for (int i = 0; i < SAMPLES; i++) {
            for (int j = 0; j < 2; j++) {
                final int variant = (i + j) % 2;
                final long before = bean.getThreadAllocatedBytes(tid);
                final long start = System.nanoTime();
                run(text, variant == 0);
                nanos[variant][i] = System.nanoTime() - start;
                bytes[variant][i] = bean.getThreadAllocatedBytes(tid) - before;
            }
        }
        System.out.printf(java.util.Locale.ROOT,
                "%s chars=%d old_ms=%.4f new_ms=%.4f old_alloc_bytes=%d new_alloc_bytes=%d parity=PASS%n",
                name, text.length(), median(nanos[0]) / 1e6, median(nanos[1]) / 1e6,
                median(bytes[0]), median(bytes[1]));
    }

    public static void main(final String[] args) {
        final java.lang.management.ThreadMXBean base = ManagementFactory.getThreadMXBean();
        if (!(base instanceof ThreadMXBean)) throw new IllegalStateException("Allocation counters unavailable");
        final ThreadMXBean bean = (ThreadMXBean) base;
        if (!bean.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Allocation counters unavailable");
        bean.setThreadAllocatedMemoryEnabled(true);
        System.out.println("java=" + System.getProperty("java.version") + " warmup=" + WARMUP + " samples=" + SAMPLES);
        benchmark(bean, "small", "# Heading\nParagraph with synthetic text.\n\n".repeat(50));
        benchmark(bean, "dense_lines", "x\n".repeat(1_000_000));
        benchmark(bean, "mixed_markdown", "# Heading\r\ntext 😀\r\n\r\n```\r\ncode\r\n```\r\n".repeat(40_000));
        benchmark(bean, "long_whitespace_prefix", " ".repeat(1_900_000) + "x");
        benchmark(bean, "single_line", "x".repeat(2_000_000));
    }
}
