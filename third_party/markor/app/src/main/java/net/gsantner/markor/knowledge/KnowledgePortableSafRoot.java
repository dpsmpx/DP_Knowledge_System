/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.IOException;

/** Strict first-version SAF mapping. Unknown providers and removable volumes
 * are intentionally not inferred from display names or URI text.
 */
final class KnowledgePortableSafRoot {
    private static final String PROVIDER = "com.android.externalstorage.documents";

    private KnowledgePortableSafRoot() { }

    static File requireSelectedRoot(final Context context, final Uri tree,
            final File selectedRoot) throws IOException {
        if (context == null || tree == null || !"content".equals(tree.getScheme())
                || !PROVIDER.equals(tree.getAuthority()) || !DocumentsContract.isTreeUri(tree)
                || tree.getQuery() != null || tree.getFragment() != null) {
            throw new IOException("Unsupported portable journal SAF destination");
        }
        try {
            // Accept the bare tree URI only, never a document nested under it.
            if (tree.getPathSegments().size() != 2
                    || !"tree".equals(tree.getPathSegments().get(0))) {
                throw new IOException("Select the notebook directory itself");
            }
            final File root = resolvePrimary(Environment.getExternalStorageDirectory(),
                    DocumentsContract.getTreeDocumentId(tree), selectedRoot);
            final DocumentFile document = DocumentFile.fromTreeUri(context, tree);
            if (document == null || !document.isDirectory() || !document.canRead()
                    || !document.canWrite() || !root.canRead()) {
                throw new IOException("Notebook directory is inaccessible");
            }
            return root;
        } catch (IllegalArgumentException | SecurityException invalid) {
            throw new IOException("Cannot verify SAF notebook destination", invalid);
        }
    }

    static File resolvePrimary(final File primaryStorage, final String treeId,
            final File selectedRoot) throws IOException {
        if (primaryStorage == null || treeId == null || !treeId.startsWith("primary:")) {
            throw new IOException("Only primary local storage is supported");
        }
        final String relative = treeId.substring("primary:".length());
        if (relative.isEmpty() || relative.indexOf(':') >= 0
                || relative.indexOf((char) 92) >= 0) {
            throw new IOException("Choose a specific notebook directory");
        }
        for (String segment : relative.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IOException("Unsafe notebook path");
            }
            for (int i = 0; i < segment.length(); i++) {
                if (Character.isISOControl(segment.charAt(i))) {
                    throw new IOException("Unsafe notebook path");
                }
            }
        }
        final File base = primaryStorage.getCanonicalFile();
        final File candidate = new File(base, relative);
        final File canonical = candidate.getCanonicalFile();
        if (!base.isDirectory() || !canonical.equals(candidate)
                || !canonical.getPath().startsWith(base.getPath() + File.separator)
                || !canonical.isDirectory()
                || !KnowledgeVaultBinding.matches(canonical, selectedRoot)) {
            throw new IOException("SAF directory does not match the selected notebook");
        }
        return canonical;
    }
}
