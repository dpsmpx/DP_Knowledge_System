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
}
