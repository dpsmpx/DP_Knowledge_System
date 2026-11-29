/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import com.chaquo.python.Python;
import com.chaquo.python.PyObject;
import com.chaquo.python.android.AndroidPlatform;

import java.io.File;
import java.io.IOException;

/**
 * Explicit, synchronous Android SentencePiece adapter for pinned E5 sidecars.
 * Caller must run off the UI thread, with a manually staged, SHA-pinned file.
 * This adapter does not make model weights or full ONNX inference runnable.
 */
final class KnowledgeE5SentencePiece {
    private KnowledgeE5SentencePiece() { }

    /** One immutable tokenizer snapshot per manual E5 indexing/query job. */
    static final class Session implements AutoCloseable {
        private PyObject nativeTokenizer;

        private Session(final PyObject checked) { nativeTokenizer = checked; }

        /** Null means this one passage exceeds 512 tokens, never silent truncation. */
        KnowledgeEmbeddingTensorContract.Inputs tryEncode(
                final KnowledgeE5Text.Purpose purpose, final String text) throws IOException {
            if (nativeTokenizer == null) throw new IOException("E5 tokenizer session closed");
            final String prepared = KnowledgeE5Text.prepare(purpose, text);
            try {
                final int[] ids = nativeTokenizer.callAttr("try_encode", prepared)
                        .toJava(int[].class);
                if (ids == null) throw new IOException("E5 tokenizer returned no tokens");
                if (ids.length == 0) return null;
                final int[] mask = new int[ids.length];
                java.util.Arrays.fill(mask, 1);
                return KnowledgeEmbeddingTensorContract.fromTokenizer(
                        ids, mask, 1, 0, 2, false);
            } catch (RuntimeException invalid) {
                throw new IOException("Native E5 tokenizer refused text or session", invalid);
            }
        }

        KnowledgeEmbeddingTensorContract.Inputs encode(
                final KnowledgeE5Text.Purpose purpose, final String text) throws IOException {
            final KnowledgeEmbeddingTensorContract.Inputs result = tryEncode(purpose, text);
            if (result == null) throw new IOException("E5 passage exceeds 512 tokens");
            return result;
        }

        @Override public void close() { nativeTokenizer = null; }
    }

    static Session open(final Context context, final File tokenizerFile,
                        final long expectedBytes, final String pinnedSha256) throws IOException {
        if (context == null || tokenizerFile == null || pinnedSha256 == null
                || !pinnedSha256.matches("[0-9a-f]{64}")
                || expectedBytes < 16 || expectedBytes > KnowledgeSentencePieceProbe.MAX_BYTES
                || !tokenizerFile.isFile() || tokenizerFile.length() != expectedBytes) {
            throw new IOException("E5 tokenizer requires a pinned local SentencePiece model");
        }
        final KnowledgeSentencePieceProbe.Result metadata =
                KnowledgeSentencePieceProbe.inspect(tokenizerFile, expectedBytes);
        if (!metadata.looksLikeBpe() || metadata.unknownPieceId != 0
                || metadata.bosPieceId != 1 || metadata.eosPieceId != 2
                || metadata.padPieceId != -1) {
            throw new IOException("Incompatible E5 SentencePiece model metadata");
        }
        try {
            synchronized (Python.class) {
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(context.getApplicationContext()));
                }
            }
            return new Session(Python.getInstance().getModule("ksys_e5_tokenizer")
                    .callAttr("open_session", tokenizerFile.getAbsolutePath(),
                            expectedBytes, pinnedSha256));
        } catch (RuntimeException invalid) {
            throw new IOException("Native E5 SentencePiece tokenizer unavailable", invalid);
        }
    }

    static KnowledgeEmbeddingTensorContract.Inputs encode(
            final Context context, final File tokenizerFile, final long expectedBytes,
            final String pinnedSha256, final KnowledgeE5Text.Purpose purpose,
            final String originalText) throws IOException {
        try (Session session = open(context, tokenizerFile, expectedBytes, pinnedSha256)) {
            return session.encode(purpose, originalText);
        }
    }
}
