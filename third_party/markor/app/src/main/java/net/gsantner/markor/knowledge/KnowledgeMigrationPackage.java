/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Mixed-disclosure, authenticated migration ZIP. Open notes remain open by
 * design; private vaults remain opaque encrypted blobs. The full settings map
 * and manifest are separately AEAD-protected by the migration password.
 *
 * Streaming file payloads avoids loading potentially large trained models in
 * memory. No filename from an imported archive is ever trusted as a disk path.
 */
public final class KnowledgeMigrationPackage {
    public static final String FORMAT = "dpks-migration-v1";
    static final String WORKSPACE_FORMAT = "dpks-migration-workspace-v2";
    static final String PORTABLE_JOURNAL = "workspace/journal.jsonl";
    public static final String MANIFEST = "manifest.json";
    public static final String MANIFEST_AUTH = "manifest.auth.dpksn";
    public static final String PREFS = "prefs.encrypted.dpksn";
    public static final int MAX_FILES = 50_000;
    public static final int MAX_PATH_BYTES = 1_024;
    public static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;
    public static final long MAX_TOTAL_BYTES = 1_099_511_627_776L; // 1 TiB safety bound
    private static final int BUFFER = 64 * 1024;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public interface Progress { void onProgress(long bytes, int files); }

    public static final class Source {
        public final String path;
        public final File file;
        public final String kind;
        private final String canonical;

        public Source(final String path, final File file, final String kind) throws IOException {
            if (!validPath(path) || !validKind(path, kind)
                    || file == null || !file.isFile()) {
                throw new IOException("Invalid migration source");
            }
            this.path = path;
            this.file = file;
            this.kind = kind;
            this.canonical = file.getCanonicalPath();
        }
    }

    public static final class Entry {
        public final String path;
        public final String kind;
        public final long bytes;
        public final String sha256;

        Entry(final String path, final String kind, final long bytes, final String sha256) {
            this.path = path;
            this.kind = kind;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    public static final class Verified {
        public final File staging;
        public final List<Entry> entries;
        public final String format;
        public final long bytes;
        final int settingsGroups;
        final int settingsEntries;
        final int portableSettingsEntries;
        final boolean dailyBackup;
        final boolean dailyNotesOnly;
        // Only immutable manifest metadata; never cache verification of files.
        private volatile String portableBinding;

        Verified(final File root, final List<Entry> checked, final long total) {
            this(root, checked, total, FORMAT);
        }

        Verified(final File root, final List<Entry> checked, final long total, final String format) {
            this(root, checked, total, format, -1, -1);
        }

        Verified(final File root, final List<Entry> checked, final long total, final String format,
                final int settingsGroups, final int settingsEntries) {
            this(root, checked, total, format, settingsGroups, settingsEntries, -1);
        }

        Verified(final File root, final List<Entry> checked, final long total, final String format,
                final int settingsGroups, final int settingsEntries, final int portableSettingsEntries) {
            this(root, checked, total, format, settingsGroups, settingsEntries, portableSettingsEntries, false);
        }

        private Verified(final File root, final List<Entry> checked, final long total, final String format,
                final int settingsGroups, final int settingsEntries, final int portableSettingsEntries,
                final boolean dailyBackup) {
            this.dailyBackup = dailyBackup;
            this.dailyNotesOnly = dailyBackup && checked.stream().noneMatch(e -> PORTABLE_JOURNAL.equals(e.path));
            this.portableSettingsEntries = portableSettingsEntries;
            this.settingsGroups = settingsGroups;
            this.settingsEntries = settingsEntries;
            staging = root;
            entries = Collections.unmodifiableList(new ArrayList<>(checked));
            bytes = total;
            this.format = format;
        }

        /** Constructed only from fully decrypted and manifest-verified daily
         * backup staging. No fabricated settings entry, no private payloads. */
        static Verified dailyBackup(final File root, final List<Entry> checked, final long total)
                throws IOException {
            int journals = 0;
            long bytes = 0;
            final Set<String> seen = new HashSet<>();
            for (Entry entry : checked) {
                if (entry == null || !validPath(entry.path) || !seen.add(entry.path)
                        || !"open".equals(entry.kind) || entry.bytes < 0
                        || entry.sha256 == null || !entry.sha256.matches("[0-9a-f]{64}")
                        || entry.bytes > MAX_TOTAL_BYTES - bytes)
                    throw new IOException("Invalid daily restore inventory");
                if (PORTABLE_JOURNAL.equals(entry.path)) {
                    journals++;
                    requireJournalSize(entry.bytes);
                } else if (!entry.path.startsWith("notebook/"))
                    throw new IOException("Daily backup cannot carry private data");
                bytes += entry.bytes;
            }
            if (journals > 1 || total != bytes || checked.size() >= MAX_FILES - 3)
                throw new IOException("Invalid daily restore inventory");
            return new Verified(root, checked, total, WORKSPACE_FORMAT, 0, 0, 0, true);
        }

        String portableBinding(final KnowledgeWorkspaceOperations.Access access) throws IOException {
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            String digest = portableBinding;
            if (digest == null) {
                digest = KnowledgePortablePackageBinding.compute(this, access);
                KnowledgeWorkspaceOperations.requireReadAccess(access);
                portableBinding = digest;
            }
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            return digest;
        }

        public File stagedFile(final Entry entry) throws IOException {
            return resolve(staging, entry.path);
        }
    }

    private KnowledgeMigrationPackage() { }

    public static boolean validPath(final String path) {
        if (path == null || path.isEmpty() || path.length() > MAX_PATH_BYTES
                || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0
                || path.startsWith("/") || path.contains(":")
                || path.getBytes(StandardCharsets.UTF_8).length > MAX_PATH_BYTES) return false;
        for (int i = 0; i < path.length(); i++) {
            final char ch = path.charAt(i);
            if (Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT
                    || Character.getType(ch) == Character.LINE_SEPARATOR
                    || Character.getType(ch) == Character.PARAGRAPH_SEPARATOR) return false;
        }
        for (final String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return false;
        }
        if (path.startsWith("files/dpks-models-v1/")
                || path.equals("files/dpks-models-v1")
                || path.startsWith("files/dpks-trained-models-v1/")
                || path.startsWith("files/chaquopy/")
                || path.startsWith("files/python/")
                || path.startsWith("nobackup/knowledge_index_v1.sqlite")) return false;
        return path.startsWith("notebook/") || path.startsWith("files/")
                || path.startsWith("nobackup/") || path.startsWith("databases/")
                || path.startsWith("trained/") || path.startsWith("standalone/")
                || path.matches("external/vol[0-9]{1,2}/.+")
                || PREFS.equals(path) || PORTABLE_JOURNAL.equals(path);
    }

    private static boolean validKind(final String path, final String kind) {
        if (PREFS.equals(path)) return "encrypted".equals(kind);
        if (path.startsWith("trained/")) return "trained".equals(kind);
        if (path.equals("nobackup/dpks-private-notes-v1.dpksn")) {
            return "opaque".equals(kind);
        }
        return "open".equals(kind);
    }

    public static void write(final OutputStream destination, final List<Source> sources,
                             final byte[] preferences, final char[] password,
                             final Progress progress)
            throws IOException, GeneralSecurityException {
        writeVersion(destination, sources, preferences, password, progress, FORMAT);
    }

    /** Explicit codec for one selected vault, not yet exposed by full migration UI. */
    static void writePortableWorkspace(final OutputStream destination, final List<Source> sources,
            final byte[] preferences, final char[] password, final Progress progress)
            throws IOException, GeneralSecurityException {
        writeVersion(destination, sources, preferences, password, progress, WORKSPACE_FORMAT);
    }

    private static void writeVersion(final OutputStream destination, final List<Source> sources,
            final byte[] preferences, final char[] password, final Progress progress,
            final String format) throws IOException, GeneralSecurityException {
        if (sources == null || sources.size() >= MAX_FILES - 3
                || preferences == null || preferences.length == 0
                || preferences.length > KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES) {
            throw new IOException("Invalid migration inventory");
        }
        int portableJournals = 0;
        for (final Source item : sources) {
            if (item == null) throw new IOException("Missing migration source");
            if (PORTABLE_JOURNAL.equals(item.path)) {
                portableJournals++;
                requireJournalSize(item.file.length());
            }
            validateWorkspacePath(format, item.path);
        }
        requireWorkspaceCount(format, portableJournals);
        final Set<String> seen = new HashSet<>();
        final JSONArray manifestEntries = new JSONArray();
        int processed = 0;
        long total = 0;
        final ZipOutputStream zip = new ZipOutputStream(destination, StandardCharsets.UTF_8);
        zip.setLevel(1);
        try {
            for (final Source source : sources) {
                checkCancelled();
                if (!seen.add(source.path) || !source.file.getCanonicalPath().equals(source.canonical)
                        || !source.file.isFile()) {
                    throw new IOException("Duplicate or changed migration source");
                }
                final long beforeSize = source.file.length();
                if (PORTABLE_JOURNAL.equals(source.path)) requireJournalSize(beforeSize);
                final long beforeTime = source.file.lastModified();
                final MessageDigest digest = sha256();
                final ZipEntry entry = new ZipEntry(source.path);
                zip.putNextEntry(entry);
                long size = 0;
                try (InputStream input = new FileInputStream(source.file)) {
                    final byte[] buffer = new byte[BUFFER];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled();
                        if (count > MAX_TOTAL_BYTES - total || count > MAX_TOTAL_BYTES - size) {
                            throw new IOException("Migration archive exceeds maximum size");
                        }
                        if (PORTABLE_JOURNAL.equals(source.path)
                                && count > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES - size) {
                            throw new IOException("Portable journal exceeds size limit");
                        }
                        zip.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                        size += count;
                        total += count;
                    }
                }
                zip.closeEntry();
                if (beforeSize != size || beforeTime != source.file.lastModified()
                        || !source.canonical.equals(source.file.getCanonicalPath())) {
                    throw new IOException("Source changed during migration export");
                }
                addManifestEntry(manifestEntries, source.path, source.kind, size,
                        hex(digest.digest()));
                processed++;
                if (progress != null) progress.onProgress(total, processed);
            }
            final byte[] encryptedPrefs = KnowledgeNotesCrypto.encrypt(preferences, password);
            try {
                writeSmall(zip, PREFS, encryptedPrefs);
                addManifestEntry(manifestEntries, PREFS, "encrypted",
                        encryptedPrefs.length, hex(sha256().digest(encryptedPrefs)));
            } finally {
                Arrays.fill(encryptedPrefs, (byte) 0);
            }
            final JSONObject manifest = new JSONObject();
            try {
                manifest.put("format", format);
                manifest.put("entries", manifestEntries);
            } catch (JSONException problem) {
                throw new IOException("Could not generate migration manifest", problem);
            }
            final byte[] clearManifest = manifest.toString().getBytes(StandardCharsets.UTF_8);
            if (clearManifest.length > MAX_MANIFEST_BYTES) {
                throw new IOException("Migration manifest too large");
            }
            writeSmall(zip, MANIFEST, clearManifest);
            final byte[] authenticated = KnowledgeNotesCrypto.encrypt(clearManifest, password);
            try {
                writeSmall(zip, MANIFEST_AUTH, authenticated);
            } finally {
                Arrays.fill(authenticated, (byte) 0);
            }
            zip.finish();
            zip.flush();
        } finally {
            // Closing on error also makes a partial ZIP visible to SAF; it has
            // no authenticated manifest and cannot pass import verification.
            zip.close();
        }
    }

    /**
     * Verify every entry before the caller is allowed to install anything.
     * stageRoot must be a fresh app-private directory; no user files are read
     * or replaced by this method.
     */
    public static Verified stageAndVerify(final InputStream source, final File stageRoot,
                                          final char[] password, final Progress progress)
            throws IOException, GeneralSecurityException {
        if (stageRoot == null || stageRoot.exists() || !stageRoot.mkdirs()) {
            throw new IOException("Cannot create isolated migration staging area");
        }
        final Map<String, Entry> actual = new HashMap<>();
        byte[] manifest = null;
        byte[] manifestAuth = null;
        long total = 0;
        int files = 0;
        final ZipInputStream zip = new ZipInputStream(source, StandardCharsets.UTF_8);
        ZipEntry zipEntry;
        while ((zipEntry = zip.getNextEntry()) != null) {
            checkCancelled();
            final String path = zipEntry.getName();
            if (zipEntry.isDirectory() || path == null || (!validPath(path)
                    && !MANIFEST.equals(path) && !MANIFEST_AUTH.equals(path))) {
                throw new IOException("Unsupported or unsafe migration entry");
            }
            if (files++ >= MAX_FILES || actual.containsKey(path)
                    || (MANIFEST.equals(path) && manifest != null)
                    || (MANIFEST_AUTH.equals(path) && manifestAuth != null)) {
                throw new IOException("Repeated or excessive migration entry");
            }
            if (MANIFEST.equals(path) || MANIFEST_AUTH.equals(path)) {
                final int limit = MANIFEST.equals(path) ? MAX_MANIFEST_BYTES
                        : MAX_MANIFEST_BYTES + 64;
                final byte[] bounded = readBounded(zip, limit);
                if (MANIFEST.equals(path)) manifest = bounded;
                else manifestAuth = bounded;
            } else {
                final File staged = resolve(stageRoot, path);
                final File parent = staged.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("Cannot create migration staging directory");
                }
                final MessageDigest digest = sha256();
                long length = 0;
                try (FileOutputStream output = new FileOutputStream(staged)) {
                    final byte[] buffer = new byte[BUFFER];
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        checkCancelled();
                        if (count > MAX_TOTAL_BYTES - total
                                || stageRoot.getUsableSpace() < count + 16L * 1024 * 1024) {
                            throw new IOException("Insufficient space or excessive migration data");
                        }
                        if (PORTABLE_JOURNAL.equals(path)
                                && count > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES - length) {
                            throw new IOException("Portable journal exceeds size limit");
                        }
                        output.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                        length += count;
                        total += count;
                    }
                    output.getFD().sync();
                }
                actual.put(path, new Entry(path, "", length, hex(digest.digest())));
                if (progress != null) progress.onProgress(total, files);
            }
            zip.closeEntry();
        }
        if (manifest == null || manifestAuth == null) {
            throw new IOException("Migration package lacks authenticated manifest");
        }
        final byte[] decrypted = KnowledgeNotesCrypto.decrypt(manifestAuth, password);
        try {
            if (!MessageDigest.isEqual(manifest, decrypted)) {
                throw new IOException("Migration manifest authentication failed");
            }
        } finally {
            Arrays.fill(decrypted, (byte) 0);
        }
        final JSONArray expected;
        final String format;
        try {
            final JSONObject description = new JSONObject(new String(manifest, StandardCharsets.UTF_8));
            format = description.getString("format");
            if (!FORMAT.equals(format) && !WORKSPACE_FORMAT.equals(format)) {
                throw new IOException("Unsupported migration version");
            }
            expected = description.getJSONArray("entries");
        } catch (JSONException invalid) {
            throw new IOException("Malformed migration manifest", invalid);
        }
        if (expected.length() != actual.size()) {
            throw new IOException("Migration manifest/file count mismatch");
        }
        final List<Entry> verified = new ArrayList<>();
        int portableJournals = 0;
        final Set<String> already = new HashSet<>();
        for (int i = 0; i < expected.length(); i++) {
            try {
                final JSONObject one = expected.getJSONObject(i);
                final String path = one.getString("path");
                final String kind = one.getString("kind");
                final long size = one.getLong("bytes");
                final String hash = one.getString("sha256");
                final Entry found = actual.get(path);
                if (!already.add(path) || !validPath(path) || !validKind(path, kind)
                        || found == null || found.bytes != size || size < 0
                        || !hash.matches("[0-9a-f]{64}") || !found.sha256.equals(hash)) {
                    throw new IOException("Migration payload failed verification");
                }
                validateWorkspacePath(format, path);
                if (PORTABLE_JOURNAL.equals(path)) {
                    portableJournals++;
                    requireJournalSize(size);
                }
                verified.add(new Entry(path, kind, size, hash));
            } catch (JSONException invalid) {
                throw new IOException("Malformed migration manifest entry", invalid);
            }
        }
        if (!actual.containsKey(PREFS)) {
            throw new IOException("Migration package lacks settings");
        }
        requireWorkspaceCount(format, portableJournals);
        if (WORKSPACE_FORMAT.equals(format)) {
            final Entry prefs = actual.get(PREFS);
            final byte[] envelope;
            try (InputStream input = new FileInputStream(resolve(stageRoot, PREFS))) {
                envelope = readBounded(input, KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES + 64);
            }
            try {
                if (envelope.length != prefs.bytes
                        || !hex(sha256().digest(envelope)).equals(prefs.sha256)) {
                    throw new IOException("Staged portable settings changed");
                }
                final byte[] clear = KnowledgeNotesCrypto.decrypt(envelope, password);
                try {
                    final KnowledgeMigrationPreferences.Preview settings =
                            KnowledgeMigrationPreferences.validatePortable(clear);
                    return new Verified(stageRoot, verified, total, format, settings.groups, settings.entries, settings.portableEntries);
                } finally {
                    Arrays.fill(clear, (byte) 0);
                }
            } finally {
                Arrays.fill(envelope, (byte) 0);
            }
        }
        return new Verified(stageRoot, verified, total, format);
    }

    private static void requireJournalSize(final long bytes) throws IOException {
        if (bytes < 1 || bytes > KnowledgeJournalCrypto.MAX_JOURNAL_BYTES) {
            throw new IOException("Invalid portable journal size");
        }
    }

    private static void requireWorkspaceCount(final String format, final int count)
            throws IOException {
        if (count != (WORKSPACE_FORMAT.equals(format) ? 1 : 0)) {
            throw new IOException("Incorrect portable journal count");
        }
    }

    private static void validateWorkspacePath(final String format, final String path)
            throws IOException {
        if (PORTABLE_JOURNAL.equals(path)) {
            if (!WORKSPACE_FORMAT.equals(format)) throw new IOException("Workspace format required");
            return;
        }
        KnowledgeWorkspaceMigrationGuard.requirePortablePath(path);
        if (WORKSPACE_FORMAT.equals(format)) {
            final String legacy = "nobackup/" + KnowledgeWorkspaceRoute.LEGACY;
            if (path.equals(legacy) || path.startsWith(legacy + "/")) {
                throw new IOException("Raw legacy workspace not portable");
            }
        }
    }

    private static void writeSmall(final ZipOutputStream zip, final String path,
                                   final byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(content);
        zip.closeEntry();
    }

    private static void addManifestEntry(final JSONArray array, final String path,
                                         final String kind, final long size, final String hash)
            throws IOException {
        final JSONObject object = new JSONObject();
        try {
            object.put("path", path);
            object.put("kind", kind);
            object.put("bytes", size);
            object.put("sha256", hash);
            array.put(object);
        } catch (JSONException invalid) {
            throw new IOException("Could not write manifest entry", invalid);
        }
    }

    private static File resolve(final File root, final String path) throws IOException {
        if (!validPath(path)) throw new IOException("Invalid migration path");
        final File canonicalRoot = root.getCanonicalFile();
        final File child = new File(canonicalRoot, path).getCanonicalFile();
        if (!child.getPath().startsWith(canonicalRoot.getPath() + File.separator)) {
            throw new IOException("Migration path escapes staging area");
        }
        return child;
    }

    private static byte[] readBounded(final InputStream source, final int limit)
            throws IOException {
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        final byte[] chunk = new byte[8192];
        int count;
        while ((count = source.read(chunk)) != -1) {
            if (count > limit - buffer.size()) throw new IOException("Manifest too large");
            buffer.write(chunk, 0, count);
        }
        return buffer.toByteArray();
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException impossible) {
            throw new IOException("SHA-256 unavailable", impossible);
        }
    }

    private static String hex(final byte[] digest) {
        final StringBuilder out = new StringBuilder(64);
        for (final byte b : digest) {
            out.append(HEX[(b >>> 4) & 15]).append(HEX[b & 15]);
        }
        return out.toString();
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Migration cancelled");
        }
    }
}
