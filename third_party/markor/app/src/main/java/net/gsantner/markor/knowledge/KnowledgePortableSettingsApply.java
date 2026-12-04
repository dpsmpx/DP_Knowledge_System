/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.json.JSONException;
import net.gsantner.opoc.model.GsPreferenceWriteBarrier;

/** Worker-only, individually selected UI preference phase. The pending marker
 * remains intact. SharedPreferences has no CAS or multi-resource transaction:
 * the property backend shares a short publication lock; raw preference writers remain outside it. */
final class KnowledgePortableSettingsApply {
    private KnowledgePortableSettingsApply() { }

    interface Store {
        Map<String, ?> snapshot();
        boolean commit(Map<String, Object> values);
    }
    interface Guard { void check() throws IOException; }

    static Map<String, Object> selectedValues(KnowledgePortableSettingsPlan plan,
            Set<String> selected) throws IOException {
        if (plan == null || selected == null || selected.isEmpty()) {
            throw new IOException("Explicit settings selection required");
        }
        final Map<String, Object> result = new TreeMap<>();
        for (String key : selected) {
            if (key == null) throw new IOException("Invalid selected setting");
            final KnowledgePortableSettingsPlan.Item item = plan.items.get(key);
            if (item == null || item.status == KnowledgePortableSettingsPlan.Status.IDENTICAL
                    || !KnowledgePortableRestorePolicy.portablePreference("app", key,
                            item.incoming instanceof Boolean ? "bool" : "int", item.incoming)) {
                throw new IOException("Selected setting is not a changed portable value");
            }
            result.put(key, item.incoming);
        }
        return Collections.unmodifiableMap(result);
    }

    private static void requireLocal(KnowledgePortableSettingsPlan plan,
            Map<String, ?> current, Map<String, Object> applied) throws IOException {
        if (current == null) throw new IOException("Local settings unavailable");
        for (Map.Entry<String, KnowledgePortableSettingsPlan.Item> e : plan.items.entrySet()) {
            final String key = e.getKey();
            final KnowledgePortableSettingsPlan.Item item = e.getValue();
            final boolean present = applied.containsKey(key)
                    || item.status != KnowledgePortableSettingsPlan.Status.MISSING;
            final Object expected = applied.containsKey(key) ? applied.get(key) : item.local;
            if (present != current.containsKey(key)
                    || !java.util.Objects.equals(expected, current.get(key))) {
                throw new IOException("Local portable settings changed; inspect before retry");
            }
        }
    }

    static int applySelected(KnowledgePortableSettingsPlan plan, Set<String> selected,
            Store store, Guard guard) throws IOException {
        final Map<String, Object> values = selectedValues(plan, selected);
        if (store == null || guard == null) throw new IOException("Settings commit guard required");
        guard.check();
        // Archive authentication and the complete pending preview are already
        // checked under the workspace monitor, outside this publication lock.
        // Lock order: workspace -> preference publication, never the reverse.
        synchronized (GsPreferenceWriteBarrier.LOCK) {
            requireLocal(plan, store.snapshot(), Collections.emptyMap());
            guard.check();
            if (!store.commit(values)) {
                // Android may already have updated the in-memory map. Do not retry
                // or attempt rollback over a potentially newer user change.
                throw new IOException("Settings commit outcome requires inspection");
            }
            requireLocal(plan, store.snapshot(), values);
        }
        guard.check();
        return values.size();
    }

    static int apply(Context context, KnowledgeMigrationPackage.Verified verified,
            Uri destination, KnowledgePortableRestorePreview preview,
            KnowledgePortableSettingsPlan approved, Set<String> selected,
            boolean confirmed, char[] password, KnowledgeWorkspaceOperations.Access access)
            throws IOException, GeneralSecurityException, JSONException {
        if (!confirmed || approved == null || preview == null || password == null
                || !approved.packageSha.equals(preview.packageSha)) {
            throw new IOException("Explicit portable settings confirmation required");
        }
        // Validate before sorting: TreeSet.contains(null) may throw even for a
        // valid non-null selection. Snapshot before reauthentication.
        final Map<String, Object> values = selectedValues(approved, selected);
        final Set<String> selection = Collections.unmodifiableSet(new TreeSet<>(values.keySet()));
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            final KnowledgePortableSettingsPlan current = KnowledgePortableSettingsPlan.inspect(
                    context, verified, destination, preview, password, access);
            approved.requireUnchanged(current);
            final Guard guard = () -> {
                final File root = KnowledgePortableRestorePrepare.requireRoot(context, destination, preview, access);
                final File workspace = KnowledgeWorkspaceRoute.pendingRecoveryPath(context.getNoBackupFilesDir(), root);
                if (!preview.workspace.equals(workspace.getAbsolutePath())) throw new IOException("Restore route changed");
                final File marker = new File(workspace.getParentFile(), workspace.getName()
                        + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
                KnowledgePortableRestoreFiles.requireMarker(marker, preview.journalSha256, preview.packageSha);
            };
            final SharedPreferences prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE);
            return applySelected(current, selection, new Store() {
                @Override public Map<String, ?> snapshot() { return prefs.getAll(); }
                @Override public boolean commit(Map<String, Object> values) {
                    final SharedPreferences.Editor editor = prefs.edit();
                    for (Map.Entry<String, Object> e : values.entrySet()) {
                        if (e.getValue() instanceof Boolean) editor.putBoolean(e.getKey(), (Boolean) e.getValue());
                        else editor.putInt(e.getKey(), (Integer) e.getValue());
                    }
                    return editor.commit();
                }
            }, guard);
        }
    }
}
