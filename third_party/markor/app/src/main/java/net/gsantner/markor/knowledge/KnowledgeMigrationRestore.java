/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Non-overwriting, verified install after an authenticated staging pass. */
public final class KnowledgeMigrationRestore {
    public static final class Preview {
        public final int newFiles;
        public final int existingFiles;

        Preview(final int newFiles, final int existingFiles) {
            this.newFiles = newFiles;
            this.existingFiles = existingFiles;
        }
    }

    public static final class Result {
        public final int installed;
        public final int skipped;
        public final int preferences;

        Result(final int installed, final int skipped, final int preferences) {
            this.installed = installed;
            this.skipped = skipped;
            this.preferences = preferences;
        }
    }

    private KnowledgeMigrationRestore() { }

    /** Read-only destination check. The real install still checks every path again. */
    public static Preview inspect(final Context context,
                                  final KnowledgeMigrationPackage.Verified verified,
                                  final Uri selectedFolder) throws IOException {
        requireWorkspaceCompatibility(context, verified);
        final DocumentFile notebook = DocumentFile.fromTreeUri(context, selectedFolder);
        if (notebook == null || !notebook.isDirectory() || !notebook.canWrite()) {
            throw new IOException("Choose a writable SAF notebook folder");
        }
        // A SAF provider directory may contain thousands of notes. Enumerate each
        // existing parent at most once to avoid quadratic findFile() scans.
        final Map<String, Map<String, DocumentFile>> directoryCache = new HashMap<>();
        int newFiles = 0;
        int existingFiles = 0;
        for (final KnowledgeMigrationPackage.Entry entry : verified.entries) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("Migration preview cancelled");
            }
            if (KnowledgeMigrationPackage.PREFS.equals(entry.path)) continue;
            final boolean exists;
            if (entry.path.startsWith("notebook/")) {
                exists = documentExists(notebook, entry.path.substring(9), directoryCache);
            } else if (entry.path.startsWith("standalone/")) {
                final String suffix = entry.path.substring("standalone/".length());
                final String name = suffix.contains(".") ? suffix : suffix + ".md";
                exists = documentExists(notebook, "DPKS-Migrated/" + name, directoryCache);
            } else {
                exists = privateExists(privateTarget(context, entry));
            }
            if (exists) existingFiles++;
            else newFiles++;
        }
        return new Preview(newFiles, existingFiles);
    }

    static boolean privateExists(final File destination) throws IOException {
        if (destination.exists()) return true;
        File ancestor = destination.getParentFile();
        while (ancestor != null && !ancestor.exists()) ancestor = ancestor.getParentFile();
        if (ancestor != null && !ancestor.isDirectory()) {
            throw new IOException("Migration path is blocked by an existing file");
        }
        return false;
    }

    private static boolean documentExists(final DocumentFile root, final String relative,
                                          final Map<String, Map<String, DocumentFile>> cache)
            throws IOException {
        final String[] components = relative.split("/", -1);
        DocumentFile current = root;
        for (int i = 0; i < components.length; i++) {
            final String component = components[i];
            if (component.isEmpty() || component.equals(".") || component.equals("..")) {
                throw new IOException("Unsafe destination path");
            }
            final String key = current.getUri().toString();
            Map<String, DocumentFile> children = cache.get(key);
            if (children == null) {
                children = new HashMap<>();
                for (final DocumentFile child : current.listFiles()) {
                    if (child.getName() != null) children.put(child.getName(), child);
                }
                cache.put(key, children);
            }
            final DocumentFile next = children.get(component);
            if (next == null) return false;
            if (i == components.length - 1) return true;
            if (!next.isDirectory()) {
                throw new IOException("Migration folder is blocked by an existing file");
            }
            current = next;
        }
        throw new IOException("Empty destination path");
    }

    public static Result install(final Context context,
                                 final KnowledgeMigrationPackage.Verified verified,
                                 final Uri selectedFolder, final char[] migrationPassword)
            throws IOException, GeneralSecurityException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            return installCoordinated(context, verified, selectedFolder, migrationPassword);
        }
    }

    private static Result installCoordinated(final Context context,
            final KnowledgeMigrationPackage.Verified verified, final Uri selectedFolder,
            final char[] migrationPassword) throws IOException, GeneralSecurityException {
        requireWorkspaceCompatibility(context, verified);
        final DocumentFile notebook = DocumentFile.fromTreeUri(context, selectedFolder);
        if (notebook == null || !notebook.isDirectory()) {
            throw new IOException("Choose a writable SAF notebook folder");
        }

        // Validate encrypted preferences before changing a single destination.
        KnowledgeMigrationPreferences.Preview preferences = null;
        for (final KnowledgeMigrationPackage.Entry entry : verified.entries) {
            if (KnowledgeMigrationPackage.PREFS.equals(entry.path)) {
                final byte[] envelope;
                try (InputStream input = new FileInputStream(verified.stagedFile(entry))) {
                    envelope = KnowledgePrivateNotesStore.readBounded(input,
                            KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES + 64);
                }
                final byte[] clear = KnowledgeNotesCrypto.decrypt(envelope, migrationPassword);
                try {
                    preferences = KnowledgeMigrationPreferences.validate(clear);
                } finally {
                    Arrays.fill(clear, (byte) 0);
                    Arrays.fill(envelope, (byte) 0);
                }
                break;
            }
        }
        if (preferences == null) throw new IOException("Missing migration settings");

        requireWorkspaceCompatibility(context, verified);
        int installed = 0;
        int skipped = 0;
        for (final KnowledgeMigrationPackage.Entry entry : verified.entries) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("Migration restore cancelled; existing files preserved");
            }
            if (KnowledgeMigrationPackage.PREFS.equals(entry.path)) continue;
            final File source = verified.stagedFile(entry);
            if (entry.path.startsWith("notebook/")) {
                if (installDocument(context, notebook, entry.path.substring(9), source, entry)) {
                    installed++;
                } else skipped++;
            } else if (entry.path.startsWith("standalone/")) {
                // Original absolute paths are not portable. Place these under
                // a clearly named subfolder for review after migration.
                final String suffix = entry.path.substring("standalone/".length());
                final String name = suffix.contains(".") ? suffix : suffix + ".md";
                if (installDocument(context, notebook, "DPKS-Migrated/" + name,
                        source, entry)) installed++;
                else skipped++;
            } else {
                if (installPrivate(privateTarget(context, entry), source, entry)) installed++;
                else skipped++;
            }
        }
        final int applied = KnowledgeMigrationPreferences.restore(context, preferences);
        return new Result(installed, skipped, applied);
    }

    private static void requireWorkspaceCompatibility(final Context context,
            final KnowledgeMigrationPackage.Verified verified) throws IOException {
        KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(context.getNoBackupFilesDir());
        for (final KnowledgeMigrationPackage.Entry entry : verified.entries) {
            KnowledgeWorkspaceMigrationGuard.requirePortablePath(entry.path);
        }
    }

    private static File privateTarget(final Context context,
                                      final KnowledgeMigrationPackage.Entry entry)
            throws IOException {
        final File root;
        final String relative;
        if (entry.path.startsWith("nobackup/")) {
            root = context.getNoBackupFilesDir();
            relative = entry.path.substring("nobackup/".length());
        } else if (entry.path.startsWith("files/")) {
            root = context.getFilesDir();
            relative = entry.path.substring("files/".length());
        } else if (entry.path.startsWith("trained/")) {
            root = new File(context.getFilesDir(), KnowledgeMigrationInventory.TRAINED_DIR);
            relative = entry.path.substring("trained/".length());
        } else if (entry.path.startsWith("databases/")) {
            root = context.getDatabasePath("dpks-migration-probe.db").getParentFile();
            relative = entry.path.substring("databases/".length());
        } else if (entry.path.startsWith("external/")) {
            final String after = entry.path.substring("external/".length());
            final int separator = after.indexOf('/');
            if (separator < 0 || !after.substring(0, separator).matches("vol[0-9]{1,2}")) {
                throw new IOException("Invalid external volume identifier");
            }
            final int index = Integer.parseInt(after.substring(3, separator));
            final File[] volumes = context.getExternalFilesDirs(null);
            if (volumes != null && index < volumes.length && volumes[index] != null) {
                root = volumes[index];
            } else {
                final File fallback = context.getExternalFilesDir(null);
                if (fallback == null) throw new IOException("No writable app external storage");
                root = new File(fallback, "DPKS-Migrated-Volume-" + index);
            }
            relative = after.substring(separator + 1);
        } else throw new IOException("Unknown migration destination");
        if (root == null || relative.isEmpty()) throw new IOException("Invalid migration root");
        final File canonicalRoot = root.getCanonicalFile();
        final File destination = new File(canonicalRoot, relative).getCanonicalFile();
        if (!destination.getPath().startsWith(canonicalRoot.getPath() + File.separator)) {
            throw new IOException("Restore destination escapes app-private storage");
        }
        return destination;
    }

    private static boolean installPrivate(final File destination, final File source,
                                          final KnowledgeMigrationPackage.Entry entry)
            throws IOException {
        if (destination.exists()) return false; // Merge mode never destroys user data.
        final File parent = destination.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create migration data directory");
        }
        final File temp = File.createTempFile("dpks-migrating-", ".tmp", parent);
        boolean committed = false;
        try {
            try (InputStream input = new FileInputStream(source);
                 FileOutputStream output = new FileOutputStream(temp)) {
                copyVerified(input, output, entry);
                output.getFD().sync();
            }
            if (destination.exists() || !temp.renameTo(destination)) {
                if (destination.exists()) return false;
                throw new IOException("Could not atomically install migrated file");
            }
            committed = true;
            return true;
        } finally {
            if (!committed && temp.isFile()) {
                // Narrow app-owned temporary file, never an existing user file.
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    private static boolean installDocument(final Context context, final DocumentFile root,
                                           final String relative, final File source,
                                           final KnowledgeMigrationPackage.Entry entry)
            throws IOException {
        final String[] components = relative.split("/", -1);
        if (components.length == 0) throw new IOException("Empty notebook name");
        DocumentFile current = root;
        for (int i = 0; i < components.length - 1; i++) {
            final String name = components[i];
            if (name.isEmpty() || name.equals(".") || name.equals("..")) {
                throw new IOException("Unsafe notebook path");
            }
            DocumentFile child = current.findFile(name);
            if (child == null) child = current.createDirectory(name);
            if (child == null || !child.isDirectory()) {
                throw new IOException("Could not create SAF notebook directory");
            }
            current = child;
        }
        final String filename = components[components.length - 1];
        if (filename.isEmpty() || filename.equals(".") || filename.equals("..")) {
            throw new IOException("Unsafe notebook filename");
        }
        if (current.findFile(filename) != null) return false;
        final DocumentFile newFile = current.createFile("application/octet-stream", filename);
        if (newFile == null) throw new IOException("Could not create SAF note");
        if (!filename.equals(newFile.getName())) {
            newFile.delete();
            throw new IOException("SAF provider changed migration filename");
        }
        try (InputStream input = new FileInputStream(source);
             OutputStream output = context.getContentResolver().openOutputStream(newFile.getUri(), "w")) {
            if (output == null) throw new IOException("Cannot open SAF migration destination");
            copyVerified(input, output, entry);
            output.flush();
        } catch (IOException failure) {
            // Only the just-created SAF document may be cleaned up.
            newFile.delete();
            throw failure;
        }
        return true;
    }

    private static void copyVerified(final InputStream input, final OutputStream output,
                                     final KnowledgeMigrationPackage.Entry entry)
            throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
        final byte[] buffer = new byte[64 * 1024];
        long copied = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted() || count > entry.bytes - copied) {
                throw new IOException("Migration copy changed or cancelled");
            }
            output.write(buffer, 0, count);
            digest.update(buffer, 0, count);
            copied += count;
        }
        final StringBuilder result = new StringBuilder(64);
        final char[] digits = "0123456789abcdef".toCharArray();
        for (final byte b : digest.digest()) {
            result.append(digits[(b >>> 4) & 15]).append(digits[b & 15]);
        }
        if (copied != entry.bytes || !result.toString().equals(entry.sha256)) {
            throw new IOException("Staged migration content changed before installation");
        }
    }
}
