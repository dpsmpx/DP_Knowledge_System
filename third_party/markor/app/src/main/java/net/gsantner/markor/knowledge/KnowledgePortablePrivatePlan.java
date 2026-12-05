/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only v2 private payload mapping. No fallback volumes, no preference
 * writes, no SQLite activation. Byte equality is not DB consistency. */
final class KnowledgePortablePrivatePlan {
    interface Roots {
        File root(String prefix);
    }

    static final class Item {
        final KnowledgeMigrationPackage.Entry entry;
        final File target;
        final KnowledgePortableNotebookPlan.Status status;
        final boolean databaseDeferred;
        final KnowledgePortableDatabasePlan.Header databaseHeader;
        Item(final KnowledgeMigrationPackage.Entry entry, final File target,
                final KnowledgePortableNotebookPlan.Status status,
                final KnowledgePortableDatabasePlan.Header databaseHeader, final boolean sidecarBase) {
            this.entry = entry;
            this.target = target;
            this.status = status;
            this.databaseHeader = databaseHeader;
            this.databaseDeferred = KnowledgePortableRestorePolicy.deferredDatabase(entry.path)
                    || databaseHeader != KnowledgePortableDatabasePlan.Header.OTHER || sidecarBase;
        }
    }

    final int missing, identical, conflicts, databaseFiles;
    final int settingsGroups, settingsEntries, portableSettingsEntries, deferredSettingsEntries;
    private final String settingsSha;
    final List<Item> items;
    final KnowledgePortableDatabasePlan databasePlan;

    private KnowledgePortablePrivatePlan(final List<Item> items, final int databaseFiles,
            final KnowledgeMigrationPackage.Verified verified, final String settingsSha) {
        this.items = Collections.unmodifiableList(new ArrayList<>(items));
        this.databasePlan = KnowledgePortableDatabasePlan.inspect(this.items);
        this.databaseFiles = databaseFiles;
        this.settingsGroups = verified.settingsGroups;
        this.settingsEntries = verified.settingsEntries;
        this.portableSettingsEntries = verified.portableSettingsEntries;
        this.deferredSettingsEntries = settingsEntries - portableSettingsEntries;
        this.settingsSha = settingsSha;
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

    static KnowledgePortablePrivatePlan inspect(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final File notebook,
            final KnowledgeWorkspaceOperations.Access access) throws IOException {
        return inspect(verified, notebook, prefix -> {
            switch (prefix) {
                case "files": return context.getFilesDir();
                case "nobackup": return context.getNoBackupFilesDir();
                case "trained": return new File(context.getFilesDir(), KnowledgeMigrationInventory.TRAINED_DIR);
                case "databases": return context.getDatabasePath("dpks-migration-probe.db").getParentFile();
                default:
                    if (!prefix.matches("external/vol[0-9]{1,2}")) return null;
                    final int index = Integer.parseInt(prefix.substring("external/vol".length()));
                    final File[] volumes = context.getExternalFilesDirs(null);
                    return volumes != null && index < volumes.length ? volumes[index] : null;
            }
        }, access);
    }

    static KnowledgePortablePrivatePlan inspect(final KnowledgeMigrationPackage.Verified verified,
            final File notebook, final Roots roots, final KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        if (verified == null || !KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)
                || verified.settingsGroups < 0 || verified.settingsEntries < 0
                || verified.portableSettingsEntries < 0
                || verified.portableSettingsEntries > verified.settingsEntries
                || notebook == null || roots == null) {
            throw new IOException("Authenticated portable settings and notebook required");
        }
        final File notebookRoot = notebook.getCanonicalFile();
        final Map<File, KnowledgeMigrationPackage.Entry> mapped = new HashMap<>();
        final Map<File, Set<String>> listings = new HashMap<>();
        final List<Item> items = new ArrayList<>();
        String settingsSha = null;
        int databaseFiles = 0;
        final Set<String> sidecarBases = KnowledgePortableDatabasePlan.sidecarBases(verified);
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            check(access);
            if (!KnowledgeMigrationPackage.validPath(entry.path)) throw new IOException("Invalid payload path");
            if (entry.path.startsWith("notebook/") || entry.path.startsWith("standalone/")
                    || KnowledgeMigrationPackage.PORTABLE_JOURNAL.equals(entry.path)) continue;
            if (verified.dailyBackup) throw new IOException("Unexpected daily backup private payload");
            if (KnowledgeMigrationPackage.PREFS.equals(entry.path)) {
                if (settingsSha != null || !"encrypted".equals(entry.kind)
                        || !KnowledgePortableNotebookPlan.matches(verified.stagedFile(entry), entry, access)) {
                    throw new IOException("Portable settings changed");
                }
                settingsSha = entry.sha256;
                continue;
            }
            KnowledgeWorkspaceMigrationGuard.requirePortablePath(entry.path);
            final String legacy = "nobackup/" + KnowledgeWorkspaceRoute.LEGACY;
            if (entry.path.equals(legacy) || entry.path.startsWith(legacy + "/")) {
                throw new IOException("Raw legacy data cannot be mapped");
            }
            final int split = entry.path.startsWith("external/")
                    ? entry.path.indexOf('/', "external/".length()) : entry.path.indexOf('/');
            if (split < 0) throw new IOException("Unsupported private payload");
            final String prefix = entry.path.substring(0, split);
            final String relative = entry.path.substring(split + 1);
            final File root = roots.root(prefix);
            if (root == null || !root.isAbsolute() || !root.equals(root.getCanonicalFile())) {
                throw new IOException("Private payload root unavailable or redirected");
            }
            final File target = new File(root, relative);
            if (!target.equals(target.getCanonicalFile()) || overlaps(notebookRoot, target)) {
                throw new IOException("Private payload target overlaps notebook or is redirected");
            }
            if (mapped.put(target, entry) != null) throw new IOException("Duplicate private payload destination");
            if (!KnowledgePortableNotebookPlan.matches(verified.stagedFile(entry), entry, access)) {
                throw new IOException("Staged private payload changed");
            }
            // The configured root may not exist (trained models or databases).
            // Walk from its nearest existing directory without creating it.
            File ancestor = root;
            while (ancestor != null && !ancestor.exists()) ancestor = ancestor.getParentFile();
            if (ancestor == null || !ancestor.isDirectory()
                    || !ancestor.equals(ancestor.getCanonicalFile())) {
                throw new IOException("Private payload parent unavailable");
            }
            final String fromAncestor = target.getPath().substring(ancestor.getPath().length() + 1);
            final KnowledgePortableNotebookPlan.Status status =
                    KnowledgePortableNotebookPlan.inspectTarget(ancestor, fromAncestor, entry, listings, access);
            final KnowledgePortableDatabasePlan.Header header =
                    KnowledgePortableDatabasePlan.header(verified.stagedFile(entry), entry.bytes);
            final Item item = new Item(entry, target, status, header, sidecarBases.contains(entry.path));
            items.add(item);
            if (item.databaseDeferred) databaseFiles++;
        }
        if (verified.dailyBackup) {
            if (settingsSha != null || verified.settingsGroups != 0 || verified.settingsEntries != 0
                    || verified.portableSettingsEntries != 0 || !items.isEmpty())
                throw new IOException("Daily restore has no private settings");
            settingsSha = "daily-backup-no-settings";
        } else if (settingsSha == null) throw new IOException("Missing authenticated portable settings");
        for (File target : mapped.keySet()) {
            check(access);
            for (File parent = target.getParentFile(); parent != null; parent = parent.getParentFile()) {
                if (mapped.containsKey(parent)) throw new IOException("Private file/directory collision");
            }
        }
        items.sort((x, y) -> x.target.getPath().compareTo(y.target.getPath()));
        check(access);
        return new KnowledgePortablePrivatePlan(items, databaseFiles, verified, settingsSha);
    }

    private static boolean overlaps(final File a, final File b) {
        return a.equals(b) || a.getPath().startsWith(b.getPath() + File.separator)
                || b.getPath().startsWith(a.getPath() + File.separator);
    }

    void requireUnchanged(final KnowledgePortablePrivatePlan current) throws IOException {
        requireCompatible(current, false);
    }

    /** Deferred database payloads must not change as a result of this phase. */
    void requireCompatible(final KnowledgePortablePrivatePlan current, final boolean installing) throws IOException {
        if (current == null || items.size() != current.items.size()
                || !settingsSha.equals(current.settingsSha) || settingsGroups != current.settingsGroups
                || settingsEntries != current.settingsEntries || databaseFiles != current.databaseFiles
                || portableSettingsEntries != current.portableSettingsEntries) {
            throw new IOException("Private restore plan changed");
        }
        databasePlan.requireUnchanged(current.databasePlan);
        for (int i = 0; i < items.size(); i++) {
            final Item a = items.get(i), b = current.items.get(i);
            if (!a.target.equals(b.target) || !a.entry.path.equals(b.entry.path)
                    || a.entry.bytes != b.entry.bytes || !a.entry.sha256.equals(b.entry.sha256)
                    || (a.status != b.status && !(installing && !a.databaseDeferred
                            && a.status == KnowledgePortableNotebookPlan.Status.MISSING
                            && b.status == KnowledgePortableNotebookPlan.Status.IDENTICAL))
                    || a.databaseHeader != b.databaseHeader || a.databaseDeferred != b.databaseDeferred) throw new IOException("Private restore plan changed");
        }
    }

    private static void check(final KnowledgeWorkspaceOperations.Access access) throws IOException {
        if (Thread.currentThread().isInterrupted() || access == null || !access.allowed()) {
            throw new IOException("Private payload inspection cancelled");
        }
    }
}
