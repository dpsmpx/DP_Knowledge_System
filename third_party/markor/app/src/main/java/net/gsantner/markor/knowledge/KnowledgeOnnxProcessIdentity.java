/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.Application;
import android.os.Build;
import android.os.Process;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Permission-free identity check before application settings and worker exit. */
public final class KnowledgeOnnxProcessIdentity {
    private static final String PACKAGE_PREFIX = "com.dpsmpx.dpks:dpks_onnx_cpu";
    private static final String E5_PACKAGE_PREFIX = "com.dpsmpx.dpks:dpks_e5_cpu";
    private static final String GENERATION_PACKAGE_PREFIX = "com.dpsmpx.dpks:dpks_generation_cpu";

    private KnowledgeOnnxProcessIdentity() { }

    public static boolean isWorker() {
        if (Build.VERSION.SDK_INT >= 28) {
            final String process = Application.getProcessName();
            if (!workerName(process)) return false;
            // isIsolated() arrived with API 28; isIsolatedUid(int) only with 34.
            // Calling the latter on API 28-33 crashes Application.onCreate().
            return Build.VERSION.SDK_INT >= 34
                    ? Process.isIsolatedUid(Process.myUid()) : Process.isIsolated();
        }
        // API 24-27 has no public Application.getProcessName() or
        // Process.isIsolated(). /proc/self is local process metadata only.
        try (FileInputStream input = new FileInputStream("/proc/self/cmdline")) {
            final byte[] header = new byte[256];
            final int count = input.read(header);
            if (count <= 0) return false;
            int length = 0;
            while (length < count && header[length] != 0) length++;
            return workerName(new String(header, 0, length, StandardCharsets.UTF_8));
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }

    /** Private isolated workers; Android permits only the leading ':' in process names. */
    static boolean workerName(final String process) {
        return process != null && (process.equals(PACKAGE_PREFIX)
                || process.startsWith(PACKAGE_PREFIX + ":")
                || process.equals(E5_PACKAGE_PREFIX)
                || process.startsWith(E5_PACKAGE_PREFIX + ":")
                || process.equals(GENERATION_PACKAGE_PREFIX)
                || process.startsWith(GENERATION_PACKAGE_PREFIX + ":"));
    }
}
