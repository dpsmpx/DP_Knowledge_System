/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.system.ErrnoException;
import android.system.Os;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;

/** Private staging and per-authorization retention. Never prune another grant. */
final class KnowledgeDailyBackupFiles {
    static final String DIRECTORY = "dpks-daily-backups-v1";
    private static final String FINAL = "DPKS_daily_[0-9]{13,17}_[0-9a-f-]{36}\\.dpksb";
    private KnowledgeDailyBackupFiles() { }

    private static File directory(File parent, String name) throws IOException {
        File root = parent.getCanonicalFile(), child = new File(root, name);
        if (!root.isDirectory() || !child.equals(child.getCanonicalFile())
                || (!child.isDirectory() && !child.mkdir()) || !child.isDirectory()
                || !child.equals(child.getCanonicalFile())) throw new IOException("Backup directory unavailable");
        return child;
    }

    static File staging(File cache) throws IOException {
        requireMonitor();
        File stage = directory(cache, "dpks-scoped-backup-stage-v1");
        clean(stage, "dpks-backup-.*\\.partial|\\.dpks-verified-.*\\.zip");
        return stage;
    }

    static File destination(File base, String grant) throws IOException {
        requireMonitor();
        KnowledgeBackupScope.decode(grant);
        String[] fields = grant.split(":", -1);
        File generation = directory(directory(directory(base, DIRECTORY), fields[1]), fields[3]);
        clean(generation, "dpks-copy-.*\\.partial");
        return generation;
    }

    private static void clean(File directory, String pattern) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("Private backup inventory unavailable");
        for (File file : files) {
            if (file.getName().matches(pattern)
                    && (!file.equals(file.getCanonicalFile()) || !file.isFile() || !file.delete()))
                throw new IOException("Backup staging cleanup failed");
        }
    }

    static File copyVerified(File ciphertext, File destination, KnowledgeWorkspaceOperations.Access access)
            throws Exception {
        requireMonitor();
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (!ciphertext.isFile() || !ciphertext.equals(ciphertext.getCanonicalFile())
                || ciphertext.length() == 0 || !destination.equals(destination.getCanonicalFile())
                || !destination.isDirectory()) throw new IOException("Invalid backup input");
        long length = ciphertext.length();
        File tmp = File.createTempFile("dpks-copy-", ".partial", destination);
        boolean keep = false;
        try {
            MessageDigest expected = MessageDigest.getInstance("SHA-256");
            long count = 0;
            byte[] block = new byte[65536];
            try (FileInputStream in = new FileInputStream(ciphertext);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                int n;
                while ((n = in.read(block)) != -1) {
                    KnowledgeWorkspaceOperations.requireReadAccess(access);
                    if (n > length - count) throw new IOException("Ciphertext changed");
                    expected.update(block, 0, n);
                    out.write(block, 0, n);
                    count += n;
                }
                out.flush();
                out.getFD().sync();
            }
            if (count != length || ciphertext.length() != length || tmp.length() != length)
                throw new IOException("Backup copy length mismatch");
            MessageDigest actual = MessageDigest.getInstance("SHA-256");
            count = 0;
            try (FileInputStream in = new FileInputStream(tmp)) {
                int n;
                while ((n = in.read(block)) != -1) {
                    KnowledgeWorkspaceOperations.requireReadAccess(access);
                    if (n > length - count) throw new IOException("Backup readback changed");
                    actual.update(block, 0, n);
                    count += n;
                }
            }
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            if (count != length || !MessageDigest.isEqual(expected.digest(), actual.digest()))
                throw new IOException("Backup readback mismatch");
            keep = true;
            return tmp;
        } finally { if (!keep) tmp.delete(); }
    }

    interface Link { void create(File temporary, File permanent) throws IOException; }

    static File publish(File temporary, KnowledgeWorkspaceOperations.Access access) throws IOException {
        return publish(temporary, access, (from, to) -> {
            try { Os.link(from.getAbsolutePath(), to.getAbsolutePath()); }
            catch (ErrnoException failure) { throw new IOException("Exclusive publication failed", failure); }
        });
    }

    static File publish(File temporary, KnowledgeWorkspaceOperations.Access access, Link link) throws IOException {
        requireMonitor();
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        if (temporary == null || !temporary.isFile() || !temporary.equals(temporary.getCanonicalFile())
                || !temporary.getName().matches("dpks-copy-.*\\.partial"))
            throw new IOException("Invalid backup staging file");
        File permanent = new File(temporary.getParentFile(),
                "DPKS_daily_" + System.currentTimeMillis() + "_" + UUID.randomUUID() + ".dpksb");
        if (permanent.exists()) throw new IOException("Backup name collision");
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        link.create(temporary, permanent);
        return permanent;
    }

    static void retain(File latest) throws IOException {
        requireMonitor();
        if (latest == null || !latest.isFile() || !latest.equals(latest.getCanonicalFile())
                || !latest.getName().matches(FINAL)) throw new IOException("No verified replacement");
        File[] files = latest.getParentFile().listFiles((dir, name) -> name.matches(FINAL));
        if (files == null) throw new IOException("Backup inventory unavailable");
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        int retained = 1;
        for (File file : files) {
            if (file.equals(latest) || !file.isFile() || !file.equals(file.getCanonicalFile())) continue;
            if (retained++ >= 3 && !file.delete()) throw new IOException("Old backup retained");
        }
    }

    private static void requireMonitor() throws IOException {
        if (!KnowledgeWorkspaceOperations.isHeldByCurrentThread())
            throw new IOException("Backup files require workspace monitor");
    }
}
