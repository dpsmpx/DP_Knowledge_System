/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only, authenticated notebook/standalone destination plan for v2.
 * Exact matches can be retained; conflicts are never treated as successful
 * restores. No assertion is made about extra local files or historical source
 * seals, and no global app data or settings are installed here.
 */
final class KnowledgePortableNotebookPlan {
    enum Status { MISSING, IDENTICAL, CONFLICT }

    static final class Item {
        final KnowledgeMigrationPackage.Entry entry;
        final String relative;
        final Status status;

        Item(final KnowledgeMigrationPackage.Entry entry, final String relative, final Status status) {
            this.entry = entry;
            this.relative = relative;
            this.status = status;
        }
    }

    final int missing;
    final int identical;
    final int conflicts;
    final List<Item> items;

    private KnowledgePortableNotebookPlan(final List<Item> items) {
        this.items = Collections.unmodifiableList(new ArrayList<>(items));
        int missing = 0, identical = 0, conflicts = 0;
        for (Item item : items) {
            switch (item.status) {
                case MISSING: missing++; break;
                case IDENTICAL: identical++; break;
                case CONFLICT: conflicts++; break;
            }
        }
        this.missing = missing;
        this.identical = identical;
        this.conflicts = conflicts;
    }

    static KnowledgePortableNotebookPlan inspect(final KnowledgeMigrationPackage.Verified verified,
            final File selectedRoot, final KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)
                || selectedRoot == null || !selectedRoot.isDirectory()
                || !selectedRoot.equals(selectedRoot.getCanonicalFile())) {
            throw new IOException("Portable notebook root unavailable");
        }
        final Map<String, KnowledgeMigrationPackage.Entry> mapped = new HashMap<>();
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            check(access);
            final String relative = relativePath(entry.path);
            if (relative == null) continue;
            if (mapped.put(relative, entry) != null) {
                throw new IOException("Duplicate portable notebook destination");
            }
        }
        final List<String> names = new ArrayList<>(mapped.keySet());
        Collections.sort(names);
        final Map<File, Set<String>> listings = new HashMap<>();
        final List<Item> items = new ArrayList<>();
        for (String relative : names) {
            check(access);
            // Reject a package that maps both a directory and a file to one path.
            for (int separator = relative.indexOf('/'); separator >= 0;
                    separator = relative.indexOf('/', separator + 1)) {
                if (mapped.containsKey(relative.substring(0, separator))) {
                    throw new IOException("Portable notebook file/directory collision");
                }
            }
            final KnowledgeMigrationPackage.Entry entry = mapped.get(relative);
            if (!matches(verified.stagedFile(entry), entry, access)) {
                throw new IOException("Staged portable notebook file changed");
            }
            final Status status = inspectTarget(selectedRoot, relative, entry, listings, access);
            items.add(new Item(entry, relative, status));
        }
        check(access);
        return new KnowledgePortableNotebookPlan(items);
    }

    private static String relativePath(final String path) throws IOException {
        if (!KnowledgeMigrationPackage.validPath(path)) throw new IOException("Invalid migration path");
        if (path.startsWith("notebook/")) return path.substring("notebook/".length());
        if (path.startsWith("standalone/")) {
            final String suffix = path.substring("standalone/".length());
            // Only the two exported standalone names and a safe extension.
            if (!suffix.matches("(quicknote|todo)(\\.[A-Za-z0-9]{1,10})?")) {
                throw new IOException("Unsupported standalone note destination");
            }
            return "DPKS-Migrated/" + (suffix.contains(".") ? suffix : suffix + ".md");
        }
        return null;
    }

    static Status inspectTarget(final File root, final String relative,
            final KnowledgeMigrationPackage.Entry entry, final Map<File, Set<String>> listings,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        File current = root;
        final String[] components = relative.split("/");
        for (int i = 0; i < components.length; i++) {
            check(access);
            final File child = new File(current, components[i]);
            if (!child.equals(child.getCanonicalFile())) {
                throw new IOException("Redirected notebook destination");
            }
            if (!child.exists()) {
                Set<String> names = listings.get(current);
                if (names == null) {
                    final String[] children = current.list();
                    if (children == null) throw new IOException("Notebook directory unreadable");
                    names = new HashSet<>(Arrays.asList(children));
                    listings.put(current, names);
                }
                // Refuse dangling links or a file that disappeared mid-scan.
                if (names.contains(components[i]) || child.exists()) {
                    throw new IOException("Notebook destination changed during inspection");
                }
                return Status.MISSING;
            }
            if (i == components.length - 1) {
                return child.isFile() && matches(child, entry, access)
                        ? Status.IDENTICAL : Status.CONFLICT;
            }
            if (!child.isDirectory()) return Status.CONFLICT;
            current = child;
        }
        throw new IOException("Empty notebook destination");
    }

    static boolean matches(final File file, final KnowledgeMigrationPackage.Entry entry,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        check(access);
        if (!file.isFile() || !file.equals(file.getCanonicalFile())
                || file.length() != entry.bytes) return false;
        final long stamp = file.lastModified();
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
        long total = 0;
        try (FileInputStream input = new FileInputStream(file)) {
            final byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                check(access);
                if (count > entry.bytes - total) throw new IOException("Notebook file changed");
                digest.update(buffer, 0, count);
                total += count;
            }
        }
        check(access);
        if (total != entry.bytes || stamp != file.lastModified()
                || file.length() != entry.bytes || !file.equals(file.getCanonicalFile())) {
            throw new IOException("Notebook file changed during verification");
        }
        final StringBuilder hash = new StringBuilder(64);
        for (byte b : digest.digest()) {
            hash.append(Character.forDigit((b >>> 4) & 15, 16));
            hash.append(Character.forDigit(b & 15, 16));
        }
        return entry.sha256.equals(hash.toString());
    }

    void requireUnchanged(final KnowledgePortableNotebookPlan current) throws IOException {
        requireCompatible(current, false);
    }

    /** During a pending install only missing -> identical is permitted. */
    void requireCompatible(final KnowledgePortableNotebookPlan current, final boolean installing) throws IOException {
        if (current == null || items.size() != current.items.size()) {
            throw new IOException("Notebook restore plan changed");
        }
        for (int i = 0; i < items.size(); i++) {
            final Item a = items.get(i);
            final Item b = current.items.get(i);
            if (!a.relative.equals(b.relative) || !a.entry.path.equals(b.entry.path)
                    || a.entry.bytes != b.entry.bytes || !a.entry.sha256.equals(b.entry.sha256)
                    || (a.status != b.status && !(installing && a.status == Status.MISSING
                            && b.status == Status.IDENTICAL))) {
                throw new IOException("Notebook restore plan changed");
            }
        }
    }

    private static void check(final KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed()) {
            throw new IOException("Notebook inspection cancelled");
        }
    }
}
