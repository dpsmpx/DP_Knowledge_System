/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.IOException;
import java.io.OutputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Bounded synchronous MODEL-M3 coordinator. Call open/embed on a background
 * thread; close may also be called by the UI for immediate cancellation.
 * No network calls, persistent native sessions or automatic inference.
 */
final class KnowledgeE5LocalClient implements AutoCloseable {
    private static final int DEAD = -1;
    private static final long BIND_TIMEOUT_MILLIS = 10_000L;

    private static final class Reply {
        final int id;
        final int type;
        final float[] values;
        final KnowledgeE5LocalProtocol.Memory memory;
        Reply(final int request, final int kind, final float[] vector) {
            this(request, kind, vector, null);
        }
        Reply(final int request, final int kind, final float[] vector,
              final KnowledgeE5LocalProtocol.Memory snapshot) {
            id = request;
            type = kind;
            values = vector;
            memory = snapshot;
        }
    }

    private final Context context;
    private final BlockingQueue<Reply> replies = new ArrayBlockingQueue<>(2);
    private final CountDownLatch connected = new CountDownLatch(1);
    private final Messenger inbox;
    private volatile Messenger remote;
    private volatile boolean closed;
    private volatile boolean bound;
    private volatile Thread sender;
    private volatile ParcelFileDescriptor writer;
    private volatile boolean senderOk;
    private volatile KnowledgeModelPackageStore.E5AuditedMetadata openedEvidence;
    private volatile KnowledgeE5LocalProtocol.Memory openMemory;
    private volatile KnowledgeE5LocalProtocol.Memory lastMemory;
    private int nextId;
    private ServiceConnection connection;
    private IBinder binder;
    private IBinder.DeathRecipient binderDeath;

    KnowledgeE5LocalClient(final Context owner) {
        context = owner.getApplicationContext();
        inbox = new Messenger(new Handler(Looper.getMainLooper(), this::onReply));
    }

    static boolean available() { return true; }

    /** Exact manifest and graph evidence from the already audited OPEN. */
    KnowledgeModelPackageStore.E5AuditedMetadata openedEvidence() { return openedEvidence; }

    KnowledgeE5LocalProtocol.Memory openMemory() { return openMemory; }
    KnowledgeE5LocalProtocol.Memory lastMemory() { return lastMemory; }

    /** A failed native session must abort the entire manual indexing job. */
    boolean isClosed() { return closed; }

    String open(final KnowledgeModelPackageStore packages,
                final KnowledgeModelFiles.Entry entry) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("E5 session must be started off the UI thread");
        }
        if (closed || remote != null || packages == null || entry == null
                || !KnowledgeE5LocalProtocol.supportedWeight(entry.bytes, entry.sha256)) {
            throw new IOException("Unsupported E5 session package");
        }
        // The manifest + all installed bytes + GraphProto contract are audited
        // before binding a native worker. A changed package gets a new index key.
        final KnowledgeModelPackageStore.E5AuditedMetadata metadata =
                packages.e5OnnxEvidence(entry);
        final String ioSha = metadata.graph.descriptorSha256;
        final String indexKey = KnowledgeE5LocalProtocol.indexKey(
                entry.sha256, metadata.manifestSha256);
        if (!KnowledgeE5LocalProtocol.approvedModel(entry.bytes, entry.sha256, ioSha)) {
            throw new IOException("Incompatible E5 ONNX graph");
        }
        try {
            bind();
        } catch (IOException failed) {
            close();
            throw failed;
        }
        final int id = ++nextId;
        ParcelFileDescriptor read = null;
        try {
            final ParcelFileDescriptor[] pipes = ParcelFileDescriptor.createPipe();
            read = pipes[0];
            writer = pipes[1];
            final Message request = Message.obtain(null, KnowledgeE5LocalProtocol.OPEN);
            request.arg1 = id;
            request.replyTo = inbox;
            final Bundle data = new Bundle();
            data.putParcelable(KnowledgeE5LocalProtocol.FD, read);
            data.putLong(KnowledgeE5LocalProtocol.BYTES, entry.bytes);
            data.putString(KnowledgeE5LocalProtocol.SHA256, entry.sha256);
            data.putString(KnowledgeE5LocalProtocol.DESCRIPTOR, ioSha);
            request.setData(data);
            remote.send(request);
            final ParcelFileDescriptor outgoing = writer;
            senderOk = false;
            sender = new Thread(() -> {
                try (OutputStream sink = new ParcelFileDescriptor.AutoCloseOutputStream(outgoing)) {
                    packages.copyAuditedE5WeightToQuarantine(entry, sink);
                } catch (IOException | RuntimeException rejected) {
                    replies.offer(new Reply(id, DEAD, null));
                    return;
                }
                // Do not report a successful transfer until closing the pipe
                // has completed and the package sender's postflight succeeded.
                senderOk = true;
            }, "dpks-e5-pinned-model-sender");
            sender.setDaemon(true);
            sender.start();
            final Reply opened = receive(id, KnowledgeE5LocalProtocol.OPEN_TIMEOUT_MILLIS);
            if (opened.type != KnowledgeE5LocalProtocol.READY) {
                throw new IOException("E5 native session refused package");
            }
            // Worker can only signal READY after reading EOF; the sender still
            // must complete its final independent source-FD hash postflight.
            final Thread finishing = sender;
            // The worker may have reached EOF while the sender is still
            // completing its independent SHA-256 postflight over 200–470 MiB.
            // An older phone can need much longer than ten seconds for it.
            if (finishing != null) finishing.join(60_000L);
            if (!senderOk || closed) throw new IOException("E5 sender postflight failed");
            openedEvidence = metadata;
            openMemory = opened.memory;
            lastMemory = opened.memory;
            return indexKey;
        } catch (RemoteException unavailable) {
            close();
            throw new IOException("E5 isolated worker unavailable", unavailable);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
            throw new InterruptedIOException("E5 session opening cancelled");
        } catch (IOException failed) {
            close();
            throw failed;
        } finally {
            closePipe(read);
        }
    }

    float[] embed(final KnowledgeEmbeddingTensorContract.Inputs tokens) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("E5 inference cannot run on the UI thread");
        }
        if (closed || remote == null || tokens == null || tokens.tokenizerTruncated) {
            throw new IOException("E5 session unavailable or tokens truncated");
        }
        final int id = ++nextId;
        final Message request = Message.obtain(null, KnowledgeE5LocalProtocol.INFER);
        request.arg1 = id;
        request.replyTo = inbox;
        final Bundle data = new Bundle();
        data.putLongArray(KnowledgeE5LocalProtocol.IDS, tokens.inputIds()[0]);
        data.putLongArray(KnowledgeE5LocalProtocol.MASK, tokens.attentionMask()[0]);
        request.setData(data);
        try {
            remote.send(request);
            final Reply reply = receive(id, KnowledgeE5LocalProtocol.INFER_TIMEOUT_MILLIS);
            if (reply.type != KnowledgeE5LocalProtocol.VECTOR
                    || !KnowledgeE5LocalProtocol.normalized(reply.values)) {
                throw new IOException("E5 native inference refused input");
            }
            lastMemory = reply.memory;
            return reply.values;
        } catch (RemoteException unavailable) {
            close();
            throw new IOException("E5 worker disconnected", unavailable);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
            throw new InterruptedIOException("E5 inference cancelled");
        } catch (IOException rejected) {
            close();
            throw rejected;
        }
    }

    private void bind() throws IOException {
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(final ComponentName name,
                                                     final IBinder service) {
                if (closed || service == null) {
                    connected.countDown();
                    return;
                }
                final IBinder.DeathRecipient died = () -> {
                    replies.offer(new Reply(-1, DEAD, null));
                    connected.countDown();
                };
                try {
                    service.linkToDeath(died, 0);
                    binder = service;
                    binderDeath = died;
                    remote = new Messenger(service);
                } catch (RemoteException | RuntimeException invalid) {
                    replies.offer(new Reply(-1, DEAD, null));
                }
                connected.countDown();
            }
            @Override public void onServiceDisconnected(final ComponentName name) { die(); }
            @Override public void onBindingDied(final ComponentName name) { die(); }
            @Override public void onNullBinding(final ComponentName name) { die(); }
            private void die() {
                replies.offer(new Reply(-1, DEAD, null));
                connected.countDown();
            }
        };
        try {
            bound = context.bindService(
                    new Intent(context, KnowledgeE5LocalInferenceService.class),
                    connection, Context.BIND_AUTO_CREATE);
        } catch (RuntimeException unavailable) {
            throw new IOException("E5 worker binding unavailable", unavailable);
        }
        if (!bound) throw new IOException("E5 worker binding refused");
        try {
            if (!connected.await(BIND_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    || remote == null || closed) {
                throw new IOException("E5 worker binding timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("E5 worker binding cancelled");
        }
    }

    private boolean onReply(final Message message) {
        if (closed) return true;
        if (message.what == KnowledgeE5LocalProtocol.READY
                || message.what == KnowledgeE5LocalProtocol.FAILED
                || message.what == KnowledgeE5LocalProtocol.VECTOR) {
            float[] values = null;
            KnowledgeE5LocalProtocol.Memory memory = null;
            if (message.what == KnowledgeE5LocalProtocol.VECTOR) {
                try {
                    values = message.getData().getFloatArray(KnowledgeE5LocalProtocol.EMBEDDING);
                } catch (RuntimeException invalid) {
                    // Force a failed request; never use malformed Binder data.
                }
            }
            if (message.what == KnowledgeE5LocalProtocol.READY
                    || message.what == KnowledgeE5LocalProtocol.VECTOR) {
                try {
                    final Bundle data = message.getData();
                    final KnowledgeE5LocalProtocol.Memory snapshot =
                            new KnowledgeE5LocalProtocol.Memory(
                                    data.getLong(KnowledgeE5LocalProtocol.PSS_BEFORE_KIB, -1L),
                                    data.getLong(KnowledgeE5LocalProtocol.PSS_CURRENT_KIB, -1L),
                                    data.getLong(KnowledgeE5LocalProtocol.RSS_HIGH_WATER_KIB, -1L));
                    if (snapshot.valid()) memory = snapshot;
                } catch (RuntimeException invalid) {
                    // Diagnostics never make an otherwise valid vector unsafe.
                }
            }
            replies.offer(new Reply(message.arg1, message.what, values, memory));
        }
        return true;
    }

    private Reply receive(final int expected, final long timeout)
            throws InterruptedException, IOException {
        final Reply response = replies.poll(timeout, TimeUnit.MILLISECONDS);
        if (response == null || closed || response.id != expected || response.type == DEAD) {
            throw new IOException("E5 isolated execution failed or timed out");
        }
        return response;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        openedEvidence = null;
        openMemory = null;
        lastMemory = null;
        replies.offer(new Reply(-1, DEAD, null));
        final Messenger worker = remote;
        remote = null;
        if (worker != null) {
            try { worker.send(Message.obtain(null, KnowledgeE5LocalProtocol.CANCEL)); }
            catch (RemoteException ignored) { }
        }
        closePipe(writer);
        writer = null;
        final Thread sending = sender;
        sender = null;
        if (sending != null) sending.interrupt();
        if (binder != null && binderDeath != null) binder.unlinkToDeath(binderDeath, 0);
        binder = null;
        binderDeath = null;
        if (bound) {
            try { context.unbindService(connection); }
            catch (RuntimeException ignored) { }
            bound = false;
        }
        connected.countDown();
    }

    private static void closePipe(final ParcelFileDescriptor fd) {
        if (fd != null) try { fd.close(); } catch (IOException ignored) { }
    }
}
