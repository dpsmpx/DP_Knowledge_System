/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.activity;

import android.os.Bundle;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

/**
 * Opaque task-top guard. A separate Activity is necessary because an existing
 * editor AlertDialog has its own Window and could cover an in-content shield.
 */
public final class AppLockActivity extends MarkorBaseActivity {
    @Override
    protected void onCreate(@Nullable final Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(new FrameLayout(this));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isAppAccessLocked()) finish();
    }

    @Override
    protected void onAppUnlocked() {
        finish();
    }

    @Override
    public void onBackPressed() {
        finishAffinity(); // Cancelled entry must never reveal the previous screen.
    }
}
