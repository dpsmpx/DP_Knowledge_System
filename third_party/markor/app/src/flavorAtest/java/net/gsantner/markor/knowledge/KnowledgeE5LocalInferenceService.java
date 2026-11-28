/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * MODEL-M3: explicit E5-small CPU inference in an isolated, permissionless UID.
 * Never receives a path, note text, network endpoint, or model-selection request:
 * only the two known curated SHA-pinned ONNX variants and bounded INT64 tokens.
 * The caller owns the auditable file, tokenizer, index, permissions and consent.
 * Every close/cancel kills this process; no model survives between user jobs.
 */
public final class KnowledgeE5LocalInferenceService extends Service {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AtomicBoolean opened = new AtomicBoolean();
    private Handler handler;
    private Messenger inbox;
    private KnowledgeE5DirectModelBuffer.Verified weights;
    private OrtSession session;
    private OrtEnvironment environment;
    private volatile long workerPssBeforeKiB = KnowledgeE5LocalProtocol.Memory.UNKNOWN;
    private volatile KnowledgeE5OrtTensorRunner.StopSignal stop;
    private final Runnable killDeadline = this::killWorker;

    @Override public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper(), this::handle);
        inbox = new Messenger(handler);
    }

    @Override public IBinder onBind(final Intent intent) { return inbox.getBinder(); }

    private boolean handle(final Message request) {
        if (request.what == KnowledgeE5LocalProtocol.CANCEL) {
            final KnowledgeE5OrtTensorRunner.StopSignal active = stop;
            if (active != null) active.cancel();
            killWorker();
            return true;
        }
        final Messenger reply = request.replyTo;
        if (reply == null || request.arg1 < 1 || !KnowledgeOnnxProcessIdentity.isWorker()) {
            return true;
        }
        if (request.what == KnowledgeE5LocalProtocol.OPEN) {
            ParcelFileDescriptor fd = null;
            long length = -1L;
            String sha = null;
            String descriptor = null;
            try {
                final Bundle data = request.getData();
                fd = data.getParcelable(KnowledgeE5LocalProtocol.FD);
                length = data.getLong(KnowledgeE5LocalProtocol.BYTES, -1);
                sha = data.getString(KnowledgeE5LocalProtocol.SHA256);
                descriptor = data.getString(KnowledgeE5LocalProtocol.DESCRIPTOR);
            } catch (RuntimeException invalid) {
                close(fd);
                answer(reply, request.arg1, KnowledgeE5LocalProtocol.FAILED, null);
                return true;
            }
            if (fd == null || opened.get() || !busy.compareAndSet(false, true)
                    || !KnowledgeE5LocalProtocol.approvedModel(length, sha, descriptor)) {
                close(fd);
                answer(reply, request.arg1, KnowledgeE5LocalProtocol.FAILED, null);
                return true;
            }
            final ParcelFileDescriptor incoming = fd;
            final long size = length;
            final String expectedSha = sha;
            final String expectedIo = descriptor;
            handler.postDelayed(killDeadline, KnowledgeE5LocalProtocol.OPEN_TIMEOUT_MILLIS);
            executor.execute(() -> {
                boolean success = false;
                try (InputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(incoming)) {
                    // Sample inside the isolated UID before any model-sized
                    // direct allocation. It is not the owning app's PSS.
                    workerPssBeforeKiB = KnowledgeOnnxWorkerMemory.samplePssKiB();
                    KnowledgeOnnxWorkerMemory.requireAvailableForDirect(
                            this, size, false, false);
                    weights = KnowledgeE5DirectModelBuffer.readVerified(
                            stream, size, expectedSha);
                    KnowledgeOnnxWorkerMemory.requireAvailableForDirect(
                            this, size, true, false);
                    environment = OrtEnvironment.getEnvironment();
                    try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                        options.setIntraOpNumThreads(1);
                        options.setInterOpNumThreads(1);
                        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
                        // A complete, pinned byte stream is checked BEFORE native parsing.
                        session = environment.createSession(weights.view(), options);
                    }
                    final String nativeIo = KnowledgeE5OnnxSignature.descriptorSha256(
                            KnowledgeOnnxCpuBackend.signature(session.getInputInfo()),
                            KnowledgeOnnxCpuBackend.signature(session.getOutputInfo()));
                    if (!expectedIo.equals(nativeIo)) {
                        throw new IOException("Native E5 graph differs from preflight metadata");
                    }
                    opened.set(true);
                    success = true;
                } catch (Throwable failed) {
                    // Native exceptions and arbitrary source data cannot cross Binder.
                    release();
                } finally {
                    busy.set(false);
                    handler.removeCallbacks(killDeadline);
                    answer(reply, request.arg1, success
                            ? KnowledgeE5LocalProtocol.READY : KnowledgeE5LocalProtocol.FAILED,
                            null);
                    if (!success) handler.post(this::killWorker);
                }
            });
            return true;
        }
        if (request.what != KnowledgeE5LocalProtocol.INFER || !opened.get()
                || !busy.compareAndSet(false, true)) {
            answer(reply, request.arg1, KnowledgeE5LocalProtocol.FAILED, null);
            return true;
        }
        final KnowledgeEmbeddingTensorContract.Inputs inputs;
        try {
            final Bundle data = request.getData();
            inputs = KnowledgeE5LocalProtocol.fromWire(
                    data.getLongArray(KnowledgeE5LocalProtocol.IDS),
                    data.getLongArray(KnowledgeE5LocalProtocol.MASK));
        } catch (RuntimeException malformed) {
            busy.set(false);
            answer(reply, request.arg1, KnowledgeE5LocalProtocol.FAILED, null);
            return true;
        }
        handler.postDelayed(killDeadline, KnowledgeE5LocalProtocol.INFER_TIMEOUT_MILLIS);
        executor.execute(() -> {
            float[] vector = null;
            try {
                final KnowledgeE5OrtTensorRunner.StopSignal cancellation =
                        new KnowledgeE5OrtTensorRunner.StopSignal();
                stop = cancellation;
                vector = KnowledgeE5OrtTensorRunner.run(environment, session, inputs,
                        KnowledgeE5ConfigProfile.canonicalRuntime(), cancellation);
                if (!KnowledgeE5LocalProtocol.normalized(vector)) vector = null;
            } catch (Throwable failed) {
                vector = null;
            } finally {
                stop = null;
                busy.set(false);
                handler.removeCallbacks(killDeadline);
                answer(reply, request.arg1, vector == null
                        ? KnowledgeE5LocalProtocol.FAILED : KnowledgeE5LocalProtocol.VECTOR,
                        vector);
                if (vector == null) handler.post(this::killWorker);
            }
        });
        return true;
    }

    private void answer(final Messenger to, final int id, final int code,
                        final float[] result) {
        final Message response = Message.obtain(null, code);
        response.arg1 = id;
        final Bundle data = new Bundle();
        if (result != null) {
            data.putFloatArray(KnowledgeE5LocalProtocol.EMBEDDING, result);
        }
        if (code == KnowledgeE5LocalProtocol.READY
                || code == KnowledgeE5LocalProtocol.VECTOR) {
            final KnowledgeE5LocalProtocol.Memory memory =
                    new KnowledgeE5LocalProtocol.Memory(workerPssBeforeKiB,
                            KnowledgeOnnxWorkerMemory.samplePssKiB(),
                            KnowledgeOnnxRssHighWater.readSelf());
            // Unknown is preferable to an unbounded/corrupt IPC measurement.
            data.putLong(KnowledgeE5LocalProtocol.PSS_BEFORE_KIB,
                    memory.valid() ? memory.beforePssKiB : KnowledgeE5LocalProtocol.Memory.UNKNOWN);
            data.putLong(KnowledgeE5LocalProtocol.PSS_CURRENT_KIB,
                    memory.valid() ? memory.currentPssKiB : KnowledgeE5LocalProtocol.Memory.UNKNOWN);
            data.putLong(KnowledgeE5LocalProtocol.RSS_HIGH_WATER_KIB,
                    memory.valid() ? memory.rssHighWaterKiB : KnowledgeE5LocalProtocol.Memory.UNKNOWN);
        }
        response.setData(data);
        try { to.send(response); } catch (RemoteException ignored) { }
    }

    private static void close(final ParcelFileDescriptor fd) {
        if (fd == null) return;
        try { fd.close(); } catch (IOException ignored) { }
    }

    private void release() {
        if (session != null) {
            try { session.close(); } catch (Exception ignored) { }
            session = null;
        }
        if (weights != null) {
            weights.close();
            weights = null;
        }
    }

    private void killWorker() {
        if (KnowledgeOnnxProcessIdentity.isWorker()) Process.killProcess(Process.myPid());
        else stopSelf();
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(killDeadline);
        executor.shutdownNow();
        super.onDestroy();
        killWorker();
    }
}
