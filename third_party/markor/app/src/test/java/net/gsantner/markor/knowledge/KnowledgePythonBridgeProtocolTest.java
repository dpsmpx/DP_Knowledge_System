/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Regression for Preview #17's one-tap QA failing with JSONException. */
public class KnowledgePythonBridgeProtocolTest {
    @Test
    public void acceptsStage22EditorSelfTestProtocol() {
        assertTrue(KnowledgePythonBridge.isSupportedProtocol("dpksys.stage22_editor_selftest.v1"));
    }

    @Test
    public void serializesJournalWritersButNotReadOnlyOperations() {
        for (final String method : new String[]{"record_decision", "record_manual_decision",
                "record_entity_alias", "record_source_link", "record_version_review",
                "accept_claim_batch", "accept_reviewed_batch", "record_policy_grant",
                "record_policy_revoke", "retract_decision",
                "revise_decision", "split_decision", "merge_decisions", "journal_restore_commit", "portable_journal_install", "portable_journal_prepare_coordinated",
                "portable_journal_repair_coordinated", "portable_restore_coordinated_finish", "portable_restore_pending_finish"}) {
            assertTrue(method, KnowledgePythonBridge.isJournalMutation(method));
        }
        for (final String method : new String[]{"preview_reviewed_batch", "review_queue",
                "editor_record_evidence", "decision_overview", "analyze_vault", "journal_restore_preview",
                "policy_registry_list", "preview_policy_grant", "preview_policy_revoke",
                "journal_recovery_inspect", "journal_recovery_candidate", "portable_journal_validate", "portable_restore_pending_inspect"}) {
            assertFalse(method, KnowledgePythonBridge.isJournalMutation(method));
        }
    }

    @Test
    public void keepsKnownProtocolsAndRejectsUnknownOnes() {
        for (final String protocol : new String[] {
                "dpksys.inspect.v1", "dpksys.decision.v1", "dpksys.decision.v2", "dpksys.query.v1",
                "dpksys.backup.v1", "dpksys.journal_recovery.v1", "dpksys.bulk.v1", "dpksys.relations.v1",
                "dpksys.audit.v1", "dpksys.entities.v1", "dpksys.source_lineage.v1",
                "dpksys.source_assessment.v1", "dpksys.version_review.v1", "dpksys.policy_registry.v1",
                "dpksys.stage18_version_selftest.v1",
                "dpksys.editor_context.v1", "dpksys.editor_highlights.v1",
                "dpksys.editor_record_evidence.v1", "dpksys.editor_source_records.v1"
        }) {
            assertTrue(protocol, KnowledgePythonBridge.isSupportedProtocol(protocol));
        }
        assertFalse(KnowledgePythonBridge.isSupportedProtocol("dpksys.unknown.v1"));
        assertFalse(KnowledgePythonBridge.isSupportedProtocol(null));
    }
}
