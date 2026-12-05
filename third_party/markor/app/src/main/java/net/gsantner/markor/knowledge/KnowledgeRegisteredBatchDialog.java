/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.widget.Toast;
import net.gsantner.markor.R;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Optional claim-only review of explicitly selected candidates. */
final class KnowledgeRegisteredBatchDialog {
    private final KnowledgeHubActivity activity;
    private final File notebook;
    private final ExecutorService worker;
    private final KnowledgeSpecializedReviewSession session;
    private final String candidates;
    private final Runnable changed;
    private boolean busy;

    KnowledgeRegisteredBatchDialog(KnowledgeHubActivity activity, File notebook,
            ExecutorService worker, String candidates, Runnable changed) {
        this.activity = activity;
        this.notebook = notebook;
        this.worker = worker;
        this.candidates = candidates;
        this.changed = changed;
        this.session = KnowledgeSpecializedReviewSession.begin(activity, notebook);
    }

    private interface Task { JSONObject run(String workspace) throws Exception; }

    private void error() {
        session.error(R.string.knowledge_policy_batch_title, R.string.knowledge_policy_error, this::show);
    }

    private void async(Task task, Consumer<JSONObject> done) {
        if (busy || !session.allowed()) return;
        busy = true;
        Toast.makeText(activity, R.string.knowledge_policy_loading, Toast.LENGTH_SHORT).show();
        worker.submit(() -> {
            JSONObject result = null;
            try {
                if (session.isOpen() && activity.policyDialogAvailable(notebook))
                    result = session.runWorkspace(session.workspace(), task::run);
            } catch (Exception ignored) { /* No private evidence in logs. */ }
            final JSONObject response = result;
            activity.runOnUiThread(() -> {
                busy = false;
                if (!session.allowed()) return;
                if (response == null) error();
                else done.accept(response);
            });
        });
    }

    void show() {
        async(workspace -> KnowledgePythonBridge.policyRegistry(activity, workspace), registry -> {
            final JSONArray records = registry.optJSONArray("policies");
            if (!"dpksys.policy_registry.v1".equals(registry.optString("protocol"))
                    || records == null || records.length() > 128) { error(); return; }
            final ArrayList<JSONObject> active = new ArrayList<>();
            final ArrayList<CharSequence> labels = new ArrayList<>();
            for (int i = 0; i < records.length(); i++) {
                final JSONObject record = records.optJSONObject(i);
                final JSONObject p = record == null ? null : record.optJSONObject("policy");
                if (p == null) { error(); return; }
                if (!record.isNull("revoked_by") || !p.optBoolean("enabled")) continue;
                active.add(record);
                labels.add(activity.getString(R.string.knowledge_policy_summary, p.optString("id"),
                        p.optInt("revision"), p.optString("scope"), p.optString("predicates"), p.optInt("max_batch")));
            }
            final androidx.appcompat.app.AlertDialog.Builder builder = session.builder()
                    .setTitle(R.string.knowledge_policy_batch_title)
                    .setNegativeButton(android.R.string.cancel, null);
            if (active.isEmpty()) builder.setMessage(R.string.knowledge_policy_batch_empty);
            else builder.setItems(labels.toArray(new CharSequence[0]), (d, w) -> preview(active.get(w)));
            builder.show();
        });
    }

    private JSONObject request(String policyId) throws Exception {
        final JSONArray chosen = new JSONArray(candidates);
        if (chosen.length() < 2 || chosen.length() > 8) throw new IOException("Invalid batch size");
        final JSONArray selections = new JSONArray();
        for (int i = 0; i < chosen.length(); i++) {
            if (!session.isOpen()) throw new IOException("Review closed");
            selections.put(activity.policyBatchSelection(notebook, chosen.getJSONObject(i)));
        }
        return new JSONObject().put("policy_id", policyId).put("selections", selections);
    }

    private void preview(JSONObject record) {
        final JSONObject policy = record.optJSONObject("policy");
        if (policy == null) { error(); return; }
        final String policyId = policy.optString("id"), grant = record.optString("grant_id");
        async(workspace -> {
            final String request = request(policyId).toString();
            if (!session.isOpen()) throw new IOException("Review closed");
            final JSONObject report = KnowledgePythonBridge.previewRegisteredPolicyBatch(
                    activity, workspace, notebook.getAbsolutePath(), request, grant);
            // Keep the exact request local to the dialog; never persist it.
            return new JSONObject().put("request", request).put("report", report);
        }, packet -> {
            try {
                final JSONObject report = packet.getJSONObject("report");
                final String request = packet.getString("request");
                final JSONArray chosen = new JSONArray(candidates);
                final JSONArray items = report.getJSONArray("items");
                if (!"dpksys.review_policy.v1".equals(report.optString("protocol"))
                        || !report.optBoolean("read_only") || report.optBoolean("automatic", true)
                        || !report.optBoolean("requires_human_confirmation")
                        || items.length() != chosen.length()) { error(); return; }
                final StringBuilder detail = new StringBuilder();
                if ("rejected".equals(report.optString("status"))) {
                    detail.append(activity.getString(R.string.knowledge_policy_batch_rejected)).append("\n\n");
                    for (int i = 0; i < items.length(); i++) {
                        detail.append(chosen.getJSONObject(i).getString("path")).append(" · ")
                                .append(chosen.getJSONObject(i).optString("locator")).append("\n")
                                .append(activity.getString(items.getJSONObject(i).getBoolean("eligible")
                                        ? R.string.knowledge_policy_batch_eligible : R.string.knowledge_policy_batch_ineligible))
                                .append("\n\n");
                    }
                    session.builder().setTitle(R.string.knowledge_policy_batch_title)
                            .setMessage(detail).setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.knowledge_editor_dock_back, (d, w) -> show()).show();
                    return;
                }
                if (!"eligible".equals(report.optString("status")) || !grant.equals(report.getString("grant_id"))
                        || !policyId.equals(report.getString("policy_id"))
                        || policy.getInt("revision") != report.getInt("revision")
                        || !report.getString("preview_sha256").matches("[0-9a-f]{64}")) { error(); return; }
                detail.append(activity.getString(R.string.knowledge_policy_batch_notice)).append("\n\n")
                        .append(policyId).append(" · v").append(report.getInt("revision")).append("\n")
                        .append(grant).append("\n\n");
                final JSONArray selected = new JSONObject(request).getJSONArray("selections");
                for (int i = 0; i < items.length(); i++) {
                    final JSONObject row = items.getJSONObject(i);
                    final JSONObject original = selected.getJSONObject(i);
                    for (String key : new String[]{"path", "sha256", "fragment_id"})
                        if (!original.getString(key).equals(row.getString(key))) throw new IOException("Preview changed");
                    if (!"claim".equals(row.getString("role"))
                            || !chosen.getJSONObject(i).getString("reading_id").equals(row.getString("reading_id")))
                        throw new IOException("Candidate reading changed");
                    detail.append(row.getString("path")).append("\n").append(row.getString("source"))
                            .append("\n").append(row.getString("ksf")).append("\n\n");
                }
                session.builder().setTitle(R.string.knowledge_policy_batch_title)
                        .setMessage(detail).setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.knowledge_policy_batch_confirm, (d, w) ->
                                commit(policyId, grant, request, report, items.length())).show();
            } catch (Exception invalid) { error(); }
        });
    }

    private void commit(String policyId, String grant, String approvedRequest, JSONObject preview, int count) {
        async(workspace -> {
            // Revalidate the book guard and every selected byte before core recheck.
            if (!approvedRequest.equals(request(policyId).toString()) || !session.isOpen())
                throw new IOException("Policy source changed");
            return KnowledgePythonBridge.recordRegisteredPolicyBatch(activity, workspace,
                    notebook.getAbsolutePath(), approvedRequest, grant, preview.getString("preview_sha256"));
        }, result -> {
            if (!"dpksys.review_policy.v1".equals(result.optString("protocol"))
                    || !"applied".equals(result.optString("status")) || result.optBoolean("automatic", true)
                    || !grant.equals(result.optString("grant_id")) || result.optInt("count") != count
                    || result.optString("journal_id").isEmpty()) { error(); return; }
            changed.run();
            session.builder().setTitle(R.string.knowledge_policy_batch_title)
                    .setMessage(activity.getString(R.string.knowledge_policy_batch_saved, count, result.optString("journal_id")))
                    .setPositiveButton(android.R.string.ok, null).show();
        });
    }
}
