/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Read-only, reauthenticated delta for the completed pending restore.
 * No preference writes, journal activation, or secret values in the plan. */
final class KnowledgePortableSettingsPlan {
    enum Status { MISSING, IDENTICAL, DIFFERENT }
    static final class Item {
        final Object incoming;
        final Object local;
        final Status status;
        Item(Object incoming, Object local, boolean present) throws IOException {
            if (!(incoming instanceof Boolean || incoming instanceof Integer)) {
                throw new IOException("Unsupported portable setting");
            }
            if (present && (local == null || local.getClass() != incoming.getClass())) {
                throw new IOException("Local portable setting type differs");
            }
            this.incoming = incoming;
            this.local = local;
            this.status = !present ? Status.MISSING
                    : incoming.equals(local) ? Status.IDENTICAL : Status.DIFFERENT;
        }
    }

    final Map<String, Item> items;
    final int missing, identical, different, deferred;
    final String packageSha;
    private KnowledgePortableSettingsPlan(Map<String, Item> items, int deferred, String packageSha) {
        this.items = Collections.unmodifiableMap(new TreeMap<>(items));
        this.deferred = deferred;
        this.packageSha = packageSha;
        int m = 0, i = 0, d = 0;
        for (Item item : items.values()) {
            switch (item.status) {
                case MISSING: m++; break;
                case IDENTICAL: i++; break;
                case DIFFERENT: d++; break;
            }
        }
        missing = m; identical = i; different = d;
    }

    static KnowledgePortableSettingsPlan compare(KnowledgeMigrationPreferences.Preview settings,
            Map<String, ?> local, String packageSha) throws IOException {
        if (local == null || packageSha == null || !packageSha.matches("[0-9a-f]{64}")) {
            throw new IOException("Portable settings binding required");
        }
        final Map<String, Item> items = new TreeMap<>();
        for (Map.Entry<String, Object> entry : KnowledgeMigrationPreferences.portableValues(settings).entrySet()) {
            final String key = entry.getKey();
            items.put(key, new Item(entry.getValue(), local.get(key), local.containsKey(key)));
        }
        return new KnowledgePortableSettingsPlan(items, settings.entries - items.size(), packageSha);
    }

    void requireUnchanged(KnowledgePortableSettingsPlan current) throws IOException {
        if (current == null || !packageSha.equals(current.packageSha)
                || deferred != current.deferred || !items.keySet().equals(current.items.keySet())) {
            throw new IOException("Portable settings plan changed");
        }
        for (String key : items.keySet()) {
            final Item a = items.get(key), b = current.items.get(key);
            if (a.status != b.status || !a.incoming.equals(b.incoming)
                    || !java.util.Objects.equals(a.local, b.local)) {
                throw new IOException("Portable settings plan changed");
            }
        }
    }

    static KnowledgePortableSettingsPlan inspect(Context context, KnowledgeMigrationPackage.Verified verified,
            Uri destination, KnowledgePortableRestorePreview preview, char[] password,
            KnowledgeWorkspaceOperations.Access access)
            throws IOException, GeneralSecurityException, org.json.JSONException {
        if (preview == null || !preview.pending || preview.missingJournal || password == null
                || !preview.packageSha.equals(KnowledgePortablePackageBinding.digest(verified, access))) {
            throw new IOException("Completed authenticated pending restore required");
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            KnowledgePortableRestoreFinish.requireComplete(preview.notebook, preview.privateData, true);
            preview.recheck(context, verified, destination, access);
            final File root = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(context.getNoBackupFilesDir(), root);
            if (!preview.workspace.equals(workspace.getAbsolutePath())) throw new IOException("Restore route changed");
            final File marker = new File(workspace.getParentFile(), workspace.getName()
                    + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
            KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, preview.packageSha);
            final KnowledgeMigrationPreferences.Preview settings = read(verified, password, access);
            final KnowledgePortableSettingsPlan result = compare(settings,
                    context.getSharedPreferences("app", Context.MODE_PRIVATE).getAll(), preview.packageSha);
            KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
            KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, preview.packageSha);
            return result;
        }
    }

    private static KnowledgeMigrationPreferences.Preview read(KnowledgeMigrationPackage.Verified verified,
            char[] password, KnowledgeWorkspaceOperations.Access access) throws IOException, GeneralSecurityException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        KnowledgeMigrationPackage.Entry prefs = null;
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            if (KnowledgeMigrationPackage.PREFS.equals(entry.path)) {
                if (prefs != null || !"encrypted".equals(entry.kind)) throw new IOException("Invalid settings entry");
                prefs = entry;
            }
        }
        if (prefs == null) throw new IOException("Missing settings entry");
        final byte[] envelope;
        try (FileInputStream in = new FileInputStream(verified.stagedFile(prefs))) {
            envelope = KnowledgePrivateNotesStore.readBounded(in, KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES + 64);
        }
        try {
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            final byte[] hash = MessageDigest.getInstance("SHA-256").digest(envelope);
            final StringBuilder hex = new StringBuilder(64);
            for (byte value : hash) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            if (envelope.length != prefs.bytes || !prefs.sha256.equals(hex.toString())) {
                throw new IOException("Staged settings changed");
            }
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            final byte[] clear = KnowledgeNotesCrypto.decrypt(envelope, password);
            try {
                KnowledgeWorkspaceOperations.requireReadAccess(access);
                final KnowledgeMigrationPreferences.Preview settings = KnowledgeMigrationPreferences.validatePortable(clear);
                if (settings.entries != verified.settingsEntries || settings.groups != verified.settingsGroups
                        || settings.portableEntries != verified.portableSettingsEntries) {
                    throw new IOException("Authenticated settings counts changed");
                }
                KnowledgeWorkspaceOperations.requireReadAccess(access);
                return settings;
            } finally { Arrays.fill(clear, (byte) 0); }
        } finally { Arrays.fill(envelope, (byte) 0); }
    }
}
