/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.util.Locale;

/** Four fixed public examples: diagnostic wall times, never an ML quality score. */
final class KnowledgeE5RuntimeTimings {
    private KnowledgeE5RuntimeTimings() { }

    /** Client-side monotonic wall times; inference includes Binder IPC and native CPU. */
    static String fourSampleRows(final long[] tokenizationNanos,
                                 final long[] inferenceNanos) {
        if (tokenizationNanos == null || inferenceNanos == null
                || tokenizationNanos.length != KnowledgeE5GoldenQa.NAMES.length
                || inferenceNanos.length != KnowledgeE5GoldenQa.NAMES.length) {
            throw new IllegalArgumentException("Invalid E5 four-sample timing lengths");
        }
        final StringBuilder rows = new StringBuilder(256);
        for (int i = 0; i < KnowledgeE5GoldenQa.NAMES.length; i++) {
            if (tokenizationNanos[i] < 0 || inferenceNanos[i] < 0) {
                throw new IllegalArgumentException("Invalid E5 timing interval");
            }
            if (i > 0) rows.append('\n');
            rows.append(KnowledgeE5GoldenQa.NAMES[i]).append(": ")
                    .append(String.format(Locale.ROOT, "%.1f / %.1f ms",
                            tokenizationNanos[i] / 1_000_000.0,
                            inferenceNanos[i] / 1_000_000.0));
        }
        return rows.toString();
    }

    /** PSS snapshots are not a continuous peak; missing worker data is explicit. */
    static String workerPssMiB(final KnowledgeE5LocalProtocol.Memory opened,
                               final KnowledgeE5LocalProtocol.Memory last) {
        final long before = opened != null && opened.valid()
                ? opened.beforePssKiB : KnowledgeE5LocalProtocol.Memory.UNKNOWN;
        final long afterOpen = opened != null && opened.valid()
                ? opened.currentPssKiB : KnowledgeE5LocalProtocol.Memory.UNKNOWN;
        final long afterInference = last != null && last.valid()
                ? last.currentPssKiB : KnowledgeE5LocalProtocol.Memory.UNKNOWN;
        return mib(before) + " / " + mib(afterOpen) + " / " + mib(afterInference);
    }

    /** VmHWM is the worker's lifetime RSS maximum, not model-only allocation. */
    static String workerVmHwmMiB(final KnowledgeE5LocalProtocol.Memory opened,
                                 final KnowledgeE5LocalProtocol.Memory last) {
        long maximum = KnowledgeE5LocalProtocol.Memory.UNKNOWN;
        if (opened != null && opened.valid()) maximum = opened.rssHighWaterKiB;
        if (last != null && last.valid()) maximum = Math.max(maximum, last.rssHighWaterKiB);
        return mib(maximum);
    }

    private static String mib(final long kib) {
        return kib < 0 ? "N/A" : String.format(Locale.ROOT, "%.1f", kib / 1024.0);
    }
}
