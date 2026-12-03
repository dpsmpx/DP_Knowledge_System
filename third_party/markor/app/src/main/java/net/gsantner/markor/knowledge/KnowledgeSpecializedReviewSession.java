/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.app.Activity;
import android.content.DialogInterface;
import android.view.Window;
import android.view.WindowManager;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.function.BooleanSupplier;

/** One transient human-review flow; no decision or source authority. */
final class KnowledgeSpecializedReviewSession {
    private final Activity activity;
    private final BooleanSupplier access;
    private volatile boolean closed;
    private AlertDialog current;

    KnowledgeSpecializedReviewSession(final Activity activity, final BooleanSupplier access) {
        this.activity = activity;
        this.access = access;
    }

    static KnowledgeSpecializedReviewSession begin(final Activity activity, final File notebook) {
        if (activity instanceof KnowledgeHubActivity) {
            return ((KnowledgeHubActivity) activity).beginSpecializedReview(notebook);
        }
        if (activity instanceof KnowledgeDocumentActivity) {
            return ((KnowledgeDocumentActivity) activity).beginSpecializedReview(notebook);
        }
        return new KnowledgeSpecializedReviewSession(activity, () -> false);
    }

    /** UI thread only: also checks current foreground, lock and selected notebook. */
    boolean allowed() {
        return !closed && !activity.isFinishing() && !activity.isDestroyed() && access.getAsBoolean();
    }

    /** Worker-side cancellation gate: do not touch views or lifecycle off the UI thread. */
    boolean isOpen() {
        return !closed;
    }

    boolean canAct(final DialogInterface dialog) {
        return allowed() && current == dialog && current != null && current.isShowing();
    }

    void close() {
        closed = true;
        final AlertDialog previous = current;
        current = null;
        if (previous != null) previous.dismiss();
    }

    void show(final AlertDialog dialog) {
        if (!allowed()) return;
        final AlertDialog previous = current;
        current = dialog;
        if (previous != null && previous != dialog) previous.dismiss();
        final Window window = dialog.getWindow();
        if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(dismissed -> {
            if (current == dialog) current = null;
        });
        dialog.show();
    }

    AlertDialog.Builder builder() {
        return new MaterialAlertDialogBuilder(activity) {
            private DialogInterface.OnClickListener guarded(final DialogInterface.OnClickListener action) {
                if (action == null) return null;
                return (dialog, which) -> {
                    if (canAct(dialog)) action.onClick(dialog, which);
                };
            }

            @Override public MaterialAlertDialogBuilder setPositiveButton(final int textId,
                    final DialogInterface.OnClickListener action) {
                return super.setPositiveButton(textId, guarded(action));
            }

            @Override public MaterialAlertDialogBuilder setNegativeButton(final int textId,
                    final DialogInterface.OnClickListener action) {
                return super.setNegativeButton(textId, guarded(action));
            }

            @Override public MaterialAlertDialogBuilder setNeutralButton(final int textId,
                    final DialogInterface.OnClickListener action) {
                return super.setNeutralButton(textId, guarded(action));
            }

            @Override public MaterialAlertDialogBuilder setItems(final CharSequence[] items,
                    final DialogInterface.OnClickListener action) {
                return super.setItems(items, guarded(action));
            }

            @Override public AlertDialog show() {
                final AlertDialog dialog = create();
                KnowledgeSpecializedReviewSession.this.show(dialog);
                return dialog;
            }
        };
    }
}
