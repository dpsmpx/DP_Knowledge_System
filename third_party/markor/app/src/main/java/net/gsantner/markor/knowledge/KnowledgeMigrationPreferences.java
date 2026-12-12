/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.content.SharedPreferences;
import net.gsantner.opoc.model.GsPreferenceWriteBarrier;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Typed complete preference snapshot, encrypted by the package writer. On
 * restore, device-specific paths and OS-credential gate are not transplanted.
 */
public final class KnowledgeMigrationPreferences {
    private static final String FORMAT = "dpks-preferences-v1";
    private static final int MAX_GROUPS = 256;
    private static final int MAX_VALUES = 25_000;
    private static final Set<String> DEVICE_ONLY = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("dpks_app_setup_v1", "dpks_notes_mode_v1", KnowledgeDailyBackup.PREF, KnowledgeScopedPeerIdentity.PREF)));
    private static final Set<String> LOCAL_PATH_KEYS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("pref_key__notebook_directory",
                    "pref_key__quicknote_filepath", "pref_key__todo_filepath",
                    "pref_key__snippet_directory_path", "pref_key__file_browser_last_browsed_folder",
                    "pref_key__default_encryption_password")));

    public static final class Preview {
        public final int groups;
        public final int entries;
        final int portableEntries;
        private final JSONObject data;
        Preview(final JSONObject data, final int groups, final int entries, final int portableEntries) {
            this.portableEntries = portableEntries;
            this.data = data;
            this.groups = groups;
            this.entries = entries;
        }
    }

    private KnowledgeMigrationPreferences() { }

    public static byte[] snapshot(final Context context) throws IOException {
        final File directory = new File(context.getApplicationInfo().dataDir, "shared_prefs");
        final File[] files = directory.listFiles();
        final List<String> names = new ArrayList<>();
        if (files != null) {
            for (final File file : files) {
                final String name = file.getName();
                if (file.isFile() && name.endsWith(".xml") && name.length() > 4) {
                    final String base = name.substring(0, name.length() - 4);
                    if (!validGroup(base)) {
                        throw new IOException("Unsupported preferences filename");
                    }
                    if (KnowledgeScopedPeerIdentity.PREF.equals(base)) continue;
                    if (!KnowledgeDailyBackup.PREF.equals(base)) names.add(base);
                }
            }
        }
        Collections.sort(names);
        if (names.size() > MAX_GROUPS) throw new IOException("Too many preferences files");
        final JSONObject groups = new JSONObject();
        int count = 0;
        try {
            for (final String name : names) {
                final Map<String, ?> values = context.getSharedPreferences(name,
                        Context.MODE_PRIVATE).getAll();
                final JSONObject encoded = new JSONObject();
                for (final Map.Entry<String, ?> item : values.entrySet()) {
                    if (++count > MAX_VALUES || item.getKey() == null
                            || item.getKey().length() > 4_096) {
                        throw new IOException("Too many or oversized preferences");
                    }
                    final JSONObject typed = encodeValue(item.getValue());
                    if (typed == null) throw new IOException("Unsupported settings value type");
                    encoded.put(item.getKey(), typed);
                }
                groups.put(name, encoded);
            }
            final JSONObject envelope = new JSONObject();
            envelope.put("format", FORMAT);
            envelope.put("groups", groups);
            final byte[] result = envelope.toString().getBytes(StandardCharsets.UTF_8);
            if (result.length > KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES) {
                throw new IOException("Settings snapshot exceeds encryption limit");
            }
            return result;
        } catch (JSONException invalid) {
            throw new IOException("Failed to snapshot preferences", invalid);
        }
    }

    private static JSONObject encodeValue(final Object value) throws JSONException {
        if (value == null) return null;
        final String type;
        final Object content;
        if (value instanceof String) { type = "string"; content = value; }
        else if (value instanceof Integer) { type = "int"; content = value; }
        else if (value instanceof Long) { type = "long"; content = value; }
        else if (value instanceof Float) {
            if (!Float.isFinite((Float) value)) return null;
            type = "float"; content = value;
        } else if (value instanceof Boolean) { type = "bool"; content = value; }
        else if (value instanceof Set) {
            type = "set";
            final JSONArray array = new JSONArray();
            for (final Object item : (Set<?>) value) {
                if (item instanceof String) array.put(item);
            }
            content = array;
        } else return null;
        final JSONObject encoded = new JSONObject();
        encoded.put("type", type);
        encoded.put("value", content);
        return encoded;
    }

    public static Preview validate(final byte[] json) throws IOException {
        return validate(json, false);
    }

    static Preview validatePortable(final byte[] json) throws IOException {
        return validate(json, true);
    }

    private static Preview validate(final byte[] json, final boolean strict) throws IOException {
        if (json == null || json.length > KnowledgeNotesCrypto.MAX_PLAINTEXT_BYTES) {
            throw new IOException("Invalid settings payload size");
        }
        KnowledgeNotesArchive.ensureUtf8(json);
        try {
            final JSONObject root = new JSONObject(new String(json, StandardCharsets.UTF_8));
            if (!FORMAT.equals(root.getString("format"))) {
                throw new IOException("Unsupported migration settings format");
            }
            final JSONObject groups = root.getJSONObject("groups");
            if (groups.length() > MAX_GROUPS) throw new IOException("Too many settings groups");
            int entries = 0;
            int portableEntries = 0;
            for (final java.util.Iterator<String> it = groups.keys(); it.hasNext(); ) {
                final String name = it.next();
                if (!validGroup(name)) throw new IOException("Invalid preference group");
                final JSONObject prefs = groups.getJSONObject(name);
                for (final java.util.Iterator<String> p = prefs.keys(); p.hasNext(); ) {
                    final String key = p.next();
                    if (key.length() > 4_096 || ++entries > MAX_VALUES) {
                        throw new IOException("Too many or oversized settings");
                    }
                    final JSONObject typed = prefs.getJSONObject(key);
                    if (strict) requireExactType(typed);
                    validateValue(typed);
                    if (strict && KnowledgePortableRestorePolicy.portablePreference(name, key,
                            typed.getString("type"), typed.get("value"))) portableEntries++;
                }
            }
            return new Preview(groups, groups.length(), entries, strict ? portableEntries : -1);
        } catch (JSONException invalid) {
            throw new IOException("Malformed migration settings", invalid);
        }
    }

    /** Project only strictly validated, allowlisted UI values. Never expose
     * unrelated groups or secret/device-specific values to the restore plan. */
    static Map<String, Object> portableValues(final Preview preview) throws IOException {
        if (preview == null || preview.portableEntries < 0) {
            throw new IOException("Strict portable settings validation required");
        }
        final Map<String, Object> values = new java.util.TreeMap<>();
        try {
            final JSONObject app = preview.data.optJSONObject("app");
            if (app != null) {
                for (final java.util.Iterator<String> keys = app.keys(); keys.hasNext(); ) {
                    final String key = keys.next();
                    final JSONObject item = app.getJSONObject(key);
                    requireExactType(item);
                    final String type = item.getString("type");
                    final Object value = item.get("value");
                    if (KnowledgePortableRestorePolicy.portablePreference("app", key, type, value)) {
                        values.put(key, value);
                    }
                }
            }
        } catch (JSONException invalid) {
            throw new IOException("Malformed portable settings", invalid);
        }
        if (values.size() != preview.portableEntries) throw new IOException("Portable settings count changed");
        return Collections.unmodifiableMap(values);
    }

    private static void requireExactType(final JSONObject item) throws JSONException, IOException {
        final Object type = item.get("type");
        final Object value = item.get("value");
        if (!(type instanceof String)) throw new IOException("Invalid portable settings type");
        boolean valid;
        switch ((String) type) {
            case "string": valid = value instanceof String; break;
            case "int": valid = value instanceof Integer; break;
            case "long": valid = value instanceof Integer || value instanceof Long; break;
            case "float": valid = value instanceof Number; break;
            case "bool": valid = value instanceof Boolean; break;
            case "set":
                valid = value instanceof JSONArray;
                if (valid) {
                    final JSONArray array = (JSONArray) value;
                    if (array.length() > MAX_VALUES) valid = false;
                    else for (int i = 0; i < array.length(); i++) {
                        if (!(array.get(i) instanceof String)) { valid = false; break; }
                    }
                }
                break;
            default: valid = false;
        }
        if (!valid) throw new IOException("Invalid portable settings value type");
    }

    private static void validateValue(final JSONObject value) throws JSONException, IOException {
        final String type = value.getString("type");
        switch (type) {
            case "string": value.getString("value"); break;
            case "int": value.getInt("value"); break;
            case "long": value.getLong("value"); break;
            case "float":
                final double d = value.getDouble("value");
                if (!Double.isFinite(d) || Math.abs(d) > Float.MAX_VALUE) {
                    throw new IOException("Invalid float setting");
                }
                break;
            case "bool": value.getBoolean("value"); break;
            case "set":
                final JSONArray array = value.getJSONArray("value");
                if (array.length() > MAX_VALUES) throw new IOException("Oversized string set");
                for (int i = 0; i < array.length(); i++) array.getString(i);
                break;
            default: throw new IOException("Unknown preference value type");
        }
    }

    /** Restore portable preferences only; NEVER apply an old device lock. */
    public static int restore(final Context context, final Preview preview)
            throws IOException {
        int applied = 0;
        try {
            for (final java.util.Iterator<String> groups = preview.data.keys();
                 groups.hasNext(); ) {
                final String name = groups.next();
                if (DEVICE_ONLY.contains(name)) continue;
                final SharedPreferences prefs = context.getSharedPreferences(name,
                        Context.MODE_PRIVATE);
                final SharedPreferences.Editor editor = GsPreferenceWriteBarrier.editor(prefs.edit());
                final JSONObject items = preview.data.getJSONObject(name);
                for (final java.util.Iterator<String> keys = items.keys(); keys.hasNext(); ) {
                    final String key = keys.next();
                    if (LOCAL_PATH_KEYS.contains(key)) continue;
                    final JSONObject v = items.getJSONObject(key);
                    final String type = v.getString("type");
                    switch (type) {
                        case "string": editor.putString(key, v.getString("value")); break;
                        case "int": editor.putInt(key, v.getInt("value")); break;
                        case "long": editor.putLong(key, v.getLong("value")); break;
                        case "float": editor.putFloat(key, (float) v.getDouble("value")); break;
                        case "bool": editor.putBoolean(key, v.getBoolean("value")); break;
                        case "set":
                            final Set<String> set = new HashSet<>();
                            final JSONArray values = v.getJSONArray("value");
                            for (int i = 0; i < values.length(); i++) {
                                set.add(values.getString(i));
                            }
                            editor.putStringSet(key, set);
                            break;
                        default: throw new IOException("Invalid settings type");
                    }
                    applied++;
                }
                if (!editor.commit()) throw new IOException("Could not restore settings group");
            }
            return applied;
        } catch (JSONException invalid) {
            throw new IOException("Invalid settings while restoring", invalid);
        }
    }

    private static boolean validGroup(final String group) {
        return group != null && group.matches("[A-Za-z0-9_.-]{1,128}");
    }
}
