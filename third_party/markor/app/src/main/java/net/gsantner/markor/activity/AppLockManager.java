/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.activity;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import net.gsantner.markor.widget.TodoWidgetProvider;

import other.writeily.widget.WrMarkorWidgetProvider;

/** App-wide, opt-in UI privacy gate. This does NOT encrypt the vault on disk. */
public final class AppLockManager {
    private static final String PREFS = "dpks_app_setup_v1";
    private static final String LOCK_ENABLED = "device_lock_enabled";
    private static final String SETUP_OFFERED = "setup_offered";
    private static final AppLockSession SESSION = new AppLockSession();
    private static boolean credentialFlowInProgress;

    private AppLockManager() { }

    public static boolean isDpks(final Context context) {
        return "com.dpsmpx.dpks".equals(context.getPackageName());
    }

    private static SharedPreferences preferences(final Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(final Context context) {
        return isDpks(context) && preferences(context).getBoolean(LOCK_ENABLED, false);
    }

    public static boolean isSetupOffered(final Context context) {
        return preferences(context).getBoolean(SETUP_OFFERED, false);
    }

    public static void markSetupOffered(final Context context) {
        preferences(context).edit().putBoolean(SETUP_OFFERED, true).apply();
    }

    public static boolean needsAuthentication(final Context context) {
        return SESSION.needsAuthentication(isEnabled(context));
    }

    public static int challengeEpoch() {
        return SESSION.epoch();
    }

    public static boolean isDeviceSecure(final Context context) {
        final KeyguardManager lock = (KeyguardManager) context.getSystemService(
                Context.KEYGUARD_SERVICE);
        if (lock == null) return false;
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? lock.isDeviceSecure() : lock.isKeyguardSecure();
    }

    public static void authenticate() {
        SESSION.authenticated();
    }

    public static synchronized boolean beginCredentialFlow() {
        if (credentialFlowInProgress) return false;
        credentialFlowInProgress = true;
        return true;
    }

    public static synchronized boolean isCredentialFlowInProgress() {
        return credentialFlowInProgress;
    }

    public static synchronized void endCredentialFlow() {
        credentialFlowInProgress = false;
    }

    /** Invoked when all app activities have stopped, not on in-app navigation. */
    public static void onAppBackgrounded() {
        SESSION.backgrounded();
    }

    /** Caller MUST obtain a fresh system credential result before changing the lock flag. */
    public static boolean applyVerifiedSetting(final Context context, final boolean enabled) {
        if (enabled && !isDeviceSecure(context)) return false;
        if (!preferences(context).edit().putBoolean(LOCK_ENABLED, enabled).commit()) {
            return false;
        }
        SESSION.preferenceChanged();
        // Both upstream widgets can otherwise expose personal text or filenames
        // on a launcher, outside our guarded activities.
        try {
            TodoWidgetProvider.updateTodoWidgets();
            WrMarkorWidgetProvider.updateLauncherWidgets();
        } catch (RuntimeException ignored) {
            // The persisted lock remains authoritative even if a launcher is absent.
        }
        return true;
    }
}
