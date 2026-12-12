/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import static org.junit.Assert.*;

public final class KnowledgeE5RuntimeTimingsTest {
    @Test public void reportsSeparateTokenizerAndIpcWallTimeForFourPublicSamples() {
        final String rows = KnowledgeE5RuntimeTimings.fourSampleRows(
                new long[]{1_200_000, 2_400_000, 3_000_000, 4_500_000},
                new long[]{101_000_000, 202_200_000, 303_000_000, 404_700_000});
        assertEquals("emoji_query: 1.2 / 101.0 ms\n"
                + "en_query: 2.4 / 202.2 ms\n"
                + "ru_query: 3.0 / 303.0 ms\n"
                + "zh_passage: 4.5 / 404.7 ms", rows);
        assertFalse(rows.contains("note"));
    }

    @Test public void malformedOrIncompleteTimingReportsFailClosed() {
        final long[] valid = {0, 0, 0, 0};
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5RuntimeTimings.fourSampleRows(null, valid));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5RuntimeTimings.fourSampleRows(valid, new long[]{1, 2, 3}));
        assertThrows(IllegalArgumentException.class, () ->
                KnowledgeE5RuntimeTimings.fourSampleRows(
                        new long[]{0, 0, -1, 0}, valid));
    }

    @Test public void isolatedWorkerMemoryIsLabeledAndUnavailableIsNotZero() {
        final KnowledgeE5LocalProtocol.Memory opened =
                new KnowledgeE5LocalProtocol.Memory(48 * 1024L, 310 * 1024L, 400 * 1024L);
        final KnowledgeE5LocalProtocol.Memory finished =
                new KnowledgeE5LocalProtocol.Memory(48 * 1024L, 320 * 1024L, 430 * 1024L);
        assertTrue(opened.valid());
        assertTrue(finished.valid());
        assertEquals("48.0 / 310.0 / 320.0",
                KnowledgeE5RuntimeTimings.workerPssMiB(opened, finished));
        assertEquals("430.0", KnowledgeE5RuntimeTimings.workerVmHwmMiB(opened, finished));
        assertEquals("N/A / N/A / N/A", KnowledgeE5RuntimeTimings.workerPssMiB(null, null));
        assertEquals("N/A", KnowledgeE5RuntimeTimings.workerVmHwmMiB(null, null));
        assertEquals("N/A / N/A / 320.0",
                KnowledgeE5RuntimeTimings.workerPssMiB(null, finished));
    }
}
