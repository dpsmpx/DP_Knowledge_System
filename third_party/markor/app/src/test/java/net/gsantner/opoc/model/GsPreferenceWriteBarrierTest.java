/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.opoc.model;

import android.content.SharedPreferences;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;

public class GsPreferenceWriteBarrierTest {
    @Test public void readThroughViewCoordinatesBothPublicationMethodsAndListeners() {
        final Map<String, Object> values = new HashMap<>();
        final int[] counts = new int[4];
        final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {};
        final SharedPreferences raw = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getAll": return new HashMap<>(values);
                        case "getInt": return values.getOrDefault(args[0], args[1]);
                        case "contains": return values.containsKey(args[0]);
                        case "registerOnSharedPreferenceChangeListener":
                            assertSame(listener, args[0]); counts[2]++; return null;
                        case "unregisterOnSharedPreferenceChangeListener":
                            assertSame(listener, args[0]); counts[3]++; return null;
                        case "edit":
                            final Map<String, Object> pending = new HashMap<>();
                            return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                                    new Class<?>[]{SharedPreferences.Editor.class}, (editor, op, params) -> {
                                        switch (op.getName()) {
                                            case "putInt": pending.put((String) params[0], params[1]); return editor;
                                            case "commit":
                                            case "apply":
                                                assertTrue(Thread.holdsLock(GsPreferenceWriteBarrier.LOCK));
                                                values.putAll(pending);
                                                if ("commit".equals(op.getName())) { counts[0]++; return true; }
                                                counts[1]++; return null;
                                            default: throw new AssertionError(op.getName());
                                        }
                                    });
                        default: throw new AssertionError(method.getName());
                    }
                });
        final SharedPreferences view = GsPreferenceWriteBarrier.coordinated(raw);
        assertFalse(view.contains("font"));
        assertTrue(view.edit().putInt("font", 15).commit());
        view.edit().putInt("font", 16).apply();
        assertEquals(16, raw.getInt("font", 0));
        assertEquals(16, view.getInt("font", 0));
        assertEquals(raw.getAll(), view.getAll());
        view.registerOnSharedPreferenceChangeListener(listener);
        view.unregisterOnSharedPreferenceChangeListener(listener);
        assertArrayEquals(new int[]{1, 1, 1, 1}, counts);
        assertFalse(Thread.holdsLock(GsPreferenceWriteBarrier.LOCK));
    }
}
