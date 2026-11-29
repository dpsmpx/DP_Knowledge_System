/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.annotation.Nullable;

import net.gsantner.markor.activity.AppLockManager;
import net.gsantner.markor.activity.MarkorBaseActivity;

/**
 * Public, data-free deep-link gateway. It exposes no book contents or private notes;
 * authentication and hash verification happen before the destination displays evidence.
 */
public final class KnowledgeBookLinkActivity extends MarkorBaseActivity {
    private KnowledgeBookNoteLink.Reference pending;
    private boolean dispatched;

    @Override protected void onCreate(@Nullable final Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        final TextView waiting = new TextView(this);
        waiting.setPadding(32, 32, 32, 32);
        waiting.setText("Проверяю ссылку на книгу DPKS…");
        setContentView(waiting);
        if (!AppLockManager.isDpks(this)) {
            finish();
            return;
        }
        final Intent intent = getIntent();
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            waiting.setText("Некорректный переход к книге.");
            return;
        }
        pending = KnowledgeBookNoteLink.parse(intent.getDataString());
        if (pending == null) waiting.setText("Некорректная ссылка на источник.");
        dispatchAfterUnlock();
    }

    @Override protected void onResume() {
        super.onResume();
        dispatchAfterUnlock();
    }

    @Override protected void onAppUnlocked() { dispatchAfterUnlock(); }

    private void dispatchAfterUnlock() {
        if (pending == null || dispatched || isFinishing() || isAppAccessLocked()) return;
        dispatched = true;
        final Intent book = new Intent(this, KnowledgeBooksActivity.class);
        book.putExtra(KnowledgeBookNoteLink.EXTRA_URI, pending.uri);
        startActivity(book);
        finish();
    }
}
