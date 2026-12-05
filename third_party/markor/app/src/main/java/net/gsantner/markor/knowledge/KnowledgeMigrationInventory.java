/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import net.gsantner.markor.model.AppSettings;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Portable user-state inventory. Excludes downloaded/converted model shelf,
 * ephemeral runtime/cache and derived index, includes user-trained artifacts.
 * A new training backend MUST write its unique weights under the trained root.
 */
public final class KnowledgeMigrationInventory {
    public static final String TRAINED_DIR = "dpks-trained-models-v1";
    private static final String DOWNLOADED_DIR = "dpks-models-v1";
    private static final int MAX_DEPTH = 20;

    private KnowledgeMigrationInventory() { }

    public static List<KnowledgeMigrationPackage.Source> collect(final Context context)
            throws IOException {
        return collect(context, AppSettings.get(context).getNotebookDirectory(), false);
    }

    /** Caller pins the selected root and holds the workspace barrier through export. */
    static List<KnowledgeMigrationPackage.Source> collectPortable(final Context context,
            final File selectedRoot) throws IOException {
        if (!KnowledgeWorkspaceOperations.isHeldByCurrentThread()
                || !KnowledgeVaultBinding.matches(selectedRoot,
                        AppSettings.get(context).getNotebookDirectory())) {
            throw new IOException("Portable inventory requires pinned selected root");
        }
        return collect(context, selectedRoot, true);
    }

    private static List<KnowledgeMigrationPackage.Source> collect(final Context context,
            final File selectedRoot, final boolean portable) throws IOException {
        if (!portable) KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(context.getNoBackupFilesDir());
        final AppSettings settings = AppSettings.get(context);
        final List<KnowledgeMigrationPackage.Source> items = new ArrayList<>();
        final Set<String> seenPaths = new HashSet<>();
        final File notes = selectedRoot;
        if (notes.isDirectory()) walk(notes, "notebook/", "open", items, seenPaths,
                Collections.emptySet());

        final File files = context.getFilesDir();
        final Set<String> skipInternal = new HashSet<>();
        skipInternal.add(DOWNLOADED_DIR);
        skipInternal.add(TRAINED_DIR);
        skipInternal.add("chaquopy"); // Generated Python runtime, not user data.
        skipInternal.add("python");
        final File trained = new File(files, TRAINED_DIR);
        if (trained.isDirectory()) walk(trained, "trained/", "trained", items, seenPaths,
                Collections.emptySet());
        if (files.isDirectory()) walk(files, "files/", "open", items, seenPaths, skipInternal);

        final File noBackup = context.getNoBackupFilesDir();
        final Set<String> derived = new HashSet<>();
        derived.add(KnowledgeDailyBackupFiles.DIRECTORY);
        derived.add(KnowledgeScopedPeerInbox.DIRECTORY);
        derived.add("knowledge_index_v1.sqlite");
        derived.add("knowledge_index_v1.sqlite-wal");
        derived.add("knowledge_index_v1.sqlite-shm");
        derived.add("knowledge_index_v1.sqlite-journal");
        if (portable) {
            derived.add(KnowledgeWorkspaceRoute.LEGACY);
            derived.add(KnowledgeWorkspaceRoute.NAMESPACES);
            derived.add(KnowledgeWorkspaceRoute.OWNER);
        }
        if (noBackup.isDirectory()) walk(noBackup, "nobackup/", "open", items,
                seenPaths, derived);

        final File databases = context.getDatabasePath("dpks-check-only.db").getParentFile();
        if (databases != null && databases.isDirectory()) {
            walk(databases, "databases/", "open", items, seenPaths,
                    Collections.emptySet());
        }

        final File[] external = context.getExternalFilesDirs(null);
        if (external != null) {
            for (int i = 0; i < external.length; i++) {
                if (external[i] != null && external[i].isDirectory()) {
                    walk(external[i], "external/vol" + i + "/", "open", items,
                            seenPaths, Collections.emptySet());
                }
            }
        }

        // The quicknote and todo may deliberately live outside the notebook.
        standalone(settings.getQuickNoteFile(), "standalone/quicknote", notes, items, seenPaths);
        standalone(settings.getTodoFile(), "standalone/todo", notes, items, seenPaths);
        if (!portable) KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(noBackup);
        else if (!KnowledgeVaultBinding.matches(selectedRoot, settings.getNotebookDirectory())) {
            throw new IOException("Selected notebook changed during inventory");
        }
        items.sort(Comparator.comparing(item -> item.path));
        if (items.size() >= KnowledgeMigrationPackage.MAX_FILES - 3) {
            throw new IOException("User-state inventory exceeds migration limit");
        }
        return items;
    }

    private static void standalone(final File file, final String name, final File notebook,
                                   final List<KnowledgeMigrationPackage.Source> results,
                                   final Set<String> seen) throws IOException {
        if (file == null || !file.isFile()) return;
        final File canonical = file.getCanonicalFile();
        final String path = canonical.getPath();
        final String notesPath = notebook.getCanonicalPath() + File.separator;
        if (path.startsWith(notesPath) || !seen.add(path)) return;
        final String filename = canonical.getName();
        final int dot = filename.lastIndexOf('.');
        final String extension = dot > 0 ? filename.substring(dot) : ".md";
        if (!extension.matches("\\.[A-Za-z0-9]{1,10}")) {
            throw new IOException("Unsupported standalone note extension");
        }
        results.add(new KnowledgeMigrationPackage.Source(name + extension, canonical, "open"));
    }

    private static void walk(final File root, final String prefix, final String category,
                             final List<KnowledgeMigrationPackage.Source> results,
                             final Set<String> seen, final Set<String> excluded)
            throws IOException {
        final File canonical = root.getCanonicalFile();
        final String rootPath = canonical.getPath() + File.separator;
        final ArrayDeque<Folder> todo = new ArrayDeque<>();
        final Set<String> visited = new HashSet<>();
        todo.add(new Folder(canonical, "", 0));
        int visitedEntries = 0;
        while (!todo.isEmpty()) {
            final Folder folder = todo.removeFirst();
            if (!visited.add(folder.file.getCanonicalPath()) || folder.depth > MAX_DEPTH) {
                throw new IOException("Repeated or excessively deep migration directory");
            }
            final File[] children = folder.file.listFiles();
            if (children == null) throw new IOException("Cannot read migration directory");
            for (final File original : children) {
                if (++visitedEntries > KnowledgeMigrationPackage.MAX_FILES * 4
                        || Thread.currentThread().isInterrupted()) {
                    throw new IOException("Migration inventory limit or cancellation");
                }
                if (folder.depth == 0 && excluded.contains(original.getName())) continue;
                if (folder.depth == 0 && "nobackup/".equals(prefix)
                        && (KnowledgeWorkspaceMigrationGuard.isOwnerStagingName(original.getName())
                        || KnowledgeWorkspaceMigrationGuard.isJournalStagingName(original.getName()))) continue;
                if (original.getName().contains(".dpks-migration.zip")) continue;
                final File child = original.getCanonicalFile();
                if (!child.getPath().startsWith(rootPath)) continue; // No external symlinks.
                final String relative = child.getPath().substring(rootPath.length())
                        .replace(File.separatorChar, '/');
                if (child.isDirectory()) {
                    todo.addLast(new Folder(child, relative, folder.depth + 1));
                } else if (child.isFile() && seen.add(child.getPath())) {
                    final String path = prefix + relative;
                    KnowledgeWorkspaceMigrationGuard.requirePortablePath(path);
                    if (!KnowledgeMigrationPackage.validPath(path)) {
                        throw new IOException("Unsupported migration filename");
                    }
                    final String kind = "nobackup/dpks-private-notes-v1.dpksn".equals(path)
                            ? "opaque" : category;
                    results.add(new KnowledgeMigrationPackage.Source(path, child, kind));
                }
            }
        }
    }

    private static final class Folder {
        final File file;
        final String relative;
        final int depth;
        Folder(final File file, final String relative, final int depth) {
            this.file = file;
            this.relative = relative;
            this.depth = depth;
        }
    }
}
