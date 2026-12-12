/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Thin Android transport to the *actual* Python ksys package, without a
 * separate Java reimplementation of its source or knowledge semantics.
 * Invoke from a worker thread. Only the caller owns the original Markdown.
 */
public final class KnowledgePythonBridge {
    // Journal mutations from different activities/workers must not replay
    // the same head concurrently. This is an in-process transport guard.
    private static final Object JOURNAL_WRITE_LOCK = new Object();

    private KnowledgePythonBridge() {
    }

    public interface BulkProgress {
        boolean onProgress(int processed);
    }

    public static JSONObject analyzeVault(final Context context, final String workspace,
                                          final String notebook, final BulkProgress progress)
            throws JSONException {
        return invoke(context, "analyze_vault", workspace, notebook, progress);
    }

    public static JSONObject reviewQueue(final Context context, final String workspace,
                                         final int offset) throws JSONException {
        return reviewQueue(context, workspace, offset, "");
    }

    public static JSONObject reviewQueue(final Context context, final String workspace,
                                         final int offset, final String search) throws JSONException {
        return invoke(context, "review_queue", workspace, offset, search);
    }

    public static JSONObject relationships(final Context context, final String workspace,
                                           final String relativePath, final String notebook)
            throws JSONException {
        return invoke(context, "note_relationships", workspace, relativePath, notebook);
    }

    /** Strict manual entity lifecycle: no inferred merges or Markdown changes. */
    public static JSONObject entityAliasWorkspace(final Context context, final String workspace,
                                                 final String notebook, final String alias,
                                                 final String canonical) throws JSONException {
        return invoke(context, "entity_alias_workspace", workspace, notebook, alias, canonical);
    }

    public static JSONObject entityAliasDecisions(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "entity_alias_decisions", workspace);
    }

    public static JSONObject previewEntityAlias(final Context context, final String workspace,
                                                final String notebook, final String alias,
                                                final String canonical, final String aliasPath,
                                                final String aliasFragment, final String canonicalPath,
                                                final String canonicalFragment, final String reason)
            throws JSONException {
        return invoke(context, "preview_entity_alias", workspace, notebook, alias, canonical,
                aliasPath, aliasFragment, canonicalPath, canonicalFragment, reason);
    }

    public static JSONObject confirmEntityAlias(final Context context, final String workspace,
                                                final String notebook, final String alias,
                                                final String canonical, final String aliasPath,
                                                final String aliasFragment, final String canonicalPath,
                                                final String canonicalFragment, final String reason,
                                                final String token, final String expectedHead)
            throws JSONException {
        return invoke(context, "record_entity_alias", workspace, notebook, alias, canonical,
                aliasPath, aliasFragment, canonicalPath, canonicalFragment, reason,
                token, expectedHead);
    }

    public static JSONObject previewEntityUnalias(final Context context, final String workspace,
                                                  final String alias) throws JSONException {
        return invoke(context, "preview_entity_unalias", workspace, alias);
    }

    public static JSONObject confirmEntityUnalias(final Context context, final String workspace,
                                                  final String alias, final String token,
                                                  final String expectedHead) throws JSONException {
        return invoke(context, "record_entity_unalias", workspace, alias, token, expectedHead);
    }

    /** Explicit, reversible common-upstream source annotations (not truth votes). */
    public static JSONObject sourceLineageDecisions(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "source_lineage_decisions", workspace);
    }

    public static JSONObject previewSourceLink(final Context context, final String workspace,
                                               final String notebook, final String firstPath,
                                               final String secondPath, final String reason)
            throws JSONException {
        return invoke(context, "preview_source_link", workspace, notebook,
                firstPath, secondPath, reason);
    }

    public static JSONObject confirmSourceLink(final Context context, final String workspace,
                                               final String notebook, final String firstPath,
                                               final String secondPath, final String reason,
                                               final String token, final String expectedHead)
            throws JSONException {
        return invoke(context, "record_source_link", workspace, notebook,
                firstPath, secondPath, reason, token, expectedHead);
    }

    public static JSONObject previewSourceUnlink(final Context context, final String workspace,
                                                 final String decisionId) throws JSONException {
        return invoke(context, "preview_source_unlink", workspace, decisionId);
    }

    public static JSONObject confirmSourceUnlink(final Context context, final String workspace,
                                                 final String decisionId, final String token,
                                                 final String expectedHead) throws JSONException {
        return invoke(context, "record_source_unlink", workspace, decisionId,
                token, expectedHead);
    }

    /** User-authored source *type*, never a reliability score or fact approval. */
    public static JSONObject sourceAssessmentDecisions(final Context context,
                                                       final String workspace) throws JSONException {
        return invoke(context, "source_assessment_decisions", workspace);
    }

    public static JSONObject previewSourceAssessment(final Context context, final String workspace,
                                                     final String notebook, final String path,
                                                     final String kind, final String reason)
            throws JSONException {
        return invoke(context, "preview_source_assessment", workspace, notebook,
                path, kind, reason);
    }

    public static JSONObject confirmSourceAssessment(final Context context, final String workspace,
                                                     final String notebook, final String path,
                                                     final String kind, final String reason,
                                                     final String token, final String expectedHead)
            throws JSONException {
        return invoke(context, "record_source_assessment", workspace, notebook,
                path, kind, reason, token, expectedHead);
    }

    public static JSONObject previewSourceUnassessment(final Context context, final String workspace,
                                                       final String decisionId) throws JSONException {
        return invoke(context, "preview_source_unassessment", workspace, decisionId);
    }

    public static JSONObject confirmSourceUnassessment(final Context context, final String workspace,
                                                       final String decisionId, final String token,
                                                       final String expectedHead) throws JSONException {
        return invoke(context, "record_source_unassessment", workspace, decisionId,
                token, expectedHead);
    }

    public static JSONObject policyRegistry(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "policy_registry_list", workspace);
    }

    public static JSONObject previewPolicyGrant(final Context context, final String workspace,
            final String notebook, final String policy, final String previousGrant) throws JSONException {
        return invoke(context, "preview_policy_grant", workspace, notebook, policy, previousGrant);
    }

    public static JSONObject confirmPolicyGrant(final Context context, final String workspace,
            final String notebook, final String policy, final String previousGrant,
            final String token) throws JSONException {
        return invoke(context, "record_policy_grant", workspace, notebook, policy, previousGrant, token, true);
    }

    public static JSONObject previewPolicyRevoke(final Context context, final String workspace,
            final String policyId, final String grantId) throws JSONException {
        return invoke(context, "preview_policy_revoke", workspace, policyId, grantId);
    }

    public static JSONObject confirmPolicyRevoke(final Context context, final String workspace,
            final String policyId, final String grantId, final String token) throws JSONException {
        return invoke(context, "record_policy_revoke", workspace, policyId, grantId, token, true);
    }

    static JSONObject previewRegisteredPolicyBatch(final Context context, final String workspace,
            final String notebook, final String request, final String grant) throws JSONException {
        return invoke(context, "preview_registered_policy_batch", workspace, notebook, request, grant);
    }

    static JSONObject recordRegisteredPolicyBatch(final Context context, final String workspace,
            final String notebook, final String request, final String grant, final String token) throws JSONException {
        return invoke(context, "record_registered_policy_batch", workspace, notebook, request, grant, token, true);
    }

    /** Descriptive, revocable human interpretation of an exact dated source pair. */
    public static JSONObject versionReviewDecisions(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "version_review_decisions", workspace);
    }

    public static JSONObject previewVersionReview(final Context context, final String workspace,
                                                  final String notebook, final String sourcePath,
                                                  final String relationJson, final String choice,
                                                  final String reason) throws JSONException {
        return invoke(context, "preview_version_review", workspace, notebook, sourcePath,
                relationJson, choice, reason);
    }

    public static JSONObject confirmVersionReview(final Context context, final String workspace,
                                                  final String notebook, final String sourcePath,
                                                  final String relationJson, final String choice,
                                                  final String reason, final String token,
                                                  final String expectedHead) throws JSONException {
        return invoke(context, "record_version_review", workspace, notebook, sourcePath,
                relationJson, choice, reason, token, expectedHead);
    }

    public static JSONObject previewVersionUnreview(final Context context, final String workspace,
                                                    final String decisionId) throws JSONException {
        return invoke(context, "preview_version_unreview", workspace, decisionId);
    }

    public static JSONObject confirmVersionUnreview(final Context context, final String workspace,
                                                    final String decisionId, final String token,
                                                    final String expectedHead) throws JSONException {
        return invoke(context, "record_version_unreview", workspace, decisionId,
                token, expectedHead);
    }

    /** Synthetic-only Stage 18 journal/index regression in app-private cache. */
    public static JSONObject stage18VersionSelfTest(final Context context, final String cacheDir)
            throws JSONException {
        return invoke(context, "stage18_version_selftest", cacheDir);
    }

    public static JSONObject fullAudit(final Context context, final String workspace,
                                       final String notebook, final BulkProgress progress)
            throws JSONException {
        return invoke(context, "full_library_audit", workspace, notebook, progress);
    }

    public static JSONObject auditPage(final Context context, final String workspace,
                                       final String category, final int offset)
            throws JSONException {
        return invoke(context, "full_audit_page", workspace, category, offset);
    }

    public static JSONObject inspect(final Context context, final String relativePath,
                                     final String markdown) throws JSONException {
        return invoke(context, "inspect_note", relativePath, markdown);
    }

    /** Saved-note context: accepted journal records plus tentative, read-only links. */
    public static JSONObject editorContext(final Context context, final String workspace,
                                           final String relativePath, final String savedMarkdown,
                                           final String notebook)
            throws JSONException {
        return invoke(context, "editor_note_context", workspace, relativePath, savedMarkdown,
                notebook);
    }

    /** Ephemeral, approved-only source spans: no index or journal write. */
    public static JSONObject editorHighlights(final Context context, final String workspace,
                                              final String relativePath, final String savedMarkdown)
            throws JSONException {
        return invoke(context, "editor_note_highlights", workspace, relativePath, savedMarkdown);
    }

    /** Read-only accepted and historical journal records covering one source selection. */
    public static JSONObject editorSourceRecords(final Context context, final String workspace,
                                                 final String relativePath, final String savedMarkdown,
                                                 final int codepointStart, final int codepointEnd)
            throws JSONException {
        return invoke(context, "editor_source_records", workspace, relativePath,
                savedMarkdown, codepointStart, codepointEnd);
    }

    /** Bounded journal evidence/lineage. Stored source paths are not trusted until opened. */
    public static JSONObject editorRecordEvidence(final Context context, final String workspace,
                                                  final String recordId) throws JSONException {
        return invoke(context, "editor_record_evidence", workspace, recordId);
    }

    /** Evidence diagnostics for an explicitly supplied saved editor snapshot only. */
    public static JSONObject editorRecordEvidence(final Context context, final String workspace,
                                                  final String recordId, final String relativePath,
                                                  final String savedMarkdown) throws JSONException {
        return invoke(context, "editor_record_evidence", workspace, recordId, relativePath, savedMarkdown);
    }

    /** Bounded index hints scoped to the currently selected notebook. */
    public static JSONObject editorRecordEvidence(final Context context, final String workspace,
                                                  final String recordId, final String relativePath,
                                                  final String savedMarkdown, final String vault)
            throws JSONException {
        return invoke(context, "editor_record_evidence", workspace, recordId, relativePath,
                savedMarkdown, vault);
    }

    /** Synthetic Stage 22 self-test in app-private cache, never the selected vault. */
    public static JSONObject stage22EditorSelfTest(final Context context,
                                                  final String privateCacheDirectory)
            throws JSONException {
        return invoke(context, "stage22_editor_selftest", privateCacheDirectory);
    }

    /** Locate the single semantic fragment enclosing a manually selected span. */
    public static JSONObject inspectSelection(final Context context, final String relativePath,
                                              final String markdown, final int codepointStart,
                                              final int codepointEnd) throws JSONException {
        return invoke(context, "inspect_selection", relativePath, markdown,
                codepointStart, codepointEnd);
    }

    public static JSONObject preview(final Context context, final String workspace,
                                     final String relativePath, final String markdown,
                                     final String fragmentId) throws JSONException {
        return invoke(context, "preview_fragment", workspace, relativePath, markdown, fragmentId);
    }

    /** A separate, user-authored statement linked to the exact source fragment. */
    public static JSONObject previewManual(final Context context, final String workspace,
                                           final String relativePath, final String markdown,
                                           final String fragmentId, final String manualText)
            throws JSONException {
        return invoke(context, "preview_manual_fragment", workspace, relativePath, markdown,
                fragmentId, manualText);
    }

    public static JSONObject decideManual(final Context context, final String workspace,
                                          final String relativePath, final String markdown,
                                          final String fragmentId, final String manualText,
                                          final String manualTextHash, final String readingId,
                                          final String role, final String sourceHash,
                                          final String journalHead) throws JSONException {
        return invoke(context, "record_manual_decision", workspace, relativePath, markdown,
                fragmentId, manualText, manualTextHash, readingId, role,
                sourceHash, journalHead);
    }

    public static JSONObject decide(final Context context, final String workspace,
                                    final String relativePath, final String markdown,
                                    final String fragmentId, final String readingId,
                                    final String role, final String sourceHash,
                                    final String journalHead) throws JSONException {
        return invoke(context, "record_decision", workspace, relativePath, markdown,
                fragmentId, readingId, role, sourceHash, journalHead);
    }

    public static JSONObject previewClaimBatch(final Context context, final String workspace,
                                               final String selectionJson) throws JSONException {
        return invoke(context, "preview_claim_batch", workspace, selectionJson);
    }

    public static JSONObject acceptClaimBatch(final Context context, final String workspace,
                                              final String selectionJson, final String batchHash,
                                              final String journalHead) throws JSONException {
        return invoke(context, "accept_claim_batch", workspace,
                selectionJson, batchHash, journalHead);
    }

    /** V2 preview with explicit role/confidence for each selected reading. */
    public static JSONObject previewReviewedBatch(final Context context, final String workspace,
                                                  final String selectionJson) throws JSONException {
        return invoke(context, "preview_reviewed_batch", workspace, selectionJson);
    }

    /** Must be called only after the user confirms the displayed v2 preview. */
    public static JSONObject acceptReviewedBatch(final Context context, final String workspace,
                                                 final String selectionJson, final String batchHash,
                                                 final String journalHead,
                                                 final boolean confirmed) throws JSONException {
        return invoke(context, "accept_reviewed_batch", workspace,
                selectionJson, batchHash, journalHead, confirmed);
    }

    public static JSONObject activeDecisions(final Context context, final String workspace,
                                             final int offset) throws JSONException {
        return invoke(context, "active_decisions", workspace, offset);
    }

    /** Bounded, read-only decision workspace; never updates the source or journal. */
    public static JSONObject decisionOverview(final Context context, final String workspace,
                                              final String category, final int offset,
                                              final String search) throws JSONException {
        return invoke(context, "decision_overview", workspace, category, offset, search);
    }

    public static JSONObject decisionDetail(final Context context, final String workspace,
                                            final String kind, final String identifier)
            throws JSONException {
        return invoke(context, "decision_detail", workspace, kind, identifier);
    }

    public static JSONObject previewRetraction(final Context context, final String workspace,
                                               final String recordId) throws JSONException {
        return invoke(context, "preview_retraction", workspace, recordId);
    }

    public static JSONObject retractDecision(final Context context, final String workspace,
                                             final String recordId, final String expectedHead)
            throws JSONException {
        return invoke(context, "retract_decision", workspace, recordId, expectedHead);
    }

    public static JSONObject previewRevision(final Context context, final String workspace,
                                             final String recordId, final String statement)
            throws JSONException {
        return invoke(context, "preview_revision", workspace, recordId, statement);
    }

    public static JSONObject reviseDecision(final Context context, final String workspace,
                                            final String recordId, final String statement,
                                            final String readingId, final String reason,
                                            final String sourceHash, final String expectedHead)
            throws JSONException {
        return invoke(context, "revise_decision", workspace, recordId, statement,
                readingId, reason, sourceHash, expectedHead);
    }

    public static JSONObject previewSplit(final Context context, final String workspace,
                                          final String recordId, final String firstStatement,
                                          final String secondStatement) throws JSONException {
        return invoke(context, "preview_split", workspace, recordId,
                firstStatement, secondStatement);
    }

    public static JSONObject splitDecision(final Context context, final String workspace,
                                           final String recordId, final String firstStatement,
                                           final String secondStatement, final String firstReading,
                                           final String secondReading, final String reason,
                                           final String expectedHash, final String expectedHead)
            throws JSONException {
        return invoke(context, "split_decision", workspace, recordId,
                firstStatement, secondStatement, firstReading, secondReading,
                reason, expectedHash, expectedHead);
    }

    public static JSONObject previewMerge(final Context context, final String workspace,
                                          final String firstId, final String secondId,
                                          final String statement) throws JSONException {
        return invoke(context, "preview_merge", workspace, firstId, secondId, statement);
    }

    public static JSONObject mergeDecisions(final Context context, final String workspace,
                                            final String firstId, final String secondId,
                                            final String statement, final String readingId,
                                            final String reason, final String expectedHash,
                                            final String expectedHead) throws JSONException {
        return invoke(context, "merge_decisions", workspace, firstId, secondId,
                statement, readingId, reason, expectedHash, expectedHead);
    }

    public static JSONObject query(final Context context, final String workspace,
                                   final String question) throws JSONException {
        return invoke(context, "ask_knowledge", workspace, question);
    }

    public static JSONObject diagnostics(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "knowledge_diagnostics", workspace);
    }

    public static JSONObject journalRecoveryInspect(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "journal_recovery_inspect", workspace);
    }

    public static JSONObject journalRecoveryCandidate(final Context context, final String workspace,
                                                       final String expectedSha) throws JSONException {
        return invoke(context, "journal_recovery_candidate", workspace, expectedSha);
    }

    public static JSONObject journalExportInfo(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "journal_export_info", workspace);
    }

    public static JSONObject journalRestorePreview(final Context context, final String workspace,
                                                   final String text) throws JSONException {
        return invoke(context, "journal_restore_preview", workspace, text);
    }

    public static JSONObject journalRestoreCommit(final Context context, final String workspace,
                                                  final String text, final String expectedSha)
            throws JSONException {
        return invoke(context, "journal_restore_commit", workspace, text, expectedSha);
    }

    /** Read-only complete-chain and authenticated-byte validation. */
    static JSONObject portableJournalValidate(final Context context, final String text,
            final String expectedSha) throws JSONException {
        return invoke(context, "portable_journal_validate", text, expectedSha);
    }

    static JSONObject peerJournalCompare(final Context context, final String workspace,
            final String text, final String remoteSha, final String localSha,
            final int offset, final int detailSeq, final String fingerprint, final String vault) throws JSONException {
        return invoke(context, "peer_journal_compare", workspace, text, remoteSha, localSha, offset, detailSeq, fingerprint, vault);
    }

    static JSONObject recordPeerReview(final Context context, final String workspace,
            final String text, final String remoteSha, final String localSha,
            final String fingerprint, final int seq, final String verdict, final String vault, final String plan) throws JSONException {
        return invoke(context, "record_peer_review", workspace, text, remoteSha, localSha, fingerprint, seq, verdict, vault, plan);
    }

    static JSONObject peerJournalCommitments(final Context context, final String text,
            final String expectedSha) throws JSONException {
        return invoke(context, "peer_journal_commitments", text, expectedSha);
    }

    /** Read-only historical revision comparison; no filesystem paths are opened by Python. */
    static JSONObject portableJournalValidate(final Context context, final String text,
            final String expectedSha, final String sourceManifest) throws JSONException {
        return invoke(context, "portable_journal_source_preflight", text, expectedSha, sourceManifest);
    }

    /** Internal primitive; activation and migration must be coordinated by caller. */
    static JSONObject portableJournalInstall(final Context context, final String workspace,
            final String text, final String expectedSha) throws JSONException {
        return invoke(context, "portable_journal_install", workspace, text, expectedSha);
    }

    /** Mixed v2 journal publication retains the package-bound pending marker. */
    static JSONObject portableJournalPrepareCoordinated(final Context context, final String workspace,
            final String text, final String expectedSha, final String packageSha) throws JSONException {
        return invoke(context, "portable_journal_prepare_coordinated", workspace, text, expectedSha, packageSha);
    }

    static JSONObject portableJournalRepairCoordinated(final Context context, final String workspace,
            final String text, final String expectedSha, final String packageSha) throws JSONException {
        return invoke(context, "portable_journal_repair_coordinated", workspace, text, expectedSha, packageSha);
    }

    static JSONObject portableRestoreCoordinatedFinish(final Context context, final String workspace,
            final String sha256, final String head, final int count, final String packageSha) throws JSONException {
        return invoke(context, "portable_restore_coordinated_finish", workspace, sha256, head, count, packageSha);
    }

    static JSONObject portableRestorePendingInspect(final Context context, final String workspace)
            throws JSONException {
        return invoke(context, "portable_restore_pending_inspect", workspace);
    }

    static JSONObject portableRestorePendingFinish(final Context context, final String workspace,
            final String sha256, final String head, final int count) throws JSONException {
        return invoke(context, "portable_restore_pending_finish", workspace, sha256, head, count);
    }

    private static JSONObject invoke(final Context context, final String method,
                                     final Object... arguments) throws JSONException {
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            return invokeCoordinated(context, method, arguments);
        }
    }

    private static JSONObject invokeCoordinated(final Context context, final String method,
            final Object... arguments) throws JSONException {
        // Shared with the optional E5 SentencePiece bridge: Chaquopy may
        // initialize only once, even if two background tasks arrive together.
        synchronized (Python.class) {
            if (!Python.isStarted()) {
                Python.start(new AndroidPlatform(context.getApplicationContext()));
            }
        }
        final String output;
        if (isJournalMutation(method)) {
            synchronized (JOURNAL_WRITE_LOCK) {
                output = Python.getInstance().getModule("ksys_android_bridge")
                        .callAttr(method, arguments).toString();
            }
        } else {
            output = Python.getInstance().getModule("ksys_android_bridge")
                    .callAttr(method, arguments).toString();
        }
        final JSONObject result = new JSONObject(output);
        final String protocol = result.optString("protocol");
        if (!isSupportedProtocol(protocol)) {
            throw new JSONException("Unexpected knowledge core protocol");
        }
        return result;
    }

    static boolean isJournalMutation(final String method) {
        if (method == null) return false;
        return (method.startsWith("record_") && !"record_evidence".equals(method))
                || method.startsWith("accept_")
                || "retract_decision".equals(method) || "revise_decision".equals(method)
                || "split_decision".equals(method) || "merge_decisions".equals(method)
                || "journal_restore_commit".equals(method)
                || "portable_journal_install".equals(method)
                || "portable_journal_prepare_coordinated".equals(method)
                || "portable_journal_repair_coordinated".equals(method)
                || "portable_restore_coordinated_finish".equals(method)
                || "portable_restore_pending_finish".equals(method);
    }

    /** Keep the Java transport allowlist in step with the Python bridge responses. */
    static boolean isSupportedProtocol(final String protocol) {
        return "dpksys.inspect.v1".equals(protocol)
                || "dpksys.decision.v1".equals(protocol)
                || "dpksys.decision.v2".equals(protocol)
                || "dpksys.query.v1".equals(protocol)
                || "dpksys.backup.v1".equals(protocol)
                || "dpksys.portable_sources.v1".equals(protocol)
                || "dpksys.journal_recovery.v1".equals(protocol)
                || "dpksys.bulk.v1".equals(protocol)
                || "dpksys.relations.v1".equals(protocol)
                || "dpksys.entities.v1".equals(protocol)
                || "dpksys.source_lineage.v1".equals(protocol)
                || "dpksys.source_assessment.v1".equals(protocol)
                || "dpksys.version_review.v1".equals(protocol)
                || "dpksys.policy_registry.v1".equals(protocol)
                || "dpksys.review_policy.v1".equals(protocol)
                || "dpksys.stage18_version_selftest.v1".equals(protocol)
                || "dpksys.editor_context.v1".equals(protocol)
                || "dpksys.editor_highlights.v1".equals(protocol)
                || "dpksys.editor_record_evidence.v1".equals(protocol)
                || "dpksys.editor_source_records.v1".equals(protocol)
                || "dpksys.audit.v1".equals(protocol)
                || "dpksys.stage22_editor_selftest.v1".equals(protocol);
    }
}
