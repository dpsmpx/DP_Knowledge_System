/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import java.io.IOException;

/** Upstream Markor flavor intentionally does not bundle an E5 native runtime. */
final class KnowledgeE5LocalClient implements AutoCloseable {
    KnowledgeE5LocalClient(final Context owner) { }
    static boolean available() { return false; }
    KnowledgeModelPackageStore.E5AuditedMetadata openedEvidence() { return null; }
    KnowledgeE5LocalProtocol.Memory openMemory() { return null; }
    KnowledgeE5LocalProtocol.Memory lastMemory() { return null; }
    boolean isClosed() { return true; }
    String open(final KnowledgeModelPackageStore packages,
                final KnowledgeModelFiles.Entry entry) throws IOException {
        throw new IOException("DPKS E5 runtime is not available in this flavor");
    }
    float[] embed(final KnowledgeEmbeddingTensorContract.Inputs tokens) throws IOException {
        throw new IOException("DPKS E5 runtime is not available in this flavor");
    }
    @Override public void close() { }
}
