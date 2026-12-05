/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Read-only inventory of published encrypted copies for exactly one root.
 * Older authorization generations remain accessible after disabling scheduling.
 * Export copies ciphertext, not decrypted ZIP or password. */
final class KnowledgeDailyBackupExport {
    private static final int MAX_ITEMS = 1000;
    private static final long MAX_CIPHER_BYTES = KnowledgePortableArchive.MAX_ARCHIVE_BYTES + 16L * 1024 * 1024;
    private static final String GENERATION = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private KnowledgeDailyBackupExport() { }

    static final class Item {
        final String rootKey, generation, name;
        final long bytes, created, modified;
        private Item(String rootKey, String generation, File file) {
            this.rootKey = rootKey;
            this.generation = generation;
            name = file.getName();
            bytes = file.length();
            created = Long.parseLong(name.split("_", -1)[2]);
            modified = file.lastModified();
        }
    }

    static final class Seal {
        final Item item;
        private final byte[] sha;
        private Seal(Item item, byte[] sha) { this.item = item; this.sha = sha.clone(); }
    }

    private static void check(KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (!KnowledgeWorkspaceOperations.isHeldByCurrentThread())
            throw new IOException("Backup export requires workspace monitor");
        KnowledgeWorkspaceOperations.requireReadAccess(access);
    }

    private static File child(File parent, String name) throws IOException {
        File file = new File(parent, name);
        if (!file.equals(file.getCanonicalFile())) throw new IOException("Redirected backup path");
        return file;
    }

    private static File scoped(File base, String rootKey) throws IOException {
        if (!rootKey.matches("[0-9a-f]{64}")) throw new IOException("Invalid root key");
        return child(child(base.getCanonicalFile(), KnowledgeDailyBackupFiles.DIRECTORY), rootKey);
    }

    static List<Item> list(File base, File root, KnowledgeWorkspaceOperations.Access access) throws IOException {
        check(access);
        String key = KnowledgeWorkspaceRoute.rootKey(root);
        File directory = scoped(base, key);
        List<Item> result = new ArrayList<>();
        if (!directory.exists()) return result;
        File[] generations = directory.listFiles();
        if (generations == null || generations.length > MAX_ITEMS) throw new IOException("Backup inventory unavailable or excessive");
        for (File generation : generations) {
            check(access);
            if (!generation.getName().matches(GENERATION)) continue;
            if (!generation.equals(generation.getCanonicalFile()) || !generation.isDirectory())
                throw new IOException("Redirected backup generation");
            File[] files = generation.listFiles();
            if (files == null || files.length > MAX_ITEMS) throw new IOException("Backup inventory unavailable or excessive");
            for (File file : files) {
                check(access);
                if (!file.getName().matches(KnowledgeDailyBackupFiles.FINAL)) continue;
                if (!file.equals(file.getCanonicalFile()) || !file.isFile()
                        || file.length() < 1 || file.length() > MAX_CIPHER_BYTES || result.size() >= MAX_ITEMS)
                    throw new IOException("Invalid backup inventory item");
                result.add(new Item(key, generation.getName(), file));
            }
        }
        result.sort(Comparator.comparingLong((Item i) -> i.created).reversed().thenComparing(i -> i.name));
        check(access);
        return result;
    }

    private static File resolve(File base, File root, Item item, KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        check(access);
        if (item == null || !item.rootKey.equals(KnowledgeWorkspaceRoute.rootKey(root))
                || !item.generation.matches(GENERATION) || !item.name.matches(KnowledgeDailyBackupFiles.FINAL))
            throw new IOException("Backup selection changed");
        File file = child(child(scoped(base, item.rootKey), item.generation), item.name);
        if (!file.isFile() || file.length() != item.bytes || file.lastModified() != item.modified
                || item.bytes < 1 || item.bytes > MAX_CIPHER_BYTES)
            throw new IOException("Backup changed or expired");
        return file;
    }

    static Seal seal(File base, File root, Item item, KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        File file = resolve(base, root, item, access);
        byte[] digest = stream(file, item.bytes, null, access);
        resolve(base, root, item, access);
        return new Seal(item, digest);
    }

    static void export(File base, File root, Seal seal, KnowledgeJournalExportWriter.Destination destination,
                       KnowledgeWorkspaceOperations.Access access) throws Exception {
        if (seal == null) throw new IOException("Backup approval unavailable");
        File file = resolve(base, root, seal.item, access);
        if (!MessageDigest.isEqual(seal.sha, stream(file, seal.item.bytes, null, access)))
            throw new IOException("Backup changed after approval");
        KnowledgePortableExportDestination.writeAndVerify(destination, access, output -> {
            if (!MessageDigest.isEqual(seal.sha, stream(file, seal.item.bytes, output, access)))
                throw new IOException("Backup changed during export");
        });
        resolve(base, root, seal.item, access);
    }

    /** Explicit single-copy deletion; never touches a different root, generation,
     * partial, schedule, journal or provider document. Seal must precede approval. */
    static void delete(File base, File root, Seal seal, KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        if (seal == null) throw new IOException("Backup deletion approval unavailable");
        File file = resolve(base, root, seal.item, access);
        if (!MessageDigest.isEqual(seal.sha, stream(file, seal.item.bytes, null, access)))
            throw new IOException("Backup changed after approval");
        file = resolve(base, root, seal.item, access);
        check(access);
        if (!file.delete()) throw new IOException("Backup deletion failed");
    }

    private static byte[] stream(File file, long length, OutputStream output,
                                 KnowledgeWorkspaceOperations.Access access) throws IOException {
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IOException("SHA-256 unavailable", impossible); }
        long count = 0;
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] block = new byte[65536];
            int n;
            while ((n = input.read(block)) != -1) {
                check(access);
                if (n > length - count) throw new IOException("Backup size changed");
                digest.update(block, 0, n);
                if (output != null) output.write(block, 0, n);
                count += n;
            }
        }
        check(access);
        if (count != length) throw new IOException("Backup truncated");
        return digest.digest();
    }
}
