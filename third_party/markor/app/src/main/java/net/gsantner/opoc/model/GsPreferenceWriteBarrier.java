/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.opoc.model;

import android.content.SharedPreferences;
import java.util.Set;

/** Short process-local publication barrier for property backend writes.
 * Never hold this while doing archive verification or acquiring a workspace
 * operation lock. Raw SharedPreferences and other processes are not covered. */
public final class GsPreferenceWriteBarrier {
    public static final Object LOCK = new Object();
    private GsPreferenceWriteBarrier() { }

    static SharedPreferences.Editor editor(final SharedPreferences.Editor delegate) {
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
