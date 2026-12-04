/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.opoc.model;

import android.content.SharedPreferences;
import java.util.Set;
import java.util.Map;

/** Short process-local publication barrier for property backend writes.
 * Never hold this while doing archive verification or acquiring a workspace
 * operation lock. Raw SharedPreferences and other processes are not covered. */
public final class GsPreferenceWriteBarrier {
    public static final Object LOCK = new Object();
    private GsPreferenceWriteBarrier() { }

    /** Read-through view: only editor publication is intercepted. Listener
     * callbacks retain the original platform SharedPreferences argument. */
    public static SharedPreferences coordinated(final SharedPreferences delegate) {
        java.util.Objects.requireNonNull(delegate);
        return new SharedPreferences() {
            @Override public Map<String, ?> getAll() { return delegate.getAll(); }
            @Override public String getString(String key, String def) { return delegate.getString(key, def); }
            @Override public Set<String> getStringSet(String key, Set<String> def) { return delegate.getStringSet(key, def); }
            @Override public int getInt(String key, int def) { return delegate.getInt(key, def); }
            @Override public long getLong(String key, long def) { return delegate.getLong(key, def); }
            @Override public float getFloat(String key, float def) { return delegate.getFloat(key, def); }
            @Override public boolean getBoolean(String key, boolean def) { return delegate.getBoolean(key, def); }
            @Override public boolean contains(String key) { return delegate.contains(key); }
            @Override public Editor edit() { return editor(delegate.edit()); }
            @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
                delegate.registerOnSharedPreferenceChangeListener(listener);
            }
            @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
                delegate.unregisterOnSharedPreferenceChangeListener(listener);
            }
        };
    }

    public static SharedPreferences.Editor editor(final SharedPreferences.Editor delegate) {
        return new SharedPreferences.Editor() {
            @Override public SharedPreferences.Editor putString(String key, String value) {
                delegate.putString(key, value); return this;
            }
            @Override public SharedPreferences.Editor putStringSet(String key, Set<String> value) {
                delegate.putStringSet(key, value); return this;
            }
            @Override public SharedPreferences.Editor putInt(String key, int value) {
                delegate.putInt(key, value); return this;
            }
            @Override public SharedPreferences.Editor putLong(String key, long value) {
                delegate.putLong(key, value); return this;
            }
            @Override public SharedPreferences.Editor putFloat(String key, float value) {
                delegate.putFloat(key, value); return this;
            }
            @Override public SharedPreferences.Editor putBoolean(String key, boolean value) {
                delegate.putBoolean(key, value); return this;
            }
            @Override public SharedPreferences.Editor remove(String key) {
                delegate.remove(key); return this;
            }
            @Override public SharedPreferences.Editor clear() {
                delegate.clear(); return this;
            }
            @Override public boolean commit() {
                synchronized (LOCK) { return delegate.commit(); }
            }
            @Override public void apply() {
                synchronized (LOCK) { delegate.apply(); }
            }
        };
    }
}
