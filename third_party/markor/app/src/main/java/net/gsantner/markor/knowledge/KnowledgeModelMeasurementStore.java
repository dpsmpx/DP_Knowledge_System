/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.AtomicFile;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Last completed real CPU E5 diagnostic for each pinned model/package on this installation.
 * Historical measurements are not a readiness gate, quality score, or permission to run.
 * No note text, URL, credential, device identifier, raw fingerprint or reference vectors are stored.
 */
final class KnowledgeModelMeasurementStore {
    private static final int SCHEMA = 1;
    private static final int MAX_BYTES = 8192;
    private static final String BACKEND = "e5-local-onnx-cpu-v1";
    private KnowledgeModelMeasurementStore() { }

    static final class Result {
        final long measuredAt;
        final int dimensions;
        final long loadMs, runMs;
        final double similarity;
        final String timings, pss, vmHwm;

        Result(final long at, final int dims, final long load, final long run,
               final double sim, final String rows, final String pssSamples, final String hwm) {
            measuredAt = at;
            dimensions = dims;
            loadMs = load;
            runMs = run;
            similarity = sim;
            timings = rows;
            pss = pssSamples;
            vmHwm = hwm;
        }

        boolean valid() {
            return measuredAt > 0 && dimensions > 0 && dimensions <= 65536
                    && loadMs >= 0 && runMs >= 0 && Double.isFinite(similarity)
                    && similarity >= -1.001 && similarity <= 1.001
                    && bounded(timings) && bounded(pss) && bounded(vmHwm);
        }
    }

    private static boolean bounded(final String text) {
        return text != null && !text.isEmpty() && text.length() <= 1024;
    }

    private static AtomicFile record(final Context context, final KnowledgeModelFiles.Entry entry)
            throws IOException {
        if (entry == null || entry.role != KnowledgeModelPolicy.Role.EMBEDDING
                || !KnowledgeOnnxSessionPipe.validSha256(entry.sha256)
                || KnowledgeModelCatalog.e5Companions(entry.role, entry.sha256).isEmpty()) {
            throw new IOException("No supported real measurement identity");
        }
        // Only pinned E5 variants are admitted. No unbounded set of user-controlled files.
        return new AtomicFile(new File(context.getNoBackupFilesDir(),
                "dpks-measurement-v1-" + entry.sha256 + ".bin"));
    }

    private static String runtimeIdentity(final Context context) throws IOException {
        try {
            final PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            final String material = BACKEND + "\n" + Build.FINGERPRINT + "\n"
                    + Build.VERSION.SDK_INT + "\n" + Arrays.toString(Build.SUPPORTED_ABIS)
                    + "\n" + context.getPackageName() + "\n" + info.versionName
                    + "\n" + info.versionCode + "\n" + info.lastUpdateTime;
            return KnowledgeOnnxSessionPipe.sha256Hex(material.getBytes(StandardCharsets.UTF_8));
        } catch (PackageManager.NameNotFoundException unavailable) {
            throw new IOException("Runtime identity unavailable", unavailable);
        }
    }

    static synchronized void save(final Context context, final KnowledgeModelFiles.Entry entry,
                                  final String manifestSha, final Result result) throws IOException {
        if (!KnowledgeOnnxSessionPipe.validSha256(manifestSha) || result == null || !result.valid()) {
            throw new IOException("Invalid measurement");
        }
        final AtomicFile file = record(context, entry);
        final String runtime = runtimeIdentity(context);
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            final DataOutputStream out = new DataOutputStream(stream);
            out.writeInt(SCHEMA);
            out.writeUTF(entry.role.name());
            out.writeUTF(entry.sha256);
            out.writeUTF(manifestSha);
            out.writeUTF(runtime);
            out.writeLong(result.measuredAt);
            out.writeInt(result.dimensions);
            out.writeLong(result.loadMs);
            out.writeLong(result.runMs);
            out.writeDouble(result.similarity);
            out.writeUTF(result.timings);
            out.writeUTF(result.pss);
            out.writeUTF(result.vmHwm);
            out.flush();
            file.finishWrite(stream);
            stream = null;
        } finally {
            if (stream != null) file.failWrite(stream);
        }
    }

    /** Fail closed on missing/corrupt/stale records. The current manifest is metadata only. */
    static synchronized Result load(final Context context, final KnowledgeModelFiles.Entry entry,
                                    final String currentManifestSha) {
        if (!KnowledgeOnnxSessionPipe.validSha256(currentManifestSha)) return null;
        try {
            final AtomicFile file = record(context, entry);
            try (DataInputStream in = new DataInputStream(file.openRead())) {
                if (in.available() > MAX_BYTES || in.readInt() != SCHEMA
                        || !entry.role.name().equals(in.readUTF())
                        || !entry.sha256.equals(in.readUTF())
                        || !currentManifestSha.equals(in.readUTF())
                        || !runtimeIdentity(context).equals(in.readUTF())) return null;
                final Result result = new Result(in.readLong(), in.readInt(), in.readLong(),
                        in.readLong(), in.readDouble(), in.readUTF(), in.readUTF(), in.readUTF());
                return result.valid() && in.read() == -1 ? result : null;
            }
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    static synchronized void forget(final Context context, final KnowledgeModelFiles.Entry entry) {
        try {
            record(context, entry).delete();
        } catch (IOException | RuntimeException ignored) {
            // Unsupported model or unavailable cache; never affect model deletion.
        }
    }
}
