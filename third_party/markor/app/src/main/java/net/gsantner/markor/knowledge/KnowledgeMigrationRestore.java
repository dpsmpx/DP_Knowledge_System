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

/** Non-overwriting, verified install after an authenticated staging pass. */
public final class KnowledgeMigrationRestore {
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

    public static Result install(final Context context,
                                 final KnowledgeMigrationPackage.Verified verified,
                                 final Uri selectedFolder, final char[] migrationPassword)
            throws IOException, GeneralSecurityException {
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
                final File base;
                final String relative;
                if (entry.path.startsWith("nobackup/")) {
                    base = context.getNoBackupFilesDir();
                    relative = entry.path.substring("nobackup/".length());
                } else if (entry.path.startsWith("files/")) {
                    base = context.getFilesDir();
                    relative = entry.path.substring("files/".length());
                } else if (entry.path.startsWith("trained/")) {
                    base = new File(context.getFilesDir(), KnowledgeMigrationInventory.TRAINED_DIR);
                    relative = entry.path.substring("trained/".length());
                } else if (entry.path.startsWith("databases/")) {
                    base = context.getDatabasePath("dpks-migration-probe.db").getParentFile();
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
                        base = volumes[index];
                    } else {
                        final File fallback = context.getExternalFilesDir(null);
                        if (fallback == null) {
                            throw new IOException("No writable app external storage");
                        }
                        base = new File(fallback, "DPKS-Migrated-Volume-" + index);
                    }
                    relative = after.substring(separator + 1);
                } else throw new IOException("Unknown migration destination");
                if (installPrivate(base, relative, source, entry)) installed++;
                else skipped++;
            }
        }
        final int applied = KnowledgeMigrationPreferences.restore(context, preferences);
        return new Result(installed, skipped, applied);
    }

    private static boolean installPrivate(final File root, final String relative,
                                          final File source,
                                          final KnowledgeMigrationPackage.Entry entry)
            throws IOException {
        if (root == null || relative.isEmpty()) throw new IOException("Invalid migration root");
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create data root");
        final File canonicalRoot = root.getCanonicalFile();
        final File destination = new File(canonicalRoot, relative).getCanonicalFile();
        if (!destination.getPath().startsWith(canonicalRoot.getPath() + File.separator)) {
            throw new IOException("Restore destination escapes app-private storage");
        }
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
