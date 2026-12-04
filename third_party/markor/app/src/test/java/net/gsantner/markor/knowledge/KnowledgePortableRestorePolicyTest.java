/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class KnowledgePortableRestorePolicyTest {
    @Test public void onlyKnownTypedBoundedUiSettingsAreCandidates() {
        assertTrue(KnowledgePortableRestorePolicy.portablePreference("app", "pref_key__editor_font_size", "int", 15));
        assertTrue(KnowledgePortableRestorePolicy.portablePreference("app", "pref_key__enable_line_numbers", "bool", true));
        assertFalse(KnowledgePortableRestorePolicy.portablePreference("app", "pref_key__editor_font_size", "int", 0));
        assertFalse(KnowledgePortableRestorePolicy.portablePreference("app", "pref_key__editor_font_size", "string", "15"));
        assertFalse(KnowledgePortableRestorePolicy.portablePreference("history", "pref_key__editor_font_size", "int", 15));
        for (String key : new String[]{"pref_key__notebook_directory", "pref_key__default_encryption_password",
                "pref_key__inject_to_head", "pref_key__is_disallow_screenshots", "unknown"}) {
            assertFalse(KnowledgePortableRestorePolicy.portablePreference("app", key, "bool", true));
        }
    }

    @Test public void databaseFilesAndSidecarsAreDeferredButNotebookFilesAreNot() {
        for (String path : new String[]{"databases/unknown", "files/data.DB", "files/foo.sqlite3",
                "nobackup/a.sqlite-wal", "external/vol0/a.db-shm", "files/a-journal"}) {
            assertTrue(path, KnowledgePortableRestorePolicy.deferredDatabase(path));
        }
        assertFalse(KnowledgePortableRestorePolicy.deferredDatabase("notebook/a.sqlite"));
        assertFalse(KnowledgePortableRestorePolicy.deferredDatabase("trained/weights.onnx"));
    }

    @Test public void authenticatedSettingsValidationReportsOnlyAllowlistedCandidates() throws Exception {
        final String json = "{\"format\":\"dpks-preferences-v1\",\"groups\":{"
                + "\"app\":{\"pref_key__editor_font_size\":{\"type\":\"int\",\"value\":15},"
                + "\"pref_key__notebook_directory\":{\"type\":\"string\",\"value\":\"local\"}},"
                + "\"dpks_app_setup_v1\":{\"device_lock_enabled\":{\"type\":\"bool\",\"value\":false}}}}";
        final KnowledgeMigrationPreferences.Preview preview =
                KnowledgeMigrationPreferences.validatePortable(json.getBytes(StandardCharsets.UTF_8));
        assertEquals(3, preview.entries);
        assertEquals(1, preview.portableEntries);
    }

    @Test public void portableDeltaContainsOnlySafeValuesAndDetectsStaleLocalState() throws Exception {
        final String json = "{\"format\":\"dpks-preferences-v1\",\"groups\":{\"app\":{"
                + "\"pref_key__editor_font_size\":{\"type\":\"int\",\"value\":15},"
                + "\"pref_key__view_font_size\":{\"type\":\"int\",\"value\":18},"
                + "\"pref_key__enable_line_numbers\":{\"type\":\"bool\",\"value\":true},"
                + "\"pref_key__notebook_directory\":{\"type\":\"string\",\"value\":\"secret-path\"}}}}";
        final KnowledgeMigrationPreferences.Preview settings =
                KnowledgeMigrationPreferences.validatePortable(json.getBytes(StandardCharsets.UTF_8));
        final java.util.Map<String, Object> local = new java.util.HashMap<>();
        local.put("pref_key__editor_font_size", 12);
        local.put("pref_key__enable_line_numbers", true);
        local.put("pref_key__notebook_directory", "another-path");
        final String sha = new String(new char[64]).replace('\0', 'a');
        final KnowledgePortableSettingsPlan plan = KnowledgePortableSettingsPlan.compare(settings, local, sha);
        assertEquals(1, plan.missing);
        assertEquals(1, plan.identical);
        assertEquals(1, plan.different);
        assertEquals(1, plan.deferred);
        assertFalse(plan.items.containsKey("pref_key__notebook_directory"));
        plan.requireUnchanged(KnowledgePortableSettingsPlan.compare(settings, local, sha));
        local.put("pref_key__editor_font_size", 13);
        try {
            plan.requireUnchanged(KnowledgePortableSettingsPlan.compare(settings, local, sha));
            fail("Stale settings accepted");
        } catch (java.io.IOException expected) { }
        local.put("pref_key__editor_font_size", "15");
        try {
            KnowledgePortableSettingsPlan.compare(settings, local, sha);
            fail("Incompatible local type accepted");
        } catch (java.io.IOException expected) { }
    }

    @Test public void applyOnlyExplicitChangedValuesAndRejectStaleState() throws Exception {
        final String json = "{\"format\":\"dpks-preferences-v1\",\"groups\":{\"app\":{"
                + "\"pref_key__editor_font_size\":{\"type\":\"int\",\"value\":15},"
                + "\"pref_key__enable_line_numbers\":{\"type\":\"bool\",\"value\":true},"
                + "\"pref_key__notebook_directory\":{\"type\":\"string\",\"value\":\"remote\"}}}}";
        final KnowledgeMigrationPreferences.Preview settings =
                KnowledgeMigrationPreferences.validatePortable(json.getBytes(StandardCharsets.UTF_8));
        final java.util.Map<String, Object> local = new java.util.HashMap<>();
        local.put("pref_key__editor_font_size", 12);
        local.put("pref_key__notebook_directory", "local");
        final String sha = new String(new char[64]).replace('\0', 'a');
        final KnowledgePortableSettingsPlan plan = KnowledgePortableSettingsPlan.compare(settings, local, sha);
        final int[] commits = {0};
        final KnowledgePortableSettingsApply.Store store = new KnowledgePortableSettingsApply.Store() {
            @Override public java.util.Map<String, ?> snapshot() { return new java.util.HashMap<>(local); }
            @Override public boolean commit(java.util.Map<String, Object> values) {
                commits[0]++;
                local.putAll(values);
                return true;
            }
        };
        try {
            KnowledgePortableSettingsApply.applySelected(plan, java.util.Collections.singleton("pref_key__notebook_directory"), store, () -> {});
            fail("Forbidden key accepted");
        } catch (java.io.IOException expected) { }
        try {
            KnowledgePortableSettingsApply.applySelected(plan, java.util.Collections.singleton("pref_key__editor_font_size"), store, () -> { throw new java.io.IOException("locked"); });
            fail("Revoked access accepted");
        } catch (java.io.IOException expected) { }
        assertEquals(0, commits[0]);
        local.put("pref_key__editor_font_size", 13);
        try {
            KnowledgePortableSettingsApply.applySelected(plan, java.util.Collections.singleton("pref_key__editor_font_size"), store, () -> {});
            fail("Stale settings accepted");
        } catch (java.io.IOException expected) { }
        assertEquals(0, commits[0]);
        local.put("pref_key__editor_font_size", 12);
        assertEquals(1, KnowledgePortableSettingsApply.applySelected(plan,
                java.util.Collections.singleton("pref_key__editor_font_size"), store, () -> {}));
        assertEquals(15, local.get("pref_key__editor_font_size"));
        assertEquals("local", local.get("pref_key__notebook_directory"));
        assertFalse(local.containsKey("pref_key__enable_line_numbers"));
        assertEquals(1, commits[0]);
        final KnowledgePortableSettingsPlan updated = KnowledgePortableSettingsPlan.compare(settings, local, sha);
        try {
            KnowledgePortableSettingsApply.selectedValues(updated, java.util.Collections.singleton("pref_key__editor_font_size"));
            fail("Identical entry selected");
        } catch (java.io.IOException expected) { }
        assertEquals(1, KnowledgePortableSettingsApply.applySelected(updated,
                java.util.Collections.singleton("pref_key__enable_line_numbers"), store, () -> {}));
        assertEquals(true, local.get("pref_key__enable_line_numbers"));
    }

    @Test public void uncertainPreferenceCommitNeverRetries() throws Exception {
        final String json = "{\"format\":\"dpks-preferences-v1\",\"groups\":{\"app\":{"
                + "\"pref_key__editor_font_size\":{\"type\":\"int\",\"value\":15}}}}";
        final KnowledgeMigrationPreferences.Preview settings =
                KnowledgeMigrationPreferences.validatePortable(json.getBytes(StandardCharsets.UTF_8));
        final java.util.Map<String, Object> local = new java.util.HashMap<>();
        final KnowledgePortableSettingsPlan plan = KnowledgePortableSettingsPlan.compare(settings, local,
                new String(new char[64]).replace('\0', 'a'));
        final int[] commits = {0};
        final KnowledgePortableSettingsApply.Store store = new KnowledgePortableSettingsApply.Store() {
            @Override public java.util.Map<String, ?> snapshot() { return new java.util.HashMap<>(local); }
            @Override public boolean commit(java.util.Map<String, Object> values) {
                commits[0]++;
                local.putAll(values);
                return false;
            }
        };
        try {
            KnowledgePortableSettingsApply.applySelected(plan, java.util.Collections.singleton("pref_key__editor_font_size"), store, () -> {});
            fail("Uncertain commit reported success");
        } catch (java.io.IOException expected) { }
        assertEquals(1, commits[0]);
        assertEquals(15, local.get("pref_key__editor_font_size"));
    }

    @Test public void settingsCommitAndReadbackHoldThePropertyPublicationBarrier() throws Exception {
        final String json = "{\"format\":\"dpks-preferences-v1\",\"groups\":{\"app\":{"
                + "\"pref_key__editor_font_size\":{\"type\":\"int\",\"value\":15}}}}";
        final KnowledgeMigrationPreferences.Preview settings =
                KnowledgeMigrationPreferences.validatePortable(json.getBytes(StandardCharsets.UTF_8));
        final java.util.Map<String, Object> local = new java.util.HashMap<>();
        final KnowledgePortableSettingsPlan plan = KnowledgePortableSettingsPlan.compare(settings, local,
                new String(new char[64]).replace('\0', 'a'));
        final Object barrier = net.gsantner.opoc.model.GsPreferenceWriteBarrier.LOCK;
        final int[] snapshots = {0};
        final KnowledgePortableSettingsApply.Store store = new KnowledgePortableSettingsApply.Store() {
            @Override public java.util.Map<String, ?> snapshot() {
                assertTrue(Thread.holdsLock(barrier));
                snapshots[0]++;
                return new java.util.HashMap<>(local);
            }
            @Override public boolean commit(java.util.Map<String, Object> values) {
                assertTrue(Thread.holdsLock(barrier));
                local.putAll(values);
                return true;
            }
        };
        final int[] checks = {0};
        assertEquals(1, KnowledgePortableSettingsApply.applySelected(plan,
                java.util.Collections.singleton("pref_key__editor_font_size"), store, () -> {
                    checks[0]++;
                    assertEquals(checks[0] == 2, Thread.holdsLock(barrier));
                }));
        assertEquals(2, snapshots[0]);
        assertEquals(3, checks[0]);
        assertFalse(Thread.holdsLock(barrier));
    }
}
