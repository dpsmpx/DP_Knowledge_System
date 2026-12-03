/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.text.InputFilter;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import net.gsantner.markor.R;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Human-confirmed grant management only; no automatic execution. */
final class KnowledgePolicyRegistryDialog {
    private final KnowledgeHubActivity activity;
    private final KnowledgeSpecializedReviewSession session;
    private final KnowledgeWorkspaceSession workspaceSession;
    private final File notebook;
    private final ExecutorService worker;
    private final Runnable changed;
    private boolean busy;

    KnowledgePolicyRegistryDialog(KnowledgeHubActivity activity,
                                File notebook, ExecutorService worker, Runnable changed) {
        this.activity = activity;
        this.session = KnowledgeSpecializedReviewSession.begin(activity, notebook);
        this.workspaceSession = KnowledgeWorkspaceSession.captureLegacy(
                activity.getNoBackupFilesDir(), notebook);
        this.notebook = notebook;
        this.worker = worker;
        this.changed = changed;
    }

    private String s(int id) { return activity.getString(id); }

    private interface Task { JSONObject run(String workspace) throws Exception; }

    private void error() {
        session.error(R.string.knowledge_policy_title, R.string.knowledge_policy_error, this::show);
    }

    private void async(Task task, Consumer<JSONObject> done) {
        if (busy || !session.allowed() || !activity.policyDialogAvailable(notebook)) return;
        busy = true;
        Toast.makeText(activity, R.string.knowledge_policy_loading, Toast.LENGTH_SHORT).show();
        worker.submit(() -> {
            JSONObject result = null;
            try {
                if (session.isOpen() && activity.policyDialogAvailable(notebook)) result = session.runWorkspace(workspaceSession, task::run);
            } catch (Exception ignored) {
                // Source paths, excerpts and journal content never reach logs.
            }
            final JSONObject response = result;
            activity.runOnUiThread(() -> {
                busy = false;
                if (!session.allowed() || !activity.policyDialogAvailable(notebook)) return;
                if (response == null
                        || !"dpksys.policy_registry.v1".equals(response.optString("protocol"))) error();
                else done.accept(response);
            });
        });
    }

    void show() {
        async(workspace -> KnowledgePythonBridge.policyRegistry(activity, workspace), this::showList);
    }

    private boolean revoked(JSONObject record) {
        return !record.isNull("revoked_by");
    }

    private String details(JSONObject record) {
        final JSONObject p = record.optJSONObject("policy");
        if (p == null) return "";
        return activity.getString(R.string.knowledge_policy_summary, p.optString("id"),
                p.optInt("revision"), p.optString("scope"), p.optString("predicates"),
                p.optInt("max_batch")) + "\n"
                + s(revoked(record) ? R.string.knowledge_policy_revoked : R.string.knowledge_policy_active)
                + "\n" + record.optString("grant_id") + "\n" + record.optString("policy_sha256")
                + (revoked(record) ? "\n" + record.optString("revoked_by") : "");
    }

    private void showList(JSONObject data) {
        final JSONArray policies = data.optJSONArray("policies");
        if (policies == null || policies.length() > 128) { error(); return; }
        final String[] labels = new String[policies.length()];
        for (int i = 0; i < labels.length; i++) {
            final JSONObject record = policies.optJSONObject(i);
            final JSONObject p = record == null ? null : record.optJSONObject("policy");
            if (p == null) { error(); return; }
            labels[i] = p.optString("id") + " · v" + p.optInt("revision") + " · "
                    + s(revoked(record) ? R.string.knowledge_policy_revoked : R.string.knowledge_policy_active);
        }
        final AlertDialog.Builder builder = session.builder()
                .setTitle(R.string.knowledge_policy_title)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_policy_new, (d, w) -> edit(null));
        if (labels.length == 0) builder.setMessage(R.string.knowledge_policy_empty);
        else builder.setItems(labels, (d, which) -> showRecord(policies.optJSONObject(which)));
        builder.show();
    }

    private void showRecord(JSONObject record) {
        if (record == null) { error(); return; }
        final AlertDialog.Builder builder = session.builder(this::show)
                .setTitle(R.string.knowledge_policy_title)
                .setView(KnowledgeDecisionReviewDialog.structuredPreview(activity,
                        new KnowledgeDecisionReviewDialog.Evidence(0, s(R.string.knowledge_policy_warning)),
                        new KnowledgeDecisionReviewDialog.Evidence(0, details(record))))
                .setNegativeButton(R.string.knowledge_editor_dock_back, (d, w) -> show())
                .setPositiveButton(R.string.knowledge_policy_revision, (d, w) -> edit(record));
        if (!revoked(record)) builder.setNeutralButton(R.string.knowledge_policy_revoke,
                (d, w) -> previewRevoke(record));
        builder.show();
    }

    private EditText field(LinearLayout fields, int hint, String initial, int max) {
        final TextView label = new TextView(activity);
        label.setText(hint);
        fields.addView(label);
        final EditText edit = new EditText(activity);
        edit.setSingleLine(true);
        edit.setHint(hint);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        edit.setText(initial);
        fields.addView(edit);
        return edit;
    }

    private void edit(JSONObject prior) {
        if (!activity.policyDialogAvailable(notebook)) return;
        if (notebook == null || !notebook.isDirectory()) {
            Toast.makeText(activity, R.string.knowledge_no_folder, Toast.LENGTH_LONG).show();
            return;
        }
        final JSONObject old = prior == null ? null : prior.optJSONObject("policy");
        if (prior != null && old == null) { error(); return; }
        final int revision = old == null ? 1 : old.optInt("revision") + 1;
        final String expected = prior == null ? null : prior.optString("grant_id");
        final LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.VERTICAL);
        final int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        fields.setPadding(pad, pad, pad, pad);
        final EditText id = field(fields, R.string.knowledge_policy_id,
                old == null ? "" : old.optString("id"), 64);
        id.setEnabled(old == null);
        final EditText scope = field(fields, R.string.knowledge_policy_scope,
                old == null ? "" : old.optString("scope"), 512);
        final JSONArray existing = old == null ? null : old.optJSONArray("predicates");
        final StringBuilder initialPredicates = new StringBuilder();
        if (existing != null) for (int i = 0; i < existing.length(); i++) {
            if (i > 0) initialPredicates.append(", ");
            initialPredicates.append(existing.optString(i));
        }
        final EditText predicates = field(fields, R.string.knowledge_policy_predicates,
                initialPredicates.toString(), 1100);
        final EditText budget = field(fields, R.string.knowledge_policy_budget,
                old == null ? "2" : old.optString("max_batch"), 1);
        budget.setInputType(InputType.TYPE_CLASS_NUMBER);
        final ScrollView scroll = new ScrollView(activity);
        scroll.addView(fields);
        final AlertDialog form = session.builder()
                .setTitle(old == null ? R.string.knowledge_policy_new : R.string.knowledge_policy_revision)
                .setMessage(R.string.knowledge_policy_warning)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_policy_preview, null).create();
        form.setOnShowListener(ignored -> form.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    if (!session.canAct(form)) return;
                    if (!activity.policyDialogAvailable(notebook)) { form.dismiss(); return; }
                    try {
                        final JSONArray allowed = new JSONArray();
                        for (String part : predicates.getText().toString().split(",", -1)) {
                            if (part.trim().isEmpty()) throw new IllegalArgumentException();
                            allowed.put(part.trim());
                        }
                        final JSONObject policy = new JSONObject()
                                .put("version", 1).put("id", id.getText().toString().trim())
                                .put("revision", revision).put("enabled", true)
                                .put("scope", scope.getText().toString().trim())
                                .put("predicates", allowed)
                                .put("max_batch", Integer.parseInt(budget.getText().toString()));
                        final String serialized = policy.toString();
                        form.dismiss();
                        async(workspace -> KnowledgePythonBridge.previewPolicyGrant(activity, workspace,
                                notebook.getAbsolutePath(), serialized, expected),
                                preview -> confirmGrant(preview, serialized, expected));
                    } catch (Exception invalid) {
                        // Keep the editable fields available for local input corrections.
                        Toast.makeText(activity, R.string.knowledge_policy_error, Toast.LENGTH_LONG).show();
                    }
                }));
        session.show(form);
    }

    private void confirmGrant(JSONObject preview, String policy, String expected) {
        if (!"policy_grant".equals(preview.optString("operation"))
                || !preview.optBoolean("read_only") || !preview.optBoolean("requires_human_confirmation")) {
            error(); return;
        }
        final JSONObject data = preview.optJSONObject("data");
        final JSONObject p = data == null ? null : data.optJSONObject("policy");
        if (p == null) { error(); return; }
        final String message = activity.getString(R.string.knowledge_policy_summary,
                p.optString("id"), p.optInt("revision"), p.optString("scope"),
                p.optString("predicates"), p.optInt("max_batch"));
        session.builder()
                .setTitle(R.string.knowledge_policy_preview)
                .setView(KnowledgeDecisionReviewDialog.structuredPreview(activity,
                        new KnowledgeDecisionReviewDialog.Evidence(0, s(R.string.knowledge_policy_warning)),
                        new KnowledgeDecisionReviewDialog.Evidence(0, message),
                        new KnowledgeDecisionReviewDialog.Evidence(0, notebook.getAbsolutePath())))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_policy_confirm, (d, w) ->
                        async(workspace -> KnowledgePythonBridge.confirmPolicyGrant(activity, workspace,
                                notebook.getAbsolutePath(), policy, expected,
                                preview.getString("preview_sha256")),
                                response -> afterWrite(response, "policy_grant")))
                .show();
    }

    private void previewRevoke(JSONObject record) {
        final JSONObject p = record.optJSONObject("policy");
        if (p == null) { error(); return; }
        final String id = p.optString("id"), grant = record.optString("grant_id");
        async(workspace -> KnowledgePythonBridge.previewPolicyRevoke(activity, workspace, id, grant),
                preview -> {
                    if (!"policy_revoke".equals(preview.optString("operation"))
                            || !preview.optBoolean("read_only")
                            || !preview.optBoolean("requires_human_confirmation")) { error(); return; }
                    session.builder(this::show)
                            .setTitle(R.string.knowledge_policy_revoke)
                            .setView(KnowledgeDecisionReviewDialog.structuredPreview(activity,
                                    new KnowledgeDecisionReviewDialog.Evidence(0, s(R.string.knowledge_policy_revoke_warning)),
                                    new KnowledgeDecisionReviewDialog.Evidence(R.string.knowledge_review_event_id, grant),
                                    new KnowledgeDecisionReviewDialog.Evidence(0, details(record))))
                            .setNegativeButton(android.R.string.cancel, (d, w) -> show())
                            .setPositiveButton(R.string.knowledge_policy_revoke, (d, w) ->
                                    async(workspace -> KnowledgePythonBridge.confirmPolicyRevoke(activity,
                                            workspace, id, grant, preview.getString("preview_sha256")),
                                            response -> afterWrite(response, "policy_revoke")))
                            .show();
                });
    }

    private void afterWrite(JSONObject response, String expected) {
        if (!expected.equals(response.optString("operation"))
                || !"applied".equals(response.optString("status"))
                || response.optString("journal_id").isEmpty()) { error(); return; }
        Toast.makeText(activity, R.string.knowledge_policy_saved, Toast.LENGTH_LONG).show();
        changed.run();
        show();
    }
}
