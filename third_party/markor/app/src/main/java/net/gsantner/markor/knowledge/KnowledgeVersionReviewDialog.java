/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.app.Activity;
import android.widget.EditText;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;


import net.gsantner.markor.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Manual dated-pair annotations; never auto-approve facts or rewrite notes. */
final class KnowledgeVersionReviewDialog {
    private static final String[] CHOICES = {"unresolved", "possibly_changed",
            "different_contexts", "consistent_readings"};
    private static final int[] LABELS = {
            R.string.knowledge_version_unresolved, R.string.knowledge_version_possible_change,
            R.string.knowledge_version_different_contexts, R.string.knowledge_version_consistent};

    private final Activity activity;
    private final KnowledgeSpecializedReviewSession session;
    private final KnowledgeWorkspaceSession workspaceSession;
    private final File notebook;
    private final ExecutorService worker;
    private final String sourcePath;
    private final JSONObject relation;
    private final Runnable onChanged;

    KnowledgeVersionReviewDialog(final Activity activity,
                                final File notebook, final ExecutorService worker,
                                 final String sourcePath, final JSONObject relation,
                                 final Runnable onChanged) {
        this.activity = activity;
        this.session = KnowledgeSpecializedReviewSession.begin(activity, notebook);
        this.workspaceSession = KnowledgeWorkspaceSession.captureLegacy(
                activity.getNoBackupFilesDir(), notebook);
        this.notebook = notebook;
        this.worker = worker;
        this.sourcePath = sourcePath;
        this.relation = relation;
        this.onChanged = onChanged;
    }

    private interface Task {
        JSONObject run(String workspace) throws Exception;
    }

    private void async(final Task task, final Consumer<JSONObject> onSuccess) {
        if (!session.allowed()) return;
        worker.submit(() -> {
            if (!session.isOpen()) return;
            try {
                final JSONObject result = session.runWorkspace(workspaceSession, task::run);
                activity.runOnUiThread(() -> {
                    if (session.allowed()) {
                        onSuccess.accept(result);
                    }
                });
            } catch (Exception ignored) {
                // Never put original note text, paths or journal content in logs.
                activity.runOnUiThread(() -> {
                    if (session.allowed()) {
                        session.error(R.string.knowledge_version_error,
                                R.string.knowledge_version_error_detail, relation == null ? this::history : null);
                    }
                });
            }
        });
    }

    private String label(final String choice) {
        for (int i = 0; i < CHOICES.length; i++) {
            if (CHOICES[i].equals(choice)) return activity.getString(LABELS[i]);
        }
        return activity.getString(R.string.knowledge_version_unresolved);
    }

    void show() {
        if (relation == null) {
            history();
            return;
        }
        final String decisionId = relation.optString("version_review_id", "");
        if (decisionId.isEmpty()) {
            explainAndChoose();
        } else {
            async(workspace -> KnowledgePythonBridge.versionReviewDecisions(activity, workspace), data -> {
                final JSONArray active = data.optJSONArray("active");
                if (active != null) for (int i = 0; i < active.length(); i++) {
                    final JSONObject item = active.optJSONObject(i);
                    if (item != null && decisionId.equals(item.optString("journal_id"))) {
                        showActive(item);
                        return;
                    }
                }
                explainAndChoose(); // Snapshot changed; backend will revalidate on preview.
            });
        }
    }

    private void explainAndChoose() {
        session.builder()
                .setTitle(R.string.knowledge_version_title)
                .setMessage(R.string.knowledge_version_scope)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> choose())
                .show();
    }

    private void choose() {
        if (notebook == null || relation == null || sourcePath == null) {
            Toast.makeText(activity, R.string.knowledge_no_folder, Toast.LENGTH_LONG).show();
            return;
        }
        final String[] items = new String[CHOICES.length];
        for (int i = 0; i < CHOICES.length; i++) items[i] = activity.getString(LABELS[i]);
        session.builder()
                .setTitle(R.string.knowledge_version_title)
                .setItems(items, (dialog, index) -> enterReason(CHOICES[index]))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void enterReason(final String choice) {
        final EditText reason = new EditText(activity);
        final int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        reason.setPadding(pad, pad / 2, pad, pad / 2);
        reason.setSingleLine(false);
        reason.setMaxLines(4);
        reason.setHint(R.string.knowledge_version_reason);
        final AlertDialog dialog = session.builder()
                .setTitle(label(choice))
                .setView(reason)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_version_preview, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    if (!session.canAct(dialog)) return;
                    final String explanation = reason.getText().toString().trim();
                    if (explanation.isEmpty() || explanation.length() > 500) {
                        Toast.makeText(activity, R.string.knowledge_version_invalid,
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    dialog.dismiss();
                    final String selected = relation.toString();
                    async(workspace -> KnowledgePythonBridge.previewVersionReview(activity, workspace,
                            notebook.getAbsolutePath(), sourcePath, selected, choice, explanation),
                            preview -> confirm(preview, selected, choice, explanation));
                }));
        session.show(dialog);
    }

    private void confirm(final JSONObject preview, final String selected,
                         final String choice, final String reason) {
        final JSONArray sources = preview.optJSONArray("sources");
        final ArrayList<KnowledgeDecisionReviewDialog.Evidence> evidence = new ArrayList<>();
        evidence.add(new KnowledgeDecisionReviewDialog.Evidence(0,
                activity.getString(R.string.knowledge_version_warning)));
        if (sources != null) for (int i = 0; i < sources.length(); i++) {
            final JSONObject source = sources.optJSONObject(i);
            if (source == null) continue;
            evidence.add(new KnowledgeDecisionReviewDialog.Evidence(
                    R.string.knowledge_decision_source_title, source.optString("path")
                    + " · " + source.optString("locator")
                    + "\nSHA-256: " + source.optString("source_sha256")
                    + "\n" + source.optString("excerpt")));
        }
        evidence.add(new KnowledgeDecisionReviewDialog.Evidence(
                R.string.knowledge_version_reason, label(choice) + " · " + reason));
        session.builder()
                .setTitle(R.string.knowledge_version_confirm)
                .setView(KnowledgeDecisionReviewDialog.structuredPreview(activity,
                        evidence.toArray(new KnowledgeDecisionReviewDialog.Evidence[0])))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_version_confirm, (dialog, which) ->
                        async(workspace -> KnowledgePythonBridge.confirmVersionReview(activity,
                                workspace, notebook.getAbsolutePath(), sourcePath, selected,
                                choice, reason, preview.optString("preview_token"),
                                preview.optString("journal_head")), result -> {
                            Toast.makeText(activity, R.string.knowledge_version_recorded,
                                    Toast.LENGTH_LONG).show();
                            if (onChanged != null) onChanged.run();
                        })).show();
    }

    /** Works with notebook disconnected; revocation references exact decision ID. */
    void history() {
        async(workspace -> KnowledgePythonBridge.versionReviewDecisions(activity, workspace), data ->
                session.historyList(activity.getString(R.string.knowledge_version_history),
                        R.string.knowledge_version_empty, data.optJSONArray("active"),
                        data.optJSONArray("recent"), this::activeLabel,
                        event -> event.optString("op") + " · " + event.optString("time"),
                        record -> showActive(record, this::history), this::showHistoryEvent));
    }

    private String activeLabel(final JSONObject record) {
        final JSONArray sources = record.optJSONArray("sources");
        final JSONObject first = sources == null ? null : sources.optJSONObject(0);
        final JSONObject second = sources == null ? null : sources.optJSONObject(1);
        return label(record.optString("choice"))
                + " · " + (first == null ? "?" : first.optString("path"))
                + " ↔ " + (second == null ? "?" : second.optString("path"));
    }

    private void showHistoryEvent(final JSONObject event) {
        final JSONArray paths = event.optJSONArray("paths");
        final StringBuilder details = new StringBuilder(event.optString("op"));
        if (paths != null) for (int i = 0; i < paths.length(); i++) {
            details.append("\n").append(paths.optString(i));
        }
        if (event.has("choice") && !event.isNull("choice")) {
            details.append("\n").append(label(event.optString("choice")));
        }
        if (!event.optString("reason").isEmpty()) {
            details.append("\n").append(event.optString("reason"));
        }
        session.builder(this::history)
                .setTitle(R.string.knowledge_version_event)
                .setView(KnowledgeDecisionReviewDialog.structuredPreview(activity,
                        new KnowledgeDecisionReviewDialog.Evidence(0, details),
                        new KnowledgeDecisionReviewDialog.Evidence(R.string.knowledge_review_recorded_at, event.optString("time")),
                        new KnowledgeDecisionReviewDialog.Evidence(R.string.knowledge_review_event_id, event.optString("journal_id"))))
                .setPositiveButton(R.string.knowledge_editor_dock_back, (d, w) -> history()).show();
    }

    private void showActive(final JSONObject record, final Runnable back) {
        final String decision = record.optString("journal_id");
        session.builder(back)
                .setTitle(R.string.knowledge_version_history)
                .setView(KnowledgeDecisionReviewDialog.structuredPreview(activity,
                        new KnowledgeDecisionReviewDialog.Evidence(0, activity.getString(R.string.knowledge_version_offline_warning)),
                        new KnowledgeDecisionReviewDialog.Evidence(0, label(record.optString("choice"))),
                        new KnowledgeDecisionReviewDialog.Evidence(R.string.knowledge_review_recorded_reason,
                                record.optString("reason")),
                        new KnowledgeDecisionReviewDialog.Evidence(R.string.knowledge_review_event_id, decision)))
                .setNegativeButton(back == null ? android.R.string.cancel : R.string.knowledge_editor_dock_back,
                        back == null ? null : (d, w) -> back.run())
                .setPositiveButton(R.string.knowledge_version_revoke, (dialog, which) ->
                        async(workspace -> KnowledgePythonBridge.previewVersionUnreview(
                                        activity, workspace, decision),
                                preview -> revoke(preview, decision, back))).show();
    }

    private void showActive(final JSONObject record) {
        showActive(record, null);
    }

    private void revoke(final JSONObject preview, final String decision, final Runnable back) {
        session.builder(back)
                .setTitle(R.string.knowledge_version_revoke)
                .setView(KnowledgeDecisionReviewDialog.structuredPreview(activity,
                        new KnowledgeDecisionReviewDialog.Evidence(0, activity.getString(R.string.knowledge_version_revoke_warning)),
                        new KnowledgeDecisionReviewDialog.Evidence(R.string.knowledge_review_event_id, decision)))
                .setNegativeButton(android.R.string.cancel, back == null ? null : (d, w) -> back.run())
                .setPositiveButton(R.string.knowledge_version_revoke, (dialog, which) ->
                        async(workspace -> KnowledgePythonBridge.confirmVersionUnreview(activity,
                                        workspace, decision, preview.optString("preview_token"),
                                        preview.optString("journal_head")), result -> {
                                    Toast.makeText(activity, R.string.knowledge_version_withdrawn,
                                            Toast.LENGTH_LONG).show();
                                    if (onChanged != null) onChanged.run();
                                })).show();
    }
}
