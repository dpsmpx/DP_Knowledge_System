/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.opoc.model;

import android.content.SharedPreferences;
import androidx.preference.PreferenceDataStore;
import java.util.Set;

/** AndroidX persistence adapter retaining the same preference file, value types
 * and asynchronous apply semantics. Only publication holds the short barrier. */
public final class GsCoordinatedPreferenceDataStore extends PreferenceDataStore {
    private final SharedPreferences preferences;

    public GsCoordinatedPreferenceDataStore(final SharedPreferences preferences) {
        this.preferences = java.util.Objects.requireNonNull(preferences);
    }

    private SharedPreferences.Editor editor() {
        return GsPreferenceWriteBarrier.editor(preferences.edit());
    }

    @Override public void putString(String key, String value) { editor().putString(key, value).apply(); }
    @Override public void putStringSet(String key, Set<String> values) { editor().putStringSet(key, values).apply(); }
    @Override public void putInt(String key, int value) { editor().putInt(key, value).apply(); }
    @Override public void putLong(String key, long value) { editor().putLong(key, value).apply(); }
    @Override public void putFloat(String key, float value) { editor().putFloat(key, value).apply(); }
    @Override public void putBoolean(String key, boolean value) { editor().putBoolean(key, value).apply(); }

    @Override public String getString(String key, String defValue) { return preferences.getString(key, defValue); }
    @Override public Set<String> getStringSet(String key, Set<String> defValues) { return preferences.getStringSet(key, defValues); }
    @Override public int getInt(String key, int defValue) { return preferences.getInt(key, defValue); }
    @Override public long getLong(String key, long defValue) { return preferences.getLong(key, defValue); }
    @Override public float getFloat(String key, float defValue) { return preferences.getFloat(key, defValue); }
    @Override public boolean getBoolean(String key, boolean defValue) { return preferences.getBoolean(key, defValue); }
}
