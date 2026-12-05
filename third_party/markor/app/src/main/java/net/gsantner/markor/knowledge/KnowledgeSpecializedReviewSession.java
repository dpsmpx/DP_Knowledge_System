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

import org.json.JSONArray;
import org.json.JSONObject;

import net.gsantner.markor.R;
import net.gsantner.markor.model.AppSettings;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.BooleanSupplier;

/** One transient human-review flow; no decision or source authority. */
final class KnowledgeSpecializedReviewSession {
    private final Activity activity;
    private final long selectionEpoch;
    private final KnowledgeWorkspaceSession workspace;
    private final BooleanSupplier access;
    private volatile boolean closed;
    private AlertDialog current;

    KnowledgeSpecializedReviewSession(final Activity activity, final long selectionEpoch, final KnowledgeWorkspaceSession workspace, final BooleanSupplier access) {
        this.workspace = workspace;
        this.selectionEpoch = selectionEpoch;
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
        return new KnowledgeSpecializedReviewSession(activity, -1L, null, () -> false);
    }

    KnowledgeWorkspaceSession workspace() { return workspace; }

    /** UI thread only: also checks current foreground, lock and selected notebook. */
    boolean allowed() {
        return isOpen() && !activity.isFinishing() && !activity.isDestroyed() && access.getAsBoolean();
    }

    /** Worker-side cancellation gate: do not touch views or lifecycle off the UI thread. */
    boolean isOpen() {
        return !closed && KnowledgeWorkspaceOperations.isSelectionCurrent(selectionEpoch);
    }

    /** Worker-only: recheck closure after waiting on the workspace monitor.
     * The operation receives the path only for synchronous use. */
    <T> T runWorkspace(final KnowledgeWorkspaceSession workspace,
            final KnowledgeWorkspaceSession.Operation<T, Exception> operation) throws Exception {
        if (workspace == null || workspace != this.workspace) throw new IOException("Review route unavailable");
        return workspace.withPath(() -> AppSettings.get(activity).getNotebookDirectory(), path -> {
            if (!isOpen()) throw new IOException("Review session closed");
            return operation.run(path);
        });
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

    /** Snapshot row identity is retained even if the input contains malformed entries.
     * Active decisions and historical events share presentation, not action handlers. */
    void historyList(final CharSequence title, final int emptyMessage,
                     final JSONArray active, final JSONArray recent,
                     final Function<JSONObject, String> activeLabel,
                     final Function<JSONObject, String> eventLabel,
                     final Consumer<JSONObject> openActive,
                     final Consumer<JSONObject> openEvent) {
        if (!allowed()) return;
        final ArrayList<CharSequence> labels = new ArrayList<>();
        final ArrayList<Runnable> actions = new ArrayList<>();
        appendRows(active, R.string.knowledge_decisions_active, activeLabel, openActive,
                labels, actions);
        appendRows(recent, R.string.knowledge_decisions_history, eventLabel, openEvent,
                labels, actions);
        final AlertDialog.Builder list = builder().setTitle(title)
                .setNegativeButton(android.R.string.cancel, null);
        if (labels.isEmpty()) list.setMessage(emptyMessage);
        else list.setItems(labels.toArray(new CharSequence[0]), (dialog, index) -> {
            if (index >= 0 && index < actions.size()) actions.get(index).run();
        });
        list.show();
    }

    private void appendRows(final JSONArray records, final int category,
                            final Function<JSONObject, String> label,
                            final Consumer<JSONObject> open,
                            final ArrayList<CharSequence> labels,
                            final ArrayList<Runnable> actions) {
        if (records == null) return;
        for (int i = 0; i < records.length(); i++) {
            final JSONObject record = records.optJSONObject(i);
            if (record == null) continue;
            labels.add(activity.getString(category) + " · " + label.apply(record));
            actions.add(() -> open.accept(record));
        }
    }

    /** Cancel gestures follow the same read-only return route as explicit Back.
     * Programmatic dismissal (including lock or pause) never navigates. */
    AlertDialog.Builder builder(final Runnable back) {
        final AlertDialog.Builder builder = builder();
        if (back != null) builder.setOnCancelListener(dialog -> {
            if (allowed() && current == dialog) back.run();
        });
        return builder;
    }

    /** Never retries a failed write; only explicit navigation to a fresh read. */
    void error(final int title, final int message, final Runnable recovery) {
        if (!allowed()) return;
        final AlertDialog.Builder dialog = builder()
                .setTitle(title)
                .setMessage(activity.getString(message) + "\n\n"
                        + activity.getString(R.string.knowledge_review_error_check_journal));
        if (recovery == null) dialog.setPositiveButton(android.R.string.ok, null);
        else dialog.setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_review_reload_journal, (d, w) -> recovery.run());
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
