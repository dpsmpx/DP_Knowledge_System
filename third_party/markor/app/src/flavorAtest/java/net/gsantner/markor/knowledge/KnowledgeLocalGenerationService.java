/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.ActivityManager;
import android.app.Application;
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
import net.gsantner.markor.BuildConfig;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/** Experimental one-shot isolated CPU worker. It receives no note text or filesystem path. */
public final class KnowledgeLocalGenerationService extends Service {
    private final AtomicBoolean started = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Handler handler;
    private Messenger messenger;
    private final Runnable deadline = this::exit;

    private static boolean isolated() {
        return BuildConfig.DEBUG && BuildConfig.DPKS_LOCAL_GENERATION && android.os.Build.VERSION.SDK_INT >= 28
                && "com.dpsmpx.dpks:dpks_generation_cpu".equals(Application.getProcessName())
                && KnowledgeOnnxProcessIdentity.isWorker();
    }

    @Override public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper(), this::handle);
        messenger = new Messenger(handler);
    }

    @Override public IBinder onBind(final Intent intent) {
        return isolated() ? messenger.getBinder() : null;
    }

    private boolean handle(final Message request) {
        if (!isolated()) return true;
        if (request.what == KnowledgeLocalGenerationContract.CANCEL) { exit(); return true; }
        final boolean comparative = request.what == KnowledgeLocalGenerationContract.RUN_COMPARATIVE_RERANK;
        final boolean rerank = comparative || request.what == KnowledgeLocalGenerationContract.RUN_RERANK;
        if (!rerank && request.what != KnowledgeLocalGenerationContract.RUN) return true;
        final Messenger recipient = request.replyTo;
        final int id = request.arg1, fixture = request.arg2;
        ParcelFileDescriptor received = null;
        try {
            final Bundle data = request.getData();
            received = data.getParcelable(KnowledgeLocalGenerationContract.FD);
            final String sha = data.getString(KnowledgeLocalGenerationContract.SHA);
            final long size = data.getLong(KnowledgeLocalGenerationContract.SIZE, -1L);
            final int[] ids = comparative ? KnowledgeComparativeNeural.validate(
                    data.getIntArray(KnowledgeLocalGenerationContract.PAIR_IDS)) : null;
            if (recipient == null || id != 1 || received == null
                    || (rerank ? !KnowledgeLocalRerankBenchmark.approved(sha, size)
                        || fixture != (comparative ? KnowledgeComparativeNeural.REQUEST_FIXTURE : KnowledgeLocalRerankBenchmark.REQUEST_FIXTURE)
                        : !KnowledgeLocalGenerationContract.approved(sha, size)
                        || !KnowledgeLocalGenerationContract.validFixture(fixture))
                    || !started.compareAndSet(false, true)) throw new IOException("Invalid request");
            final ParcelFileDescriptor fd = received;
            handler.postDelayed(deadline, comparative ? KnowledgeComparativeNeural.WATCHDOG_MS
                    : KnowledgeLocalGenerationContract.WATCHDOG_MS);
            executor.execute(() -> {
                byte[] result = null;
                try (ParcelFileDescriptor input = fd) {
                    verify(input, sha, size);
                    final ActivityManager manager = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                    if (manager == null) throw new IOException("Memory unavailable");
                    final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
                    manager.getMemoryInfo(memory);
                    if (memory.lowMemory || memory.availMem < size + KnowledgeLocalGenerationContract.RAM_RESERVE)
                        throw new IOException("Insufficient memory");
                    System.loadLibrary("dpks_llama");
                    if (comparative) {
                        result = scorePairs(input.getFd(), KnowledgeComparativeNeural.prompts(ids));
                        KnowledgeComparativeNeural.decode(result, ids.length);
                    } else if (rerank) {
                        result = scorePairs(input.getFd(), KnowledgeLocalRerankBenchmark.prompts());
                        KnowledgeLocalRerankBenchmark.decode(result);
                    } else {
                        result = generate(input.getFd(), KnowledgeLocalGenerationContract.prompt(fixture));
                        KnowledgeLocalGenerationContract.decode(result, fixture);
                    }
                    send(recipient, id, result);
                } catch (OutOfMemoryError fatal) {
                    exit();
                } catch (Exception | LinkageError failed) {
                    send(recipient, id, null);
                } finally {
                    if (result != null) Arrays.fill(result, (byte) 0);
                    // The client also requests exit; watchdog remains as a backstop.
                    handler.postDelayed(deadline, 1000L);
                }
            });
            received = null;
        } catch (Exception failed) {
            if (received != null) try { received.close(); } catch (IOException ignored) { }
            send(recipient, id, null);
        }
        return true;
    }

    private static void verify(final ParcelFileDescriptor fd, final String sha, final long length)
            throws Exception {
        if (fd.getStatSize() != length) throw new IOException("Weight size mismatch");
        final MessageDigest digest = MessageDigest.getInstance("SHA-256");
        final byte[] buffer = new byte[64 * 1024];
        long count = 0;
        try (InputStream source = new ParcelFileDescriptor.AutoCloseInputStream(
                ParcelFileDescriptor.dup(fd.getFileDescriptor()))) {
            int read;
            while ((read = source.read(buffer)) != -1) {
                if (read == 0 || read > length - count || Thread.currentThread().isInterrupted())
                    throw new IOException("Weight read refused");
                digest.update(buffer, 0, read);
                count += read;
            }
        } finally { Arrays.fill(buffer, (byte) 0); }
        final StringBuilder actual = new StringBuilder(64);
        for (byte b : digest.digest()) {
            actual.append(Character.forDigit((b >>> 4) & 15, 16));
            actual.append(Character.forDigit(b & 15, 16));
        }
        if (count != length || !sha.contentEquals(actual) || fd.getStatSize() != length)
            throw new IOException("Weight digest mismatch");
    }

    private static void send(final Messenger target, final int id, final byte[] frame) {
        if (target == null) return;
        final Message result = Message.obtain(null, frame == null
                ? KnowledgeLocalGenerationContract.FAILED : KnowledgeLocalGenerationContract.RESULT, id, 0);
        if (frame != null) {
            final Bundle data = new Bundle();
            data.putByteArray(KnowledgeLocalGenerationContract.FRAME, frame);
            result.setData(data);
        }
        try { target.send(result); } catch (Exception ignored) { }
    }

    private void exit() {
        if (isolated()) Process.killProcess(Process.myPid());
    }

    @Override public void onDestroy() {
        executor.shutdownNow();
        exit();
        super.onDestroy();
    }

    private static native byte[] generate(int descriptor, byte[] prompt);
    private static native byte[] scorePairs(int descriptor, byte[][] prompts);
}
