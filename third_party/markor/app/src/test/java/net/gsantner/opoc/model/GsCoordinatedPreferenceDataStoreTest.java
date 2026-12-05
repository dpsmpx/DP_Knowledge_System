/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.opoc.model;

import android.content.SharedPreferences;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Collections;
import static org.junit.Assert.*;

public class GsCoordinatedPreferenceDataStoreTest {
    @Test public void typedWritesPublishUnderBarrierAndReadsUseSameFile() {
        final Map<String, Object> values = new HashMap<>();
        final int[] publications = {0};
        final SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    if ("edit".equals(method.getName())) {
                        final Map<String, Object> pending = new HashMap<>();
                        return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                                new Class<?>[]{SharedPreferences.Editor.class}, (editor, op, params) -> {
                                    if (op.getName().startsWith("put")) {
                                        pending.put((String) params[0], params[1]);
                                        return editor;
                                    }
                                    if ("apply".equals(op.getName())) {
                                        assertTrue(Thread.holdsLock(GsPreferenceWriteBarrier.LOCK));
                                        values.putAll(pending);
                                        publications[0]++;
                                        return null;
                                    }
                                    throw new AssertionError(op.getName());
                                });
                    }
                    if (method.getName().startsWith("get")) return values.getOrDefault(args[0], args[1]);
                    throw new AssertionError(method.getName());
                });
        final GsCoordinatedPreferenceDataStore store = new GsCoordinatedPreferenceDataStore(prefs);
        assertEquals(12, store.getInt("font", 12));
        store.putInt("font", 15);
        store.putBoolean("lines", true);
        store.putString("lang", "ru");
        store.putLong("long", 42L);
        store.putFloat("float", 1.5f);
        store.putStringSet("set", Collections.singleton("x"));
        assertEquals(15, store.getInt("font", 0));
        assertTrue(store.getBoolean("lines", false));
        assertEquals("ru", store.getString("lang", ""));
        assertEquals(42L, store.getLong("long", 0L));
        assertEquals(1.5f, store.getFloat("float", 0f), 0f);
        assertEquals(Collections.singleton("x"), store.getStringSet("set", Collections.emptySet()));
        assertEquals(6, publications[0]);
        assertFalse(Thread.holdsLock(GsPreferenceWriteBarrier.LOCK));
    }
}
