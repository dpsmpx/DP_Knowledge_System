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
}
