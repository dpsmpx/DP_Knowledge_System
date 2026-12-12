/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/** Exclusive publication on Android API 24+, including primary storage.
 * No rename-overwrite fallback. Interrupted writes may leave partial files;
 * these become conflicts, never automatically removed or overwritten. */
final class KnowledgePortableFileInstall {
    interface ExclusiveWriter {
        void write(File target, Copy copy) throws IOException;
    }
    interface Copy {
        void to(OutputStream output) throws IOException;
    }

    private KnowledgePortableFileInstall() { }

    static boolean install(final File source, final File target,
            final KnowledgeMigrationPackage.Entry entry, final KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        return install(source, target, entry, access, KnowledgePortableFileInstall::writeExclusive);
    }

    static boolean install(final File source, final File target,
            final KnowledgeMigrationPackage.Entry entry, final KnowledgeWorkspaceOperations.Access access,
            final ExclusiveWriter writer) throws IOException {
        check(access);
        if (!KnowledgePortableNotebookPlan.matches(source, entry, access)) {
            throw new IOException("Staged restore payload changed");
        }
        requireCanonical(target);
        if (target.exists()) {
            if (KnowledgePortableNotebookPlan.matches(target, entry, access)) return false;
            throw new IOException("Restore destination conflict");
        }
        ensureDirectory(target.getParentFile(), access);
        requireCanonical(target);
        check(access);
        // O_EXCL is the authority for absence, not the preceding exists check.
        // Never retry with an ordinary truncating open, even on unsupported FS.
        writer.write(target, output -> {
            try (FileInputStream input = new FileInputStream(source)) {
                final byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int n;
                while ((n = input.read(buffer)) != -1) {
                    check(access);
                    if (n > entry.bytes - total) throw new IOException("Staged payload grew");
                    output.write(buffer, 0, n);
                    total += n;
                }
                if (total != entry.bytes) throw new IOException("Staged payload truncated");
            }
            check(access);
        });
        if (!KnowledgePortableNotebookPlan.matches(target, entry, access)
                || !KnowledgePortableNotebookPlan.matches(source, entry, access)) {
            throw new IOException("Restore readback failed; destination retained for inspection");
        }
        return true;
    }

    private static void writeExclusive(final File target, final Copy copy) throws IOException {
        final FileDescriptor fd;
        try {
            fd = Os.open(target.getAbsolutePath(), OsConstants.O_WRONLY | OsConstants.O_CREAT
                    | OsConstants.O_EXCL | OsConstants.O_NOFOLLOW, 0600);
        } catch (ErrnoException failure) {
            throw new IOException("Exclusive restore creation failed", failure);
        }
        // FileOutputStream(FileDescriptor) does not own the supplied descriptor
        // on Android. The Os.open owner closes it explicitly.
        try {
            try (FileOutputStream stream = new FileOutputStream(fd)) {
                copy.to(stream);
                stream.flush();
                fd.sync();
            }
        } finally {
            try {
                Os.close(fd);
            } catch (ErrnoException failure) {
                throw new IOException("Restore descriptor close failed", failure);
            }
        }
    }

    private static void ensureDirectory(final File directory,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        check(access);
        requireCanonical(directory);
        if (directory.isDirectory()) return;
        if (directory.exists()) throw new IOException("Restore parent conflict");
        final File parent = directory.getParentFile();
        if (parent == null) throw new IOException("Restore parent unavailable");
        ensureDirectory(parent, access);
        final String[] names = parent.list();
        if (names == null || Arrays.asList(names).contains(directory.getName())) {
            throw new IOException("Restore parent changed or redirected");
        }
        check(access);
        if (!directory.mkdir() && !directory.isDirectory()) {
            throw new IOException("Could not create restore directory");
        }
        requireCanonical(directory);
        if (!directory.isDirectory()) throw new IOException("Restore parent changed");
    }

    private static void requireCanonical(final File file) throws IOException {
        if (file == null || !file.isAbsolute() || !file.equals(file.getCanonicalFile())) {
            throw new IOException("Redirected restore path");
        }
    }

    private static void check(final KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed()) {
            throw new IOException("Restore file publication cancelled");
        }
    }
}
