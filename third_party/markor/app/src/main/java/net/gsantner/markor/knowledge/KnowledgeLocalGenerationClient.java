/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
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
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Worker-thread one-shot Binder client. Only an FD, digest, length and fixture ID leave the app. */
final class KnowledgeLocalGenerationClient {
    private KnowledgeLocalGenerationClient() { }

    static boolean available() {
        return BuildConfig.DEBUG && BuildConfig.DPKS_LOCAL_GENERATION && Build.VERSION.SDK_INT >= 28
                && Process.is64Bit() && Build.SUPPORTED_ABIS.length > 0
                && "arm64-v8a".equals(Build.SUPPORTED_ABIS[0]);
    }

    static KnowledgeLocalGenerationContract.Report run(final Context owner, final KnowledgeModelFiles files,
            final KnowledgeModelFiles.Entry entry, final int fixture) throws Exception {
        if (!KnowledgeLocalGenerationContract.approved(entry)
                || !KnowledgeLocalGenerationContract.validFixture(fixture))
            throw new IOException("Experimental generation unavailable");
        return exchange(owner, files, entry, fixture, false,
                frame -> KnowledgeLocalGenerationContract.decode(frame, fixture), null);
    }

    static KnowledgeLocalRerankBenchmark.Report runRerank(final Context owner,
            final KnowledgeModelFiles files, final KnowledgeModelFiles.Entry entry) throws Exception {
        if (!KnowledgeLocalRerankBenchmark.approved(entry))
            throw new IOException("Experimental reranker unavailable");
        return exchange(owner, files, entry, KnowledgeLocalRerankBenchmark.REQUEST_FIXTURE, true,
                KnowledgeLocalRerankBenchmark::decode, null);
    }

    static KnowledgeComparativeNeural.Scores runComparativeRerank(final Context owner,
            final KnowledgeModelFiles files, final KnowledgeModelFiles.Entry entry, int[] ids) throws Exception {
        if (!KnowledgeLocalRerankBenchmark.approved(entry))
            throw new IOException("Experimental reranker unavailable");
        final int[] selection = KnowledgeComparativeNeural.validate(ids);
        return exchange(owner, files, entry, KnowledgeComparativeNeural.REQUEST_FIXTURE, true,
                frame -> KnowledgeComparativeNeural.decode(frame, selection.length), selection);
    }

    private interface Decoder<T> { T decode(byte[] frame) throws IOException; }

    private static <T> T exchange(final Context owner, final KnowledgeModelFiles files,
            final KnowledgeModelFiles.Entry entry, final int fixture, final boolean rerank,
            final Decoder<T> decoder, final int[] comparativeIds) throws Exception {
        if (!available() || Looper.myLooper() == Looper.getMainLooper())
            throw new IOException("Experimental local inference unavailable");
        final Context context = owner.getApplicationContext();
        final CountDownLatch connected = new CountDownLatch(1), done = new CountDownLatch(1);
        final AtomicReference<IBinder> binder = new AtomicReference<>();
        final AtomicReference<byte[]> frame = new AtomicReference<>();
        final IBinder.DeathRecipient died = () -> { connected.countDown(); done.countDown(); };
        final ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                binder.set(service);
                connected.countDown();
            }
            @Override public void onServiceDisconnected(ComponentName name) { died.binderDied(); }
            @Override public void onBindingDied(ComponentName name) { died.binderDied(); }
            @Override public void onNullBinding(ComponentName name) { died.binderDied(); }
        };
        final Messenger reply = new Messenger(new Handler(Looper.getMainLooper(), message -> {
            if (message.arg1 != 1 || (message.what != KnowledgeLocalGenerationContract.RESULT
                    && message.what != KnowledgeLocalGenerationContract.FAILED)) return true;
            if (message.what == KnowledgeLocalGenerationContract.RESULT) {
                final byte[] bytes = message.getData().getByteArray(KnowledgeLocalGenerationContract.FRAME);
                if (bytes != null && bytes.length <= KnowledgeLocalGenerationContract.HEADER_BYTES
                        + KnowledgeLocalGenerationContract.MAX_ANSWER_BYTES) frame.set(bytes);
            }
            done.countDown();
            return true;
        }));
        boolean bound = false;
        IBinder service = null;
        Messenger worker = null;
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(rerank ? files.rerankingWeight(entry)
                : files.generationWeight(entry),
                ParcelFileDescriptor.MODE_READ_ONLY)) {
            final Intent intent = new Intent().setClassName(context,
                    "net.gsantner.markor.knowledge.KnowledgeLocalGenerationService");
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            if (!bound || !connected.await(10, TimeUnit.SECONDS) || (service = binder.get()) == null)
                throw new IOException("Generation worker unavailable");
            service.linkToDeath(died, 0);
            worker = new Messenger(service);
            final Message request = Message.obtain(null, comparativeIds != null
                    ? KnowledgeLocalGenerationContract.RUN_COMPARATIVE_RERANK
                    : rerank ? KnowledgeLocalGenerationContract.RUN_RERANK
                    : KnowledgeLocalGenerationContract.RUN, 1, fixture);
            final Bundle data = new Bundle();
            data.putParcelable(KnowledgeLocalGenerationContract.FD, fd);
            data.putString(KnowledgeLocalGenerationContract.SHA, entry.sha256);
            data.putLong(KnowledgeLocalGenerationContract.SIZE, entry.bytes);
            if (comparativeIds != null) data.putIntArray(KnowledgeLocalGenerationContract.PAIR_IDS, comparativeIds);
            request.setData(data);
            request.replyTo = reply;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            worker.send(request);
            if (!done.await(comparativeIds == null ? KnowledgeLocalGenerationContract.CLIENT_TIMEOUT_MS
                    : KnowledgeComparativeNeural.WATCHDOG_MS + 10_000L, TimeUnit.MILLISECONDS))
                throw new IOException("Generation timed out");
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            // The currently registered model may have been deleted during the operation.
            if (rerank) files.rerankingWeight(entry); else files.generationWeight(entry);
            return decoder.decode(frame.get());
        } finally {
            if (worker != null) {
                try { worker.send(Message.obtain(null, KnowledgeLocalGenerationContract.CANCEL)); }
                catch (Exception ignored) { }
            }
            if (service != null) {
                try { service.unlinkToDeath(died, 0); } catch (RuntimeException ignored) { }
            }
            if (bound) {
                try { context.unbindService(connection); } catch (RuntimeException ignored) { }
            }
            final byte[] bytes = frame.getAndSet(null);
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }
}
