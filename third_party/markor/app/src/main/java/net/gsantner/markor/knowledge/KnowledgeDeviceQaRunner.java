/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteDatabase;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Debug;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import org.json.JSONObject;
import org.json.JSONArray;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only live checks + isolated synthetic regressions to support Stage 15.
 * No remote requests, no consent decisions and no writes to the real vault,
 * app journal or the real derived index. Execute only on a background worker.
 */
public final class KnowledgeDeviceQaRunner {
    public static final int STRESS_NOTES = 20_000;
    private static final long MIN_STRESS_AVAILABLE_BYTES = 128L * 1024 * 1024;
    private static final String FIXTURE_TEXT = "# Synthetic title\n"
            + "An amber otter checks an isolated notebook. [[Beta]]\n"
            + "~~~\n[[Not A Link]]\n~~~\n";

    public interface Progress {
        void onProgress(String phase, int done, int total);
    }

    public interface Cancellation {
        boolean isCancelled();
    }

    private interface Check {
        String run() throws Exception;
    }

    private static final class SkippedCheck extends Exception {
        private final String reason;

        SkippedCheck(final String reason) {
            this.reason = reason;
        }
    }

    /** Fixed fields from artificial fixtures only; never an arbitrary SQLite error string. */
    private static final class SyntheticMismatch extends IllegalStateException {
        private final String countOnlyDetails;

        SyntheticMismatch(final String countOnlyDetails) {
            this.countOnlyDetails = countOnlyDetails;
        }
    }

    private final Context context;
    private final File notebook;
    private final KnowledgeLocalIndex actualIndex;
    private final Progress progress;
    private final Cancellation cancellation;
    private final boolean stress;
    private final boolean editorStage22;
    private final boolean unified;
    private final KnowledgeDeviceQaReport report;

    public KnowledgeDeviceQaRunner(final Context context, final File notebook,
                                   final KnowledgeLocalIndex actualIndex, final boolean stress,
                                   final Progress progress, final Cancellation cancellation) {
        this(context, notebook, actualIndex, stress, false, progress, cancellation);
    }

    public KnowledgeDeviceQaRunner(final Context context, final File notebook,
                                   final KnowledgeLocalIndex actualIndex, final boolean stress,
                                   final boolean editorStage22,
                                   final Progress progress, final Cancellation cancellation) {
        this(context, notebook, actualIndex, stress, editorStage22, false,
                progress, cancellation);
    }

    /** One safe pass over every existing synthetic QA family, including 20k and Stage 22. */
    public static KnowledgeDeviceQaRunner unified(final Context context, final File notebook,
                                                   final KnowledgeLocalIndex actualIndex,
                                                   final Progress progress,
                                                   final Cancellation cancellation) {
        return new KnowledgeDeviceQaRunner(context, notebook, actualIndex, true, true, true,
                progress, cancellation);
    }

    private KnowledgeDeviceQaRunner(final Context context, final File notebook,
                                    final KnowledgeLocalIndex actualIndex, final boolean stress,
                                    final boolean editorStage22, final boolean unified,
                                    final Progress progress, final Cancellation cancellation) {
        this.context = context.getApplicationContext();
        this.notebook = notebook;
        this.actualIndex = actualIndex;
        this.progress = progress;
        this.cancellation = cancellation;
        this.stress = stress;
        this.editorStage22 = editorStage22;
        this.unified = unified;
        this.report = new KnowledgeDeviceQaReport(unified ? "full synthetic suite (20k + editor)"
                        : editorStage22 ? "Stage22 editor synthetic"
                        : stress ? "20k synthetic stress" : "quick",
                context.getPackageName(), packageVersion(context),
                Build.VERSION.SDK_INT,
                Build.SUPPORTED_ABIS.length == 0 ? "unknown" : Build.SUPPORTED_ABIS[0]);
    }

    /** One complete, redacted report even if individual checks fail or are cancelled. */
    public String run() {
        final long started = SystemClock.elapsedRealtime();
        try {
            step("ENV-01", () -> {
                final long free = context.getCacheDir().getUsableSpace();
                if (!"com.dpsmpx.dpks".equals(context.getPackageName())) {
                    throw new IllegalStateException("Wrong package");
                }
                if (!context.getCacheDir().isDirectory() || free <= 0) {
                    throw new IllegalStateException("Private cache unavailable");
                }
                return "private cache available=" + context.getCacheDir().isDirectory()
                        + ", freeMiB=" + free / 1024 / 1024
                        + ", heapUsedMiB=" + (Runtime.getRuntime().totalMemory()
                                - Runtime.getRuntime().freeMemory()) / 1024 / 1024
                        + ", batteryPct=" + batteryPercent();
            });
            if (editorStage22 && !unified) {
                runEditorChecks();
            } else {
                step("SCAN-01", this::checkRealVaultReadOnly);
                step("INDEX-01", this::checkRealIndexReadOnly);
                step("MD-01", this::checkMarkdown);
                step("CORE-01", this::checkPythonCore);
                step("EMBED-01", this::checkEmbeddingPrimitives);
                step("EMBED-SOURCE-19", this::checkSyntheticEmbeddingSourceSeal);
                step("EMBED-RESUME-M3", this::checkSyntheticEmbeddingResume);
                if (unified) {
                    step("MODEL-STORE-M1", this::checkSyntheticModelShelf);
                    step("MODEL-RESUME-M1", this::checkSyntheticModelResume);
                    step("MODEL-STORAGE-M1", this::checkSyntheticModelStorageReserve);
                    step("MODEL-STREAM-M1", this::checkSyntheticModelStreamStall);
                }
                step("CRYPTO-01", this::checkSyntheticCrypto);
                step("BACKUP-WRITE-01", this::checkSyntheticBackupWriter);
                step("MIGRATE-ZIP-01", this::checkSyntheticMigrationPackage);
                step(stress ? "STRESS-20K" : "SANDBOX-01", this::checkSyntheticIndex);
                if (stress) {
                    step("INDEX-LARGE-11", this::checkSyntheticLargeFiles);
                }
                step("RECONCILE-16", this::checkSyntheticReconciliation);
                step("LEX-PHRASE-19", this::checkSyntheticPhraseRetrieval);
                step("CITE-EXCERPT-19", this::checkSyntheticExcerptSelection);
                step("CITE-LOCAL-19", this::checkSyntheticLocalCitations);
                step("CITE-COVER-19", this::checkSyntheticCitationCoverage);
                step("CITE-ANCHOR-19", this::checkSyntheticClaimAnchors);
                step("HYBRID-BALANCE-19", this::checkSyntheticHybridBalance);
                step("HYBRID-INDEX-19", this::checkSyntheticHybridIndex);
                step("EMBED-CHUNKS-19", this::checkSyntheticMultichunkIndex);
                step("EMBED-OVERLAP-19", this::checkSyntheticLshOverlapBudget);
                step("EMBED-QUOTA-19", this::checkSyntheticSourceQuotaBudget);
                step("CITE-SEND-19", this::checkSyntheticConsentSourceRevision);
                step("CITE-RESPONSE-19", this::checkSyntheticLlmCompletion);
                step("DECISION-17", this::checkSyntheticDecisionLifecycle);
                step("REVISE-17", this::checkSyntheticRevision);
                step("SPLIT-17", this::checkSyntheticSplit);
                step("MERGE-17", this::checkSyntheticMerge);
                step("BATCH-17", this::checkSyntheticClaimBatch);
                step("VERSION-18-SUITE", this::checkSyntheticStage18Versions);
                step("BG-01", () -> "scheduler preference readable; enabled="
                        + KnowledgeBackgroundScheduler.isEnabled(context)
                        + ", alerts=" + KnowledgeBackgroundScheduler.notificationsEnabled(context)
                        + "; OEM delivery requires manual observation");
                report.add("SKIP", "MANUAL-01", 0,
                        "LLM provider, real embedding model and network privacy require consent/testing");
                report.add("SKIP", "MANUAL-02", 0,
                        "process death, reboot, notifications, battery and schedule timing need device observation");
                report.add("SKIP", "DEBT-01", 0,
                        "full SAF migration requires observed device roundtrip; "
                                + "automated daily backups, cloud sync and permissions remain separate work");
                if (unified) {
                    runEditorChecks();
                    step("POLICY-34", this::checkSyntheticRegisteredPolicy);
                    step("MIGRATE-V2-R6", this::checkSyntheticScopedPortableFiles);
                    step("E5-RANK-M7", this::checkSyntheticE5Ranking);
                    step("BOOK-READ-R7", this::checkSyntheticSequentialReader);
                    step("PEER-REVIEW-R8", this::checkSyntheticPeerReview);
                    step("PEER-SCOPE-R8", this::checkSyntheticPeerScope);
                    step("BACKUP-V2-R8", this::checkSyntheticPortableCipher);
                    report.add("SKIP", "PEER-DEVICE-R8", 0,
                            "two installations, real Keystore trust/inbox, SAF, revocation and OEM backup timing need manual acceptance");
                    report.add("SKIP", "ROADMAP-UI-R8", 0,
                            "registered review, actual reader gestures and real model ranking need "
                                    + "manual UI/device acceptance; synthetic checks are not those measurements");
                    report.add("SKIP", "MODEL-INSTALL", 0,
                            "real model download/SAF import/activation require explicit consent "
                                    + "and weights; MODEL-STORE-M1 used 64-byte cache-only fixtures");
                    report.add("SKIP", "ONNX-REAL", 0,
                            "native inference with a selected real model requires separate "
                                    + "permission and device observation");
                } else if (!stress) {
                    report.add("SKIP", "STRESS-20K", 0,
                            "20k synthetic stress was omitted from this limited legacy QA mode");
                }
            }
        } catch (InterruptedIOException cancelled) {
            report.add("WARN", "RUN-CANCELLED", 0, "user cancelled; no full signoff");
        } catch (Exception failed) {
            // A failing step is reported inside step(). This outer guard is for setup.
            report.add("FAIL", "RUN-ERROR", 0, "failure type="
                    + safeErrorClass(failed));
        }
        return report.render(SystemClock.elapsedRealtime() - started);
    }

    /** Actual Java/Python bridge on an isolated synthetic workspace. */
    private String checkSyntheticRegisteredPolicy() throws Exception {
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create policy QA sandbox");
        try {
            final File vault = new File(sandbox, "vault");
            final File approved = new File(vault, "approved");
            if (!approved.mkdirs()) throw new IOException("Cannot create policy fixture");
            final String workspace = new File(sandbox, "workspace").getAbsolutePath();
            final String notebookPath = vault.getAbsolutePath();
            final JSONObject policy = new JSONObject().put("version", 1).put("id", "qa-policy")
                    .put("revision", 1).put("enabled", true).put("scope", "approved")
                    .put("predicates", new JSONArray().put("causes")).put("max_batch", 2);
            final JSONArray selections = new JSONArray();
            final String[] sources = {"Стресс приводит к бессоннице.\n", "Кофе вызывает усталость.\n"};
            for (int i = 0; i < sources.length; i++) {
                ensureRunning();
                final String path = "approved/" + i + ".md";
                writeFixture(new File(vault, path), sources[i]);
                final String fragment = KnowledgePythonBridge.inspect(context, path, sources[i])
                        .getJSONArray("fragments").getJSONObject(0).getString("id");
                selections.put(new JSONObject().put("path", path).put("fragment_id", fragment)
                        .put("sha256", syntheticModelSha(sources[i].getBytes(StandardCharsets.UTF_8))));
            }
            final JSONObject grantPreview = KnowledgePythonBridge.previewPolicyGrant(
                    context, workspace, notebookPath, policy.toString(), null);
            ensureRunning();
            final String grant = KnowledgePythonBridge.confirmPolicyGrant(context, workspace,
                    notebookPath, policy.toString(), null, grantPreview.getString("preview_sha256"))
                    .getString("journal_id");
            final File journal = new File(workspace, "data/formal/journal.jsonl");
            final byte[] initial = sha256(journal);
            final JSONObject request = new JSONObject().put("policy_id", "qa-policy")
                    .put("selections", selections);
            final JSONObject preview = KnowledgePythonBridge.previewRegisteredPolicyBatch(
                    context, workspace, notebookPath, request.toString(), grant);
            final JSONObject changed = new JSONObject(request.toString());
            changed.getJSONArray("selections").getJSONObject(1).put("sha256",
                    "0000000000000000000000000000000000000000000000000000000000000000");
            final JSONObject denied = KnowledgePythonBridge.previewRegisteredPolicyBatch(
                    context, workspace, notebookPath, changed.toString(), grant);
            if (!"eligible".equals(preview.getString("status"))
                    || !grant.equals(preview.getString("grant_id"))
                    || !"rejected".equals(denied.getString("status"))
                    || denied.has("preview_sha256")
                    || !denied.getJSONArray("items").getJSONObject(0).getBoolean("eligible")
                    || denied.getJSONArray("items").getJSONObject(1).getBoolean("eligible")
                    || !Arrays.equals(initial, sha256(journal))
                    || KnowledgePythonBridge.activeDecisions(context, workspace, 0).getInt("total") != 0) {
                throw new SyntheticMismatch("verdict=REGISTERED_BATCH_PREVIEW_MISMATCH");
            }
            ensureRunning();
            final JSONObject accepted = KnowledgePythonBridge.recordRegisteredPolicyBatch(
                    context, workspace, notebookPath, request.toString(), grant,
                    preview.getString("preview_sha256"));
            final JSONObject records = KnowledgePythonBridge.activeDecisions(context, workspace, 0);
            if (!"applied".equals(accepted.getString("status")) || accepted.getInt("count") != 2
                    || !grant.equals(accepted.getString("grant_id"))
                    || records.getInt("total") != 2 || Arrays.equals(initial, sha256(journal))) {
                throw new SyntheticMismatch("verdict=REGISTERED_BATCH_COMMIT_MISMATCH");
            }
            for (int i = 0; i < 2; i++) {
                if (!"claim".equals(records.getJSONArray("records").getJSONObject(i).getString("role")))
                    throw new SyntheticMismatch("verdict=REGISTERED_BATCH_ROLE_MISMATCH");
            }
            ensureRunning();
            final JSONObject revoke = KnowledgePythonBridge.previewPolicyRevoke(
                    context, workspace, "qa-policy", grant);
            KnowledgePythonBridge.confirmPolicyRevoke(context, workspace, "qa-policy", grant,
                    revoke.getString("preview_sha256"));
            final byte[] revokedHead = sha256(journal);
            boolean refused = false;
            try {
                KnowledgePythonBridge.previewRegisteredPolicyBatch(context, workspace, notebookPath,
                        request.toString(), grant);
            } catch (Exception expected) { refused = true; }
            if (!refused || !Arrays.equals(revokedHead, sha256(journal))
                    || KnowledgePythonBridge.activeDecisions(context, workspace, 0).getInt("total") != 2)
                throw new SyntheticMismatch("verdict=REGISTERED_BATCH_REVOKE_MISMATCH");
            return "synthetic grant + read-only preview + denied row + 2 claims + revoke; no real decisions";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Exercise Android's actual exclusive writer, with a synthetic pending marker only. */
    private String checkSyntheticScopedPortableFiles() throws Exception {
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create portable QA sandbox");
        final char[] password = "synthetic-v2-qa-password".toCharArray();
        try {
            final File root = new File(sandbox, "notebook").getCanonicalFile();
            final File base = new File(sandbox, "private").getCanonicalFile();
            final File other = new File(sandbox, "other-notebook").getCanonicalFile();
            if (!root.mkdir() || !base.mkdir() || !other.mkdir()) throw new IOException("Fixture roots unavailable");
            final File note = new File(sandbox, "source.md");
            final File journal = new File(sandbox, "source-journal");
            writeFixture(note, "Synthetic note only");
            writeFixture(journal, "Synthetic journal bytes (not a replay fixture)");
            final ByteArrayOutputStream archive = new ByteArrayOutputStream();
            KnowledgeMigrationPackage.writePortableWorkspace(archive, Arrays.asList(
                    new KnowledgeMigrationPackage.Source("notebook/a.md", note, "open"),
                    new KnowledgeMigrationPackage.Source(KnowledgeMigrationPackage.PORTABLE_JOURNAL, journal, "open")),
                    "{\"format\":\"dpks-preferences-v1\",\"groups\":{}}".getBytes(StandardCharsets.UTF_8),
                    password, null);
            ensureRunning();
            final KnowledgeMigrationPackage.Verified verified = KnowledgeMigrationPackage.stageAndVerify(
                    new ByteArrayInputStream(archive.toByteArray()), new File(sandbox, "staged"), password, null);
            final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
            final String rootKey = KnowledgeWorkspaceRoute.rootKey(root);
            final KnowledgePortableWorkspacePlan plan = KnowledgePortableWorkspacePlan.inspect(
                    verified, base, root, rootKey, epoch);
            final File scoped = new File(plan.workspace);
            final File installed = new File(scoped, "data/formal/journal.jsonl");
            if (!installed.getParentFile().mkdirs()) throw new IOException("Fixture journal unavailable");
            writeFixture(installed, "Synthetic journal bytes (not a replay fixture)");
            final String packageSha = KnowledgePortablePackageBinding.digest(verified);
            final File marker = new File(scoped.getParentFile(), scoped.getName()
                    + KnowledgeWorkspaceRoute.RESTORE_PENDING_SUFFIX);
            writeFixture(marker, "v2:" + plan.journalSha256 + ":" + packageSha);
            if (KnowledgeWorkspaceRoute.inspect(base, root).status != KnowledgeWorkspaceRoute.Status.RESTORE_PENDING
                    || KnowledgeWorkspaceRoute.inspect(base, other).status != KnowledgeWorkspaceRoute.Status.SCOPED
                    || scoped.equals(KnowledgeWorkspaceRoute.inspect(base, other).workspace)
                    || KnowledgePortableWorkspacePlan.inspectPending(verified, base, root, rootKey, epoch).missingJournal) {
                throw new SyntheticMismatch("verdict=PORTABLE_SCOPE_MISMATCH");
            }
            final KnowledgeWorkspaceOperations.Access access = () -> !isCancelled()
                    && KnowledgeWorkspaceOperations.isSelectionCurrent(epoch);
            final KnowledgePortableRestoreFiles.PendingGuard guard = () ->
                    KnowledgePortableRestoreFiles.requireMarker(marker, plan.journalSha256, packageSha);
            final File destination = new File(root, "a.md");
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                ensureRunning();
                final KnowledgePortableNotebookPlan first = KnowledgePortableNotebookPlan.inspect(verified, root, access);
                final KnowledgePortablePrivatePlan privateData = KnowledgePortablePrivatePlan.inspect(
                        verified, root, prefix -> null, access);
                final KnowledgePortableRestoreFiles.Result written = KnowledgePortableRestoreFiles.installPlanned(
                        verified, root, first, privateData, access, guard, null);
                final KnowledgePortableNotebookPlan second = KnowledgePortableNotebookPlan.inspect(verified, root, access);
                final KnowledgePortableRestoreFiles.Result retained = KnowledgePortableRestoreFiles.installPlanned(
                        verified, root, second, privateData, access, guard, null);
                if (written.written != 1 || retained.written != 0 || retained.retained != 1
                        || !Arrays.equals(sha256(note), sha256(destination)))
                    throw new SyntheticMismatch("verdict=PORTABLE_NATIVE_WRITE_MISMATCH");
                KnowledgePortableRestoreFinish.requireComplete(second, privateData, false);
                // Only a synthetic target is changed; installer must preserve this conflict.
                writeFixture(destination, "Synthetic conflict");
                final KnowledgePortableNotebookPlan conflict = KnowledgePortableNotebookPlan.inspect(verified, root, access);
                boolean refused = false;
                try {
                    KnowledgePortableRestoreFiles.installPlanned(verified, root, conflict, privateData,
                            access, guard, null);
                } catch (IOException expected) { refused = true; }
                if (!refused || conflict.conflicts != 1 || !"Synthetic conflict".equals(
                        new String(readFixtureBytes(destination), StandardCharsets.UTF_8)))
                    throw new SyntheticMismatch("verdict=PORTABLE_NATIVE_CONFLICT_MISMATCH");
                guard.check();
            }
            if (!Arrays.equals(sha256(journal), sha256(installed))
                    || KnowledgeWorkspaceRoute.inspect(base, root).status != KnowledgeWorkspaceRoute.Status.RESTORE_PENDING)
                throw new SyntheticMismatch("verdict=PORTABLE_PENDING_CHANGED");
            return "v2 authenticated; distinct scope; native exclusive write, identical retry, conflict refusal; "
                    + "synthetic cache only, no SAF, journal replay or activation";
        } finally {
            Arrays.fill(password, '\0');
            removeSandbox(sandbox);
        }
    }

    /** Actual bridge, with a disposable journal and no real peer trust or keys. */
    private String checkSyntheticPeerReview() throws Exception {
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create peer QA sandbox");
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) throw new IOException("Cannot create peer fixture");
            final String foreign = new File(sandbox, "foreign").getAbsolutePath();
            final String local = new File(sandbox, "local").getAbsolutePath();
            final String other = new File(sandbox, "other").getAbsolutePath();
            final String path = "synthetic-peer.md";
            final String source = "# Synthetic\nСтресс приводит к бессоннице.\n";
            final File note = new File(vault, path);
            writeFixture(note, source);
            ensureRunning();
            final String fragment = KnowledgePythonBridge.inspect(context, path, source)
                    .getJSONArray("fragments").getJSONObject(1).getString("id");
            final JSONObject reading = KnowledgePythonBridge.preview(context, foreign, path, source, fragment);
            KnowledgePythonBridge.decide(context, foreign, path, source, fragment,
                    reading.getJSONObject("preview").getJSONArray("options").getJSONObject(0).getString("reading_id"),
                    "claim", reading.getString("source_hash"), null);
            final File foreignJournal = new File(foreign, "data/formal/journal.jsonl");
            final byte[] raw = readFixtureBytes(foreignJournal);
            final String text = new String(raw, StandardCharsets.UTF_8);
            final String remoteSha = syntheticModelSha(raw);
            final String emptySha = syntheticModelSha(new byte[0]);
            final String fingerprint = new String(new char[64]).replace((char) 0, 'a');
            final String vaultPath = vault.getCanonicalPath();
            final JSONObject pre = KnowledgePythonBridge.peerJournalCompare(context, local,
                    text, remoteSha, emptySha, 0, 1, fingerprint, vaultPath);
            final JSONObject detail = pre.getJSONObject("detail");
            if (!detail.getBoolean("can_adopt_statement") || new File(local).exists()
                    || pre.getJSONObject("review_counts").getInt("unreviewed") != 1)
                throw new SyntheticMismatch("verdict=PEER_PREVIEW_MISMATCH");
            final String token = detail.getString("statement_token");
            ensureRunning();
            writeFixture(note, source + "\nSynthetic changed");
            boolean refused = false;
            try {
                KnowledgePythonBridge.recordPeerReview(context, local, text, remoteSha,
                        emptySha, fingerprint, 1, "adopt_statement", vaultPath, token);
            } catch (Exception expected) { refused = true; }
            final File journal = new File(local, "data/formal/journal.jsonl");
            if (!refused || journal.exists()) throw new SyntheticMismatch("verdict=PEER_STALE_SOURCE_ACCEPTED");
            writeFixture(note, source);
            ensureRunning();
            KnowledgePythonBridge.recordPeerReview(context, local, text, remoteSha,
                    emptySha, fingerprint, 1, "hold", vaultPath, "");
            final String heldSha = syntheticModelSha(readFixtureBytes(journal));
            if (KnowledgePythonBridge.activeDecisions(context, local, 0).getInt("total") != 0
                    || !"hold".equals(KnowledgePythonBridge.peerJournalCompare(context, local, text,
                    remoteSha, heldSha, 0, 1, fingerprint, vaultPath).getJSONObject("detail").getString("review_state")))
                throw new SyntheticMismatch("verdict=PEER_HOLD_ACTIVATED");
            ensureRunning();
            final JSONObject fresh = KnowledgePythonBridge.peerJournalCompare(context, local, text,
                    remoteSha, heldSha, 0, 1, fingerprint, vaultPath).getJSONObject("detail");
            KnowledgePythonBridge.recordPeerReview(context, local, text, remoteSha,
                    heldSha, fingerprint, 1, "adopt_statement", vaultPath, fresh.getString("statement_token"));
            final byte[] accepted = readFixtureBytes(journal);
            final String acceptedSha = syntheticModelSha(accepted);
            final JSONObject replay = KnowledgePythonBridge.peerJournalCommitments(context,
                    new String(accepted, StandardCharsets.UTF_8), acceptedSha);
            if (replay.getInt("count") != 2 || KnowledgePythonBridge.activeDecisions(context, local, 0).getInt("total") != 1)
                throw new SyntheticMismatch("verdict=PEER_ACCEPT_REPLAY_MISMATCH");
            ensureRunning();
            if (!KnowledgePythonBridge.recordPeerReview(context, local, text, remoteSha, acceptedSha,
                    fingerprint, 1, "adopt_statement", vaultPath, fresh.getString("statement_token")).getBoolean("duplicate")
                    || !Arrays.equals(accepted, readFixtureBytes(journal)))
                throw new SyntheticMismatch("verdict=PEER_DUPLICATE_WRITE");
            refused = false;
            try {
                KnowledgePythonBridge.recordPeerReview(context, local, text, remoteSha, acceptedSha,
                        fingerprint, 1, "reject", vaultPath, "");
            } catch (Exception expected) { refused = true; }
            if (!refused || !Arrays.equals(accepted, readFixtureBytes(journal)))
                throw new SyntheticMismatch("verdict=PEER_TERMINAL_CHANGED");
            ensureRunning();
            final JSONObject isolated = KnowledgePythonBridge.peerJournalCompare(context, other,
                    text, remoteSha, emptySha, 0, 1, fingerprint, vaultPath).getJSONObject("detail");
            if (!isolated.getString("review_state").isEmpty() || new File(other).exists()
                    || !Arrays.equals(raw, readFixtureBytes(foreignJournal))
                    || !source.equals(new String(readFixtureBytes(note), StandardCharsets.UTF_8)))
                throw new SyntheticMismatch("verdict=PEER_SCOPE_OR_SOURCE_CHANGED");
            return "read-only preview, stale source refusal, hold, adoption, replay, idempotency, terminal verdict, isolated workspace; synthetic only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Pure high-water/AAD primitives, without opening device keys or trust prefs. */
    private String checkSyntheticPeerScope() throws Exception {
        final String a = new String(new char[64]).replace((char) 0, 'a');
        final String b = new String(new char[64]).replace((char) 0, 'b');
        final String c = new String(new char[64]).replace((char) 0, 'c');
        final String d = new String(new char[64]).replace((char) 0, 'd');
        final String scope = a + "_SCOPED", other = b + "_SCOPED";
        final String signer = KnowledgeScopedPeerHighWater.signer(scope, a);
        final String otherSigner = KnowledgeScopedPeerHighWater.signer(other, a);
        Map<String, java.util.Set<String>> history = new HashMap<>();
        KnowledgeScopedPeerHighWater.recordAncestors(history, signer, new String[]{a, b, c});
        history = KnowledgeScopedPeerHighWater.decode(KnowledgeScopedPeerHighWater.encode(history));
        ensureRunning();
        boolean refused = false;
        try {
            KnowledgeScopedPeerHighWater.recordAncestors(history, signer, new String[]{a, b});
        } catch (IOException expected) { refused = true; }
        if (!refused || signer.equals(otherSigner))
            throw new SyntheticMismatch("verdict=PEER_ANCESTOR_OR_SCOPE_MISMATCH");
        KnowledgeScopedPeerHighWater.recordAncestors(history, signer, new String[]{a, d});
        KnowledgeScopedPeerHighWater.recordAncestors(history, otherSigner, new String[]{a, b});
        final String record = KnowledgeScopedPeerInbox.recordName(a, c);
        if (Arrays.equals(KnowledgeScopedPeerInbox.aad(scope, record), KnowledgeScopedPeerInbox.aad(other, record)))
            throw new SyntheticMismatch("verdict=PEER_AAD_SCOPE_MISMATCH");
        return "canonical ledger roundtrip; ancestor refusal, divergent branch allowed, scope and AAD isolation; no device key access";
    }

    /** Production chunked cipher using an isolated cache, not scheduled backup. */
    private String checkSyntheticPortableCipher() throws Exception {
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create portable cipher QA sandbox");
        final char[] password = "synthetic-portable-qa-password".toCharArray();
        final byte[] plain = new byte[1024 * 1024 + 17];
        Arrays.fill(plain, (byte) 42);
        try {
            ensureRunning();
            final ByteArrayOutputStream encrypted = new ByteArrayOutputStream();
            try (OutputStream out = KnowledgePortableCipher.encrypt(encrypted, password)) {
                out.write(plain);
            }
            final byte[] sealed = encrypted.toByteArray();
            final File staged = KnowledgePortableCipher.decryptToVerifiedStaging(
                    new ByteArrayInputStream(sealed), sandbox, password, this::isCancelled);
            if (!Arrays.equals(plain, readFixtureBytes(staged)) || !staged.delete())
                throw new SyntheticMismatch("verdict=PORTABLE_CIPHER_ROUNDTRIP");
            ensureRunning();
            boolean refused = false;
            try {
                KnowledgePortableCipher.decryptToVerifiedStaging(new ByteArrayInputStream(
                        Arrays.copyOf(sealed, sealed.length - 1)), sandbox, password, this::isCancelled);
            } catch (Exception expected) { refused = true; }
            final String[] remaining = sandbox.list();
            if (!refused || remaining == null || remaining.length != 0)
                throw new SyntheticMismatch("verdict=PORTABLE_CIPHER_TRUNCATION");
            return "DPKSB002 multi-chunk roundtrip, mandatory authenticated final record, failed staging cleanup; synthetic only";
        } finally {
            Arrays.fill(password, (char) 0);
            Arrays.fill(plain, (byte) 0);
            removeSandbox(sandbox);
        }
    }

    private String checkSyntheticE5Ranking() throws Exception {
        final KnowledgeE5RetrievalBenchmark.Report metrics = KnowledgeE5RetrievalBenchmark.run(
                (purpose, text) -> new float[]{1, 0}, () -> !isCancelled());
        if (metrics.passages != 12 || metrics.queries != 4 || metrics.samples != 16
                || Math.abs(metrics.recall5 - 0.75) > 0.000001
                || Math.abs(metrics.recall10 - 1.0) > 0.000001
                || Math.abs(metrics.precision5 - 0.15) > 0.000001
                || !metrics.corpusSha256.matches("[0-9a-f]{64}"))
            throw new SyntheticMismatch("verdict=E5_RANK_METRIC_MISMATCH");
        final KnowledgeComparativeRetrievalRunner.Report comparative =
                KnowledgeComparativeRetrievalRunner.run(context,
                        (purpose,text)->new float[]{1,0,0,0,0,0,0,0},()->!isCancelled());
        if (comparative.documents != 24 || comparative.queries != 14
                || comparative.fts.answerable != 12 || comparative.fts.noGold != 2
                || comparative.semantic.noGoldWithHits != 2
                || comparative.trainCount != 16 || comparative.validationCount != 8
                || comparative.fts12.noGoldWithHits != comparative.personalized.noGoldWithHits
                || comparative.paired.wins + comparative.paired.ties + comparative.paired.losses != 12
                || !comparative.trainingSha256.matches("[0-9a-f]{64}")
                || !comparative.corpusSha256.matches("[0-9a-f]{64}"))
            throw new SyntheticMismatch("verdict=M7_COMPARATIVE_FIXTURE_MISMATCH");
        return "12 passages, 4 questions, 16 timed samples, deterministic tie/gold metrics; "
                + "M7 actual isolated FTS4/LSH/RRF, 24 notes/14 questions; M6 16 train/8 validation, paired external ranking; "
                + "artificial vectors only, no weights or model quality measurement";
    }

    private String checkSyntheticSequentialReader() throws Exception {
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create book QA sandbox");
        try {
            final KnowledgeBookStore library = new KnowledgeBookStore(new File(sandbox, "library"));
            final KnowledgeBookStore.Book book = library.importBook(new ByteArrayInputStream(
                    "# A\nFirst.\nRepeated.\n# B\nRepeated.\nLast.\n".getBytes(StandardCharsets.UTF_8)), "qa.md");
            ensureRunning();
            library.verify(book);
            final KnowledgeBookText.Result text = KnowledgeBookReader.extract(book.file, book.extension);
            final KnowledgeBookReadingNavigation.Step next = KnowledgeBookReadingNavigation.move(
                    library, book, text, 1, 1);
            final String markdown = KnowledgeBookCitation.markdown(book.title,
                    book.file.getName().substring(0, 64), next.passage, next.index);
            final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.findGeneratedCitation(markdown);
            if (text.passages.size() != 4 || next.index != 2 || reference == null
                    || reference.passageIndex != 2
                    || KnowledgeBookNoteLink.findVerifiedPassage(text, reference) != next.passage
                    || KnowledgeBookReadingNavigation.move(library, book, text, 2, -1).index != 1)
                throw new SyntheticMismatch("verdict=BOOK_READER_POSITION_MISMATCH");
            boolean boundary = false;
            try { KnowledgeBookReadingNavigation.move(library, book, text, 0, -1); }
            catch (IOException expected) { boundary = true; }
            ensureRunning();
            writeFixture(book.file, "Synthetic modification");
            boolean changed = false;
            try { KnowledgeBookReadingNavigation.move(library, book, text, 1, 1); }
            catch (IOException expected) { changed = true; }
            if (!boundary || !changed) throw new SyntheticMismatch("verdict=BOOK_READER_GUARD_MISMATCH");
            return "synthetic import, section transition, indexed citation, previous, boundary and tamper refusal; "
                    + "no UI touch or real library access";
        } finally {
            removeSandbox(sandbox);
        }
    }

    private void runEditorChecks() throws InterruptedIOException {
        step("UI-STATE-22", this::checkSyntheticWorkspaceNavigation);
        step("UI-HISTORY-22", this::checkSyntheticProcessHistory);
        step("EDITOR-22-SUITE", this::checkSyntheticStage22Editor);
        report.add("SKIP", "EDITOR-22-UI", 0,
                "real touch, keyboard, rotation, TalkBack, font scale and task lifecycle "
                        + "need observed device UI; synthetic bridge PASS is not UI signoff");
    }

    /** Device-side pure transition checks; no touch automation or source/journal I/O. */
    private String checkSyntheticWorkspaceNavigation() throws SyntheticMismatch {
        final KnowledgeWorkspaceNavigation state = new KnowledgeWorkspaceNavigation(10, 20, 30, 40);
        if (state.page() != 10 || state.backAction() != KnowledgeWorkspaceNavigation.BackAction.FINISH
                || state.openDecisionDetail()) {
            throw new SyntheticMismatch("verdict=UI_DEFAULT_INVALID");
        }
        state.select(20);
        if (!state.openDecisionDetail()
                || state.backAction() != KnowledgeWorkspaceNavigation.BackAction.CLOSE_DETAIL) {
            throw new SyntheticMismatch("verdict=UI_DETAIL_BACK_INVALID");
        }
        state.closeDecisionDetail();
        if (state.backAction() != KnowledgeWorkspaceNavigation.BackAction.LIBRARY
                || state.select(30) != 30 || state.openDecisionDetail()
                || state.select(-1) != 10) {
            throw new SyntheticMismatch("verdict=UI_NAVIGATION_INVALID");
        }
        final String sample = "# Synthetic\n🎯 Марс является планетой.\n";
        if (!KnowledgeEditorReviewGuard.matchesSavedSource(sample, sample, sample)
                || KnowledgeEditorReviewGuard.matchesSavedSource(sample, sample + "!", sample)
                || KnowledgeEditorReviewGuard.matchesSavedSource(sample, sample, sample + "!")) {
            throw new SyntheticMismatch("verdict=UI_SAVE_GUARD_INVALID");
        }
        return "synthetic tab/back/detail transitions and unsaved-source handoff guard pass; "
                + "no touch or journal commit tested";
    }

    private String checkSyntheticProcessHistory() throws SyntheticMismatch {
        final KnowledgeProcessHistory history = new KnowledgeProcessHistory();
        for (int i = 1; i <= 40; i++) {
            history.record(KnowledgeProcessHistory.Operation.SCAN,
                    KnowledgeProcessHistory.Outcome.COMPLETED, i);
        }
        final KnowledgeProcessHistory restored =
                KnowledgeProcessHistory.fromStored(history.serialize());
        if (restored.recent().size() != KnowledgeProcessHistory.MAX_EVENTS
                || restored.recent().get(0).timestamp != 40
                || restored.recent().get(31).timestamp != 9
                || KnowledgeProcessHistory.fromStored(
                "123|/private/synthetic.md|STARTED\n").recent().size() != 0) {
            throw new SyntheticMismatch("verdict=UI_EVENT_LOG_INVALID");
        }
        return "bounded code-only events, privacy filter and persisted order verified; "
                + "actual long-running Android scheduling is not tested";
    }

    private void step(final String code, final Check check) throws InterruptedIOException {
        ensureRunning();
        notifyProgress(code, 0, 0);
        final long start = SystemClock.elapsedRealtime();
        try {
            final String detail = check.run();
            report.add("PASS", code, SystemClock.elapsedRealtime() - start, detail);
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (SkippedCheck skipped) {
            report.add("SKIP", code, SystemClock.elapsedRealtime() - start, skipped.reason);
        } catch (SyntheticMismatch mismatch) {
            report.add("FAIL", code, SystemClock.elapsedRealtime() - start,
                    mismatch.countOnlyDetails);
        } catch (Exception error) {
            report.add("FAIL", code, SystemClock.elapsedRealtime() - start,
                    "exception=" + safeErrorClass(error) + " (details withheld for privacy)");
        }
        ensureRunning();
    }

    /** Stage 22 synthetic bridge: the selected vault/index/journal are never supplied. */
    private String checkSyntheticStage22Editor() throws Exception {
        ensureRunning();
        final JSONObject result = KnowledgePythonBridge.stage22EditorSelfTest(context,
                context.getCacheDir().getCanonicalPath());
        if (!"dpksys.stage22_editor_selftest.v1".equals(result.getString("protocol"))
                || !result.getBoolean("synthetic_only")
                || result.getBoolean("used_selected_vault")
                || !result.getBoolean("read_only_user_data")
                || !result.getBoolean("requires_manual_ui_qa")) {
            throw new SyntheticMismatch("verdict=UNTRUSTED_EDITOR_QA_CONTRACT");
        }
        final JSONArray checks = result.getJSONArray("checks");
        if (checks.length() < 10 || checks.length() > 40
                || result.getInt("passed") + result.getInt("failed") != checks.length()) {
            throw new SyntheticMismatch("verdict=EDITOR_QA_COUNT_MISMATCH");
        }
        int passed = 0;
        int failed = 0;
        for (int i = 0; i < checks.length(); i++) {
            ensureRunning();
            final JSONObject row = checks.getJSONObject(i);
            final String code = row.getString("code");
            if (!code.matches("EDITOR-[A-Z0-9-]{4,28}")) {
                throw new SyntheticMismatch("verdict=EDITOR_QA_CODE_MISMATCH");
            }
            final boolean ok = row.getBoolean("passed");
            report.add(ok ? "PASS" : "FAIL", code, 0,
                    ok ? "isolated synthetic bridge assertions passed"
                            : "isolated synthetic bridge assertions failed; details withheld");
            if (ok) passed++; else failed++;
        }
        if (passed != result.getInt("passed") || failed != result.getInt("failed")
                || failed != 0) {
            throw new SyntheticMismatch("syntheticChecks=" + checks.length()
                    + ", failedChecks=" + failed);
        }
        return "syntheticChecks=" + passed
                + ", failures=0, temporaryCacheCleaned=true, selectedVaultUntouched=true";
    }

    /** Private synthetic source-pair and journal test; no selected vault reads. */
    private String checkSyntheticStage18Versions() throws Exception {
        ensureRunning();
        final JSONObject result = KnowledgePythonBridge.stage18VersionSelfTest(context,
                context.getCacheDir().getCanonicalPath());
        if (!"dpksys.stage18_version_selftest.v1".equals(result.getString("protocol"))
                || !result.getBoolean("synthetic_only")
                || result.getBoolean("used_selected_vault")
                || !result.getBoolean("read_only_user_data")
                || !result.getBoolean("requires_manual_ui_qa")) {
            throw new SyntheticMismatch("verdict=UNTRUSTED_VERSION_QA_CONTRACT");
        }
        final JSONArray checks = result.getJSONArray("checks");
        if (checks.length() != 6
                || result.getInt("passed") + result.getInt("failed") != checks.length()) {
            throw new SyntheticMismatch("verdict=VERSION_QA_COUNT_MISMATCH");
        }
        int failures = 0;
        for (int i = 0; i < checks.length(); i++) {
            ensureRunning();
            final JSONObject row = checks.getJSONObject(i);
            if (!row.getString("code").matches("VERSION-[A-Z0-9-]{4,28}")) {
                throw new SyntheticMismatch("verdict=VERSION_QA_CODE_MISMATCH");
            }
            if (!row.getBoolean("passed")) failures++;
            report.add(row.getBoolean("passed") ? "PASS" : "FAIL", row.getString("code"), 0,
                    row.getBoolean("passed") ? "isolated version bridge assertions passed"
                            : "isolated version bridge assertions failed");
        }
        if (failures != 0 || result.getInt("failed") != failures) {
            throw new SyntheticMismatch("syntheticChecks=" + checks.length()
                    + ", failedChecks=" + failures);
        }
        return "syntheticChecks=6, failures=0, temporaryCacheCleaned=true, "
                + "selectedVaultUntouched=true";
    }

    private String checkRealVaultReadOnly() throws Exception {
        if (notebook == null || !notebook.isDirectory()) {
            throw new SkippedCheck("notebook not selected/accessible");
        }
        final KnowledgeVaultScanner.Snapshot scan = KnowledgeVaultScanner.scan(notebook,
                KnowledgeVaultScanner.MAX_NOTES, this::isCancelled,
                (notes, directories) -> notifyProgress("SCAN-01", notes, -1));
        int oversized = 0;
        for (final KnowledgeVaultScanner.Note note : scan.notes) {
            if (note.sizeBytes > KnowledgeLocalIndex.MAX_INDEX_BYTES_PER_NOTE) {
                oversized++;
            }
        }
        if (scan.truncated || scan.unreadableDirectories > 0) {
            report.add("WARN", "SCAN-PARTIAL", 0,
                    "truncated=" + scan.truncated + ", unreadableDirectories="
                            + scan.unreadableDirectories);
        }
        return "notes=" + scan.notes.size() + ", oversized=" + oversized
                + ", unreadableDirectories=" + scan.unreadableDirectories
                + ", truncated=" + scan.truncated + "; content not read";
    }

    private String checkRealIndexReadOnly() throws SkippedCheck {
        if (!actualIndex.hasDerivedIndex()) {
            throw new SkippedCheck("no committed derived index yet; refresh library first");
        }
        final KnowledgeLocalIndex.IndexHealth health = actualIndex.healthReport();
        if (!health.isHealthy()) {
            report.add("WARN", "INDEX-INTEGRITY", 0,
                    health.isStructurallyHealthy()
                            ? "SQLite read-only quick_check non-ok; structural counts agree; "
                                    + "cannot distinguish engine limitation from corruption; no repair performed"
                            : "index relationships inconsistent; rebuild requires explicit approval");
        }
        return "quick_check=" + ("ok".equals(health.quickCheck) ? "ok" : "not-ok")
                + ", baseTablesQuickCheck=" + health.baseTablesQuickCheck
                + ", ftsStorageQuickCheck=" + health.ftsStorageQuickCheck
                + ", sqliteVersion=" + safeVersion(health.sqliteVersion)
                + ", quickCheckNotesReadOnly=" + scopedQuickStatus(health.notesQuickCheck)
                + ", quickCheckFtsReadOnly=" + scopedQuickStatus(health.ftsQuickCheck)
                + ", structuralHealthy=" + health.isStructurallyHealthy()
                + ", healthy=" + health.isHealthy()
                + ", sources=" + health.sources + ", fts=" + health.textRows
                + ", unverifiedSources=" + health.unverifiedSources
                + ", scannedBodyRows=" + health.scannedBodyRows
                + ", scannedFilenameOnlyRows=" + health.scannedFilenameOnlyRows
                + ", scannedMissingFts=" + health.scannedMissingFts
                + ", missingFts=" + health.missingTextRows
                + ", orphanFts=" + health.orphanTextRows
                + ", embeddedNotes=" + health.embeddedNotes
                + ", vectorComplete=" + health.vectorComplete
                + ", vectorTruncated=" + health.vectorTruncated
                + ", vectorIncomplete=" + health.vectorIncomplete
                + ", vectorNotCurrent=" + health.vectorNotCurrent
                + ", chunks=" + health.embeddedChunks
                + ", lsh=" + health.lshRows
                + ", orphanEmbeddings=" + health.orphanEmbeddingNotes
                + ", orphanChunks=" + health.orphanChunks
                + ", orphanLsh=" + health.orphanLsh
                + ", lastScanCount=" + health.lastScanCount
                + ", lastScanIncomplete=" + health.lastScanIncomplete;
    }

    private String checkMarkdown() {
        final KnowledgeMarkdownMetadata.Parsed parsed = KnowledgeMarkdownMetadata.parse(
                "synthetic.md", FIXTURE_TEXT);
        if (!"Synthetic title".equals(parsed.title)
                || !parsed.possibleLinks.equals(Arrays.asList("beta"))) {
            throw new IllegalStateException("Metadata mismatch");
        }
        return "heading parsed; 1 valid link; fenced pseudo-link excluded";
    }

    private String checkPythonCore() throws Exception {
        final JSONObject result = KnowledgePythonBridge.inspect(context,
                "synthetic.md", FIXTURE_TEXT);
        if (!result.getBoolean("coverage_ok") || !result.getBoolean("read_only")
                || result.getInt("fragment_count") < 1) {
            throw new IllegalStateException("Core coverage failed");
        }
        return "embedded Python core loaded; losslessCoverage=true; fragments="
                + result.getInt("fragment_count") + "; readOnly=true";
    }

    private String checkEmbeddingPrimitives() {
        final float[] vector = new float[]{2, 1, 0, 0, 1, 0, -1, 0};
        final float[] normalized = KnowledgeEmbeddingVectors.normalize(vector);
        final byte[] encoded = KnowledgeEmbeddingVectors.encode(normalized);
        final double similarity = KnowledgeEmbeddingVectors.similarity(normalized, encoded);
        final int[] buckets = KnowledgeEmbeddingLsh.buckets(normalized);
        final int[] probes = KnowledgeEmbeddingLsh.probes(normalized);
        if (similarity < .999 || similarity > 1.001
                || !Arrays.equals(normalized, KnowledgeEmbeddingVectors.decode(encoded))
                || buckets.length != KnowledgeEmbeddingLsh.TABLES
                || probes.length != KnowledgeEmbeddingLsh.PROBES) {
            throw new IllegalStateException("Vector roundtrip mismatch");
        }
        return "float32 roundtrip; cosine=" + String.format(Locale.ROOT, "%.4f", similarity)
                + "; LSH tables=" + buckets.length + "; probes=" + probes.length;
    }

    /** No real model call: validate revision-sealed checkpoints and legacy exclusion. */
    private String checkSyntheticEmbeddingSourceSeal() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create embedding sandbox");
        }
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) {
                throw new IOException("Could not create synthetic embedding vault");
            }
            final File source = new File(vault, "vector.md");
            final String text = "# Vector\nSynthetic embeddable source, no network.\n";
            writeFixture(source, text);
            final byte[] sourceHash = sha256(source);
            final byte[] wrongHash = sourceHash.clone();
            wrongHash[0] ^= 0x01;
            final File dbFile = new File(sandbox, "qa-vectors.sqlite");
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(dbFile);
            testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 10,
                    this::isCancelled), this::isCancelled);
            final String key = "qa-synthetic-vector-model";
            final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                    KnowledgeEmbeddingChunks.fromNote(text);
            final float[] vector = KnowledgeEmbeddingVectors.normalize(
                    new float[]{2, 1, 0, 0, 1, 0, -1, 0});
            if (chunks.size() != 1 || testIndex.beginEmbedding("vector.md",
                    source.lastModified(), source.length(), key,
                    chunks.size(), false, sourceHash) != 0) {
                throw new SyntheticMismatch("verdict=EMBED_SOURCE_BEGIN_MISMATCH");
            }
            boolean mismatchedBatchRejected = false;
            try {
                testIndex.appendEmbeddingBatch("vector.md", source.lastModified(),
                        source.length(), key, chunks, 0, new float[][]{vector}, wrongHash);
            } catch (IllegalStateException expected) {
                mismatchedBatchRejected = true;
            }
            if (!mismatchedBatchRejected || testIndex.hasEmbeddings("vector.md",
                    source.lastModified(), source.length(), key)) {
                throw new SyntheticMismatch("verdict=EMBED_SOURCE_STALE_BATCH_ACCEPTED");
            }
            testIndex.appendEmbeddingBatch("vector.md", source.lastModified(), source.length(),
                    key, chunks, 0, new float[][]{vector}, sourceHash);
            if (!testIndex.hasEmbeddings("vector.md", source.lastModified(), source.length(), key)
                    || !testIndex.embeddedPaths(key).contains("vector.md")
                    || testIndex.embeddingNoteCount(key) != 1
                    || testIndex.semanticSearch(key, vector, 8).size() != 1) {
                throw new SyntheticMismatch("verdict=EMBED_SOURCE_RETRIEVAL_MISMATCH");
            }
            boolean wrongSourceRejected = false;
            try {
                testIndex.beginEmbedding("vector.md", source.lastModified(), source.length(),
                        key, chunks.size(), false, wrongHash);
            } catch (IllegalStateException expected) {
                wrongSourceRejected = true;
            }
            if (!wrongSourceRejected || !testIndex.embeddedPaths(key).contains("vector.md")) {
                throw new SyntheticMismatch("verdict=EMBED_SOURCE_REVISION_ACCEPTED");
            }
            // Existing v1-v4 vectors have no trustworthy source-byte identity.
            // Keep their rows, but prevent search and reuse until explicit rebuild.
            try (SQLiteDatabase legacy = SQLiteDatabase.openOrCreateDatabase(dbFile, null)) {
                legacy.execSQL("UPDATE embedding_notes SET source_sha256=NULL "
                        + "WHERE path='vector.md'");
            }
            if (testIndex.hasEmbeddings("vector.md", source.lastModified(), source.length(), key)
                    || testIndex.embeddedPaths(key).contains("vector.md")
                    || testIndex.embeddingNoteCount(key) != 0
                    || !testIndex.semanticSearch(key, vector, 8).isEmpty()
                    || testIndex.beginEmbedding("vector.md", source.lastModified(),
                            source.length(), key, chunks.size(), false, sourceHash) != 0
                    || !Arrays.equals(sourceHash, sha256(source))) {
                throw new SyntheticMismatch("verdict=UNSEALED_LEGACY_VECTOR_REUSED");
            }
            return "syntheticVector=1, byteSeal=true, staleBatchRejected=true, "
                    + "legacyUnsealedExcluded=true, sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** A cancelled manual E5 build keeps only atomic, source-sealed checkpoints.
     * Exercise the Android SQLite path with artificial vectors, never a model or vault.
     */
    private String checkSyntheticEmbeddingResume() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create resume sandbox");
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) throw new IOException("Cannot create resume vault");
            final File note = new File(vault, "resume.md");
            final String body = "# Synthetic resume\n"
                    + new String(new char[920]).replace('\0', 'x');
            writeFixture(note, body);
            final long modified = note.lastModified();
            final long size = note.length();
            final byte[] sourceSha = sha256(note);
            final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                    KnowledgeEmbeddingChunks.fromNote(body);
            if (chunks.size() != 2) {
                throw new SyntheticMismatch("verdict=EMBED_RESUME_FIXTURE_INVALID");
            }
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-resume.sqlite"));
            testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 4,
                    this::isCancelled), this::isCancelled);
            final String model = "qa-synthetic-local-e5-resume";
            final float[] first = KnowledgeEmbeddingVectors.normalize(
                    new float[]{1, 0, 0, 0, 0, 0, 0, 0});
            final float[] second = KnowledgeEmbeddingVectors.normalize(
                    new float[]{0, 1, 0, 0, 0, 0, 0, 0});
            if (testIndex.beginEmbedding("resume.md", modified, size, model,
                    chunks.size(), false, sourceSha) != 0) {
                throw new SyntheticMismatch("verdict=EMBED_RESUME_BEGIN_INVALID");
            }
            testIndex.appendEmbeddingBatch("resume.md", modified, size, model,
                    chunks, 0, new float[][]{first}, sourceSha);
            // Simulate an interrupted process: no second batch is sent, and the
            // partial vector must not be visible to retrieval or completedPaths.
            if (testIndex.previewEmbeddingResumeOffset("resume.md", modified, size,
                    model, chunks.size(), false, sourceSha) != 1
                    || testIndex.hasEmbeddings("resume.md", modified, size, model)
                    || testIndex.embeddedPaths(model).contains("resume.md")
                    || testIndex.embeddingNoteCount(model) != 0
                    || !testIndex.semanticSearch(model, first, 8).isEmpty()) {
                throw new SyntheticMismatch("verdict=EMBED_PARTIAL_RESUME_DISCLOSED");
            }
            boolean staleOffsetRejected = false;
            try {
                testIndex.appendEmbeddingBatch("resume.md", modified, size, model,
                        chunks, 0, new float[][]{second}, sourceSha);
            } catch (IllegalStateException expected) {
                staleOffsetRejected = true;
            }
            if (!staleOffsetRejected || testIndex.beginEmbedding("resume.md", modified,
                    size, model, chunks.size(), false, sourceSha) != 1) {
                throw new SyntheticMismatch("verdict=EMBED_RESUME_OFFSET_REUSED_BADLY");
            }
            testIndex.appendEmbeddingBatch("resume.md", modified, size, model,
                    chunks, 1, new float[][]{second}, sourceSha);
            if (!testIndex.hasEmbeddings("resume.md", modified, size, model)
                    || testIndex.embeddingNoteCount(model) != 1
                    || testIndex.previewEmbeddingResumeOffset("resume.md", modified,
                            size, model, chunks.size(), false, sourceSha) != 2
                    || testIndex.semanticSearch(model, second, 8).size() != 1) {
                throw new SyntheticMismatch("verdict=EMBED_RESUME_COMPLETION_LOST");
            }

            // Source revision after the interrupted run must invalidate the
            // checkpoint even when the replacement has exactly the same size.
            final String revised = body.replaceFirst("x", "y");
            writeFixture(note, revised);
            if (note.length() != size || !note.setLastModified(modified + 5000L)) {
                throw new SyntheticMismatch("verdict=EMBED_RESUME_SOURCE_FIXTURE_INVALID");
            }
            testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 4,
                    this::isCancelled), this::isCancelled);
            boolean staleSourceRejected = false;
            try {
                testIndex.beginEmbedding("resume.md", modified, size, model,
                        chunks.size(), false, sourceSha);
            } catch (IllegalStateException expected) {
                staleSourceRejected = true;
            }
            if (!staleSourceRejected || testIndex.beginEmbedding("resume.md",
                    note.lastModified(), note.length(), model, chunks.size(), false,
                    sha256(note)) != 0 || testIndex.embeddingNoteCount(model) != 0
                    || !testIndex.semanticSearch(model, second, 8).isEmpty()) {
                throw new SyntheticMismatch("verdict=EMBED_RESUME_REVISED_SOURCE_REUSED");
            }
            return "syntheticNotes=1, checkpoint=1/2, incompleteHidden=true, "
                    + "staleOffsetRejected=true, resumed=2/2, "
                    + "sameSizeRevisionStartsAtZero=true, noModelCall=true, "
                    + "selectedVaultUntouched=true";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** MODEL-M1 in the unified button: isolated 64-byte fixtures, never real weights or SAF. */
    private String checkSyntheticModelShelf() throws Exception {
        ensureRunning();
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Could not create synthetic model sandbox");
        try {
            final File shelfDirectory = new File(sandbox, "models");
            final KnowledgeModelFiles shelf = new KnowledgeModelFiles(shelfDirectory);
            final byte[] fakeWeights = syntheticModelBytes();
            final String sha = syntheticModelSha(fakeWeights);
            boolean badDigestRejected = false;
            try {
                shelf.importFile(new ByteArrayInputStream(fakeWeights), "qa-model.gguf",
                        KnowledgeModelPolicy.Role.EMBEDDING,
                        "0000000000000000000000000000000000000000000000000000000000000000",
                        null);
            } catch (IOException expected) {
                badDigestRejected = "SHA_MISMATCH".equals(
                        KnowledgeModelTransferDiagnostic.code(expected));
            }
            ensureRunning();
            final byte[] wrongHeader = fakeWeights.clone();
            wrongHeader[0] = 'X';
            boolean badHeaderRejected = false;
            try {
                shelf.importFile(new ByteArrayInputStream(wrongHeader), "qa-invalid.gguf",
                        KnowledgeModelPolicy.Role.EMBEDDING);
            } catch (IOException expected) {
                badHeaderRejected = "INVALID_MODEL_BYTES".equals(
                        KnowledgeModelTransferDiagnostic.code(expected));
            }
            final File[] rejectedResidue = shelfDirectory.listFiles();
            if (!badDigestRejected || !badHeaderRejected || rejectedResidue == null
                    || rejectedResidue.length != 0 || !shelf.installed().isEmpty()) {
                throw new SyntheticMismatch("verdict=MODEL_STORE_REJECT_INVALID_FAILED");
            }
            ensureRunning();
            final long[] bytesCopied = {0};
            final KnowledgeModelFiles.Entry embedding = shelf.importFile(
                    new ByteArrayInputStream(fakeWeights), "qa-model.gguf",
                    KnowledgeModelPolicy.Role.EMBEDDING, sha, count -> bytesCopied[0] = count);
            if (embedding.bytes != fakeWeights.length || bytesCopied[0] != fakeWeights.length
                    || !sha.equals(embedding.sha256) || shelf.installed().size() != 1) {
                throw new SyntheticMismatch("verdict=MODEL_STORE_IMPORT_OR_SHA_FAILED");
            }
            ensureRunning();
            final KnowledgeModelFiles.Entry reranker = shelf.importFile(
                    new ByteArrayInputStream(fakeWeights), "qa-shared.gguf",
                    KnowledgeModelPolicy.Role.RERANKING, sha, null);
            final File sharedBlob = new File(shelfDirectory, sha + ".gguf");
            if (shelf.installed().size() != 2 || !sharedBlob.isFile()
                    || !shelf.delete(embedding) || shelf.installed().size() != 1
                    || !sharedBlob.isFile() || !shelf.delete(reranker)
                    || !shelf.installed().isEmpty() || sharedBlob.exists()) {
                throw new SyntheticMismatch("verdict=MODEL_STORE_SHARED_DELETE_FAILED");
            }
            return "syntheticBytes=64, checksumMismatchRejected=true, "
                    + "invalidHeaderRejected=true, verifiedImport=true, "
                    + "sharedBlobPreservedUntilLastDelete=true, "
                    + "selectedModelsUntouched=true, realInference=false, network=false";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Offline checkpoint and SHA lifecycle only: no HTTP, actual weights or SAF. */
    private String checkSyntheticModelResume() throws Exception {
        ensureRunning();
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Could not create synthetic resume sandbox");
        try {
            final KnowledgeModelFiles shelf = new KnowledgeModelFiles(new File(sandbox, "models"));
            final byte[] fakeWeights = syntheticModelBytes();
            final String sha = syntheticModelSha(fakeWeights);
            final String filename = "qa-resume.gguf";
            // Simulate an interrupted stream. A trusted checksum is supplied
            // before any bytes enter the private checkpoint.
            final InputStream broken = new InputStream() {
                private int position;

                @Override public int read() throws IOException {
                    if (position == 20) throw new IOException("Synthetic connection interruption");
                    return fakeWeights[position++] & 255;
                }

                @Override public int read(final byte[] target, final int offset, final int length)
                        throws IOException {
                    if (position == 20) throw new IOException("Synthetic connection interruption");
                    if (length == 0) return 0;
                    final int copy = Math.min(length, 20 - position);
                    System.arraycopy(fakeWeights, position, target, offset, copy);
                    position += copy;
                    return copy;
                }
            };
            boolean truncatedRejected = false;
            try (InputStream source = broken) {
                shelf.importResumed(source, filename, KnowledgeModelPolicy.Role.EMBEDDING,
                        sha, 0, null);
            } catch (IOException expected) {
                truncatedRejected = true;
            }
            ensureRunning();
            if (!truncatedRejected || shelf.resumeBytes(sha, filename) != 20
                    || !shelf.installed().isEmpty()) {
                throw new SyntheticMismatch("verdict=MODEL_RESUME_CHECKPOINT_MISSING");
            }
            // A wrong resume offset must not append or register anything.
            boolean offsetRejected = false;
            try {
                shelf.importResumed(new ByteArrayInputStream(fakeWeights), filename,
                        KnowledgeModelPolicy.Role.EMBEDDING, sha, 19, null);
            } catch (IOException expected) {
                offsetRejected = true;
            }
            if (!offsetRejected || shelf.resumeBytes(sha, filename) != 20
                    || !shelf.installed().isEmpty()) {
                throw new SyntheticMismatch("verdict=MODEL_RESUME_OFFSET_ACCEPTED");
            }
            ensureRunning();
            final long[] bytesCopied = {0};
            final KnowledgeModelFiles.Entry resumed = shelf.importResumed(
                    new ByteArrayInputStream(Arrays.copyOfRange(fakeWeights, 20, 64)),
                    filename, KnowledgeModelPolicy.Role.EMBEDDING, sha, 20,
                    count -> bytesCopied[0] = count);
            if (resumed.bytes != 64 || !sha.equals(resumed.sha256)
                    || bytesCopied[0] != 64 || shelf.resumeBytes(sha, filename) != 0
                    || shelf.installed().size() != 1) {
                throw new SyntheticMismatch("verdict=MODEL_RESUME_HASH_OR_REGISTRATION_FAILED");
            }
            // A complete transfer with an incorrect expected digest cannot
            // register a second model or retain the untrusted checkpoint.
            final String wrongSha = "0000000000000000000000000000000000000000000000000000000000000000";
            boolean wrongShaRejected = false;
            try {
                shelf.importResumed(new ByteArrayInputStream(fakeWeights), "qa-wrong.gguf",
                        KnowledgeModelPolicy.Role.RERANKING, wrongSha, 0, null);
            } catch (IOException expected) {
                wrongShaRejected = "SHA_MISMATCH".equals(
                        KnowledgeModelTransferDiagnostic.code(expected));
            }
            ensureRunning();
            if (!wrongShaRejected || shelf.resumeBytes(wrongSha, "qa-wrong.gguf") != 0
                    || shelf.installed().size() != 1 || !shelf.delete(resumed)
                    || !shelf.installed().isEmpty()) {
                throw new SyntheticMismatch("verdict=MODEL_RESUME_BAD_HASH_RETAINED");
            }
            return "syntheticBytes=64, interruptedAt=20, privateCheckpoint=true, "
                    + "wrongOffsetRejected=true, rehashedAllBytes=true, "
                    + "invalidDigestDiscarded=true, modelShelfEmpty=true, "
                    + "selectedModelsUntouched=true, network=false";
        } finally {
            removeSandbox(sandbox);
        }
    }

    private static byte[] syntheticModelBytes() {
        final byte[] bytes = new byte[64];
        bytes[0] = 'G'; bytes[1] = 'G'; bytes[2] = 'U'; bytes[3] = 'F';
        bytes[4] = 3; // GGUF v3 header only, deliberately not a runnable model.
        for (int i = 8; i < bytes.length; i++) bytes[i] = (byte) i;
        return bytes;
    }

    /** Simulated low-space volume, never consumes the phone's real free capacity. */
    private String checkSyntheticModelStorageReserve() throws Exception {
        ensureRunning();
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Could not create capacity sandbox");
        try {
            final long simulatedFree = 16L * 1024L * 1024L + 8;
            final File shelfDirectory = new File(sandbox, "models");
            final KnowledgeModelFiles shelf = new KnowledgeModelFiles(shelfDirectory,
                    directory -> simulatedFree);
            boolean oversizedRejected = false;
            try {
                shelf.requireAdditionalCapacity(Long.MAX_VALUE);
            } catch (IOException expected) {
                oversizedRejected = "STORAGE_FULL".equals(
                        KnowledgeModelTransferDiagnostic.code(expected));
            }
            ensureRunning();
            boolean streamingRejected = false;
            try {
                shelf.importFile(new ByteArrayInputStream(syntheticModelBytes()),
                        "qa-capacity.gguf", KnowledgeModelPolicy.Role.EMBEDDING);
            } catch (IOException expected) {
                streamingRejected = "STORAGE_FULL".equals(
                        KnowledgeModelTransferDiagnostic.code(expected));
            }
            final File[] residual = shelfDirectory.listFiles();
            if (!oversizedRejected || !streamingRejected || residual == null
                    || residual.length != 0 || !shelf.installed().isEmpty()) {
                throw new SyntheticMismatch("verdict=MODEL_STORAGE_RESERVE_BYPASSED");
            }
            return "syntheticBytes=64, simulatedFreeOverReserve=8, "
                    + "announcedOverflowRejected=true, streamingWriteRejected=true, "
                    + "unregistered=true, temporaryFilesCleaned=true, "
                    + "realSpaceUntouched=true, network=false";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** A misbehaving SAF/HTTP stream cannot spin without progress indefinitely. */
    private String checkSyntheticModelStreamStall() throws Exception {
        ensureRunning();
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Could not create stalled stream sandbox");
        try {
            final File shelfDirectory = new File(sandbox, "models");
            final KnowledgeModelFiles shelf = new KnowledgeModelFiles(shelfDirectory);
            final int[] zeroReads = {0};
            boolean stalledRejected = false;
            try (InputStream stuck = new InputStream() {
                @Override public int read() {
                    zeroReads[0]++;
                    return 0;
                }

                @Override public int read(final byte[] target, final int offset, final int length) {
                    zeroReads[0]++;
                    return 0;
                }
            }) {
                shelf.importFile(stuck, "qa-stalled.gguf", KnowledgeModelPolicy.Role.EMBEDDING);
            } catch (IOException expected) {
                stalledRejected = "STREAM_STALLED".equals(
                        KnowledgeModelTransferDiagnostic.code(expected));
            }
            final File[] residual = shelfDirectory.listFiles();
            if (!stalledRejected || zeroReads[0] != KnowledgeModelFiles.MAX_ZERO_READS
                    || residual == null || residual.length != 0
                    || !shelf.installed().isEmpty()) {
                throw new SyntheticMismatch("verdict=MODEL_STALLED_STREAM_ACCEPTED");
            }
            return "emptyReadLimit=" + zeroReads[0]
                    + ", stalledStreamRejected=true, noRegisteredModel=true, "
                    + "temporaryFilesCleaned=true, selectedModelsUntouched=true, "
                    + "network=false";
        } finally {
            removeSandbox(sandbox);
        }
    }

    private static String syntheticModelSha(final byte[] bytes) throws Exception {
        final byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        final StringBuilder result = new StringBuilder(64);
        for (final byte b : digest) {
            result.append(Character.forDigit((b >>> 4) & 15, 16));
            result.append(Character.forDigit(b & 15, 16));
        }
        return result.toString();
    }

    private String checkSyntheticCrypto() throws GeneralSecurityException {
        final byte[] input = "synthetic backup only".getBytes(StandardCharsets.UTF_8);
        final char[] passphrase = "synthetic-only-qa-password".toCharArray();
        try {
            final byte[] encrypted = KnowledgeJournalCrypto.encrypt(input, passphrase);
            if (!Arrays.equals(input, KnowledgeJournalCrypto.decrypt(encrypted, passphrase))) {
                throw new GeneralSecurityException("Roundtrip mismatch");
            }
            encrypted[encrypted.length - 1] ^= 0x01;
            boolean tamperingRejected = false;
            try {
                KnowledgeJournalCrypto.decrypt(encrypted, passphrase);
            } catch (GeneralSecurityException expected) {
                tamperingRejected = true;
                // Expected authentication failure; real journals never opened.
            }
            if (!tamperingRejected) {
                throw new GeneralSecurityException("Tampering not rejected");
            }
            return "AES-GCM synthetic encrypted roundtrip and tamper rejection";
        } finally {
            Arrays.fill(passphrase, '\0');
            Arrays.fill(input, (byte) 0);
        }
    }

    private String checkSyntheticBackupWriter() throws IOException {
        final byte[] fixture = "synthetic encrypted data; not a real journal"
                .getBytes(StandardCharsets.UTF_8);
        final ByteArrayOutputStream saved = new ByteArrayOutputStream();
        KnowledgeJournalExportWriter.writeAndVerify(new KnowledgeJournalExportWriter.Destination() {
            @Override public OutputStream openWrite() { return saved; }
            @Override public InputStream openRead() {
                return new ByteArrayInputStream(saved.toByteArray());
            }
        }, fixture);
        if (!Arrays.equals(fixture, saved.toByteArray())) {
            throw new SyntheticMismatch("verdict=SYNTHETIC_BACKUP_WRITE_MISMATCH");
        }
        boolean refusedEmptyProvider = false;
        try {
            KnowledgeJournalExportWriter.writeAndVerify(
                    new KnowledgeJournalExportWriter.Destination() {
                        @Override public OutputStream openWrite() {
                            return new ByteArrayOutputStream();
                        }
                        @Override public InputStream openRead() {
                            return new ByteArrayInputStream(new byte[0]);
                        }
                    }, fixture);
        } catch (IOException expected) {
            refusedEmptyProvider = true;
        }
        if (!refusedEmptyProvider) {
            throw new SyntheticMismatch("verdict=EMPTY_BACKUP_PROVIDER_NOT_REJECTED");
        }
        return "synthetic stream closed/read-back verified, zero-byte provider rejected; "
                + "real SAF/document picker still requires manual device QA";
    }

    /** Exercise the mixed, authenticated migration ZIP with isolated app-private fixtures. */
    private String checkSyntheticMigrationPackage() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create migration QA sandbox");
        final char[] migrationPassword = "synthetic-migration-password".toCharArray();
        try {
            final File note = new File(sandbox, "test.md");
            final File trained = new File(sandbox, "trained.bin");
            final File privateVault = new File(sandbox, "private.dpksn");
            writeFixture(note, "# Synthetic migration note\nNo real user notes.\n");
            writeFixture(trained, "unique synthetic learned weights");
            writeFixture(privateVault, "synthetic opaque ciphertext bytes");
            final byte[] preferenceBytes = ("{\"format\":\"dpks-preferences-v1\","
                    + "\"groups\":{\"qa\":{\"test\":{\"type\":\"string\","
                    + "\"value\":\"synthetic-secret\"}}}}")
                    .getBytes(StandardCharsets.UTF_8);
            final List<KnowledgeMigrationPackage.Source> files = Arrays.asList(
                    new KnowledgeMigrationPackage.Source("notebook/test.md", note, "open"),
                    new KnowledgeMigrationPackage.Source("trained/trained.bin", trained,
                            "trained"),
                    new KnowledgeMigrationPackage.Source("nobackup/"
                            + "dpks-private-notes-v1.dpksn", privateVault, "opaque"));
            final ByteArrayOutputStream output = new ByteArrayOutputStream();
            KnowledgeMigrationPackage.write(output, files, preferenceBytes,
                    migrationPassword, null);
            ensureRunning();
            final KnowledgeMigrationPackage.Verified checked =
                    KnowledgeMigrationPackage.stageAndVerify(
                            new ByteArrayInputStream(output.toByteArray()),
                            new File(sandbox, "staged"), migrationPassword, null);
            if (checked.entries.size() != 4
                    || KnowledgeMigrationPackage.validPath("files/dpks-models-v1/x.gguf")) {
                throw new SyntheticMismatch("verdict=MIGRATION_FILE_SET_INVALID");
            }
            boolean noteRestored = false;
            boolean trainedRestored = false;
            boolean opaqueRestored = false;
            boolean settingsVerified = false;
            for (final KnowledgeMigrationPackage.Entry item : checked.entries) {
                final byte[] contents = readFixtureBytes(checked.stagedFile(item));
                if (item.path.equals("notebook/test.md")) {
                    noteRestored = Arrays.equals(contents, readFixtureBytes(note));
                } else if (item.path.equals("trained/trained.bin")) {
                    trainedRestored = Arrays.equals(contents, readFixtureBytes(trained));
                } else if ("opaque".equals(item.kind)) {
                    opaqueRestored = Arrays.equals(contents, readFixtureBytes(privateVault));
                } else if (KnowledgeMigrationPackage.PREFS.equals(item.path)) {
                    final byte[] clear = KnowledgeNotesCrypto.decrypt(contents,
                            migrationPassword);
                    try {
                        settingsVerified = KnowledgeMigrationPreferences.validate(clear)
                                .entries == 1;
                    } finally {
                        Arrays.fill(clear, (byte) 0);
                    }
                }
            }
            boolean wrongPasswordRejected = false;
            try {
                KnowledgeMigrationPackage.stageAndVerify(
                        new ByteArrayInputStream(output.toByteArray()),
                        new File(sandbox, "wrong-password"),
                        "synthetic-incorrect-password".toCharArray(), null);
            } catch (GeneralSecurityException expected) {
                wrongPasswordRejected = true;
            }
            if (!noteRestored || !trainedRestored || !opaqueRestored
                    || !settingsVerified || !wrongPasswordRejected) {
                throw new SyntheticMismatch("verdict=MIGRATION_ROUNDTRIP_FAILED");
            }
            return "mixedZip=true, trainedRestored=true, encryptedSettings=true, "
                    + "wrongPasswordRejected=true, downloadedExcluded=true; "
                    + "synthetic cache only; SAF restore requires device test";
        } finally {
            Arrays.fill(migrationPassword, '\0');
            removeSandbox(sandbox);
        }
    }

    private String checkSyntheticIndex() throws Exception {
        final File cache = context.getCacheDir();
        if (stress && cache.getUsableSpace() < MIN_STRESS_AVAILABLE_BYTES) {
            throw new SkippedCheck("need at least 128 MiB free cache");
        }
        final File sandbox = new File(cache, "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create QA sandbox");
        }
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) {
                throw new IOException("Could not create fixture vault");
            }
            final int total = stress ? STRESS_NOTES : 3;
            File reference = null;
            byte[] referenceHash = null;
            for (int i = 0; i < total; i++) {
                ensureRunning();
                final File dir = stress ? new File(vault, String.format(Locale.ROOT,
                        "group-%03d", i / 200)) : vault;
                if (!dir.isDirectory() && !dir.mkdir()) {
                    throw new IOException("Could not create fixture group");
                }
                final File note = new File(dir, String.format(Locale.ROOT, "qa-%05d.md", i));
                final StringBuilder body = new StringBuilder(FIXTURE_TEXT)
                        .append("Synthetic id ").append(i).append('\n');
                if (stress && i < 48) {
                    // Early, path-ordered distractors contain both words but
                    // not the adjacent phrase used by the four late labels.
                    body.append("Crimson is separated from the unrelated cedar token.\n");
                } else if (stress && i >= total - 4) {
                    body.append(i % 2 == 0
                            ? "Crimson cedar supports a wholly synthetic claim.\n"
                            : "Crimson cedar contradicts a wholly synthetic claim.\n");
                }
                writeFixture(note, body.toString());
                if (i == 0) {
                    reference = note;
                    referenceHash = sha256(note);
                }
                if (i % 512 == 0) {
                    notifyProgress("fixture generation", i, total);
                }
            }
            writeFixture(new File(vault, ".private.md"), "# ignored\n");
            writeFixture(new File(vault, "not-a-note.txt"), "# ignored\n");
            final KnowledgeVaultScanner.Snapshot scan = KnowledgeVaultScanner.scan(vault,
                    STRESS_NOTES + 10, this::isCancelled,
                    (count, dirs) -> notifyProgress("synthetic scan", count, total));
            if (scan.notes.size() != total || scan.truncated
                    || scan.unreadableDirectories != 0) {
                throw new IOException("Synthetic scanner results mismatch");
            }
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-index.sqlite"));
            // Samples are deliberately outside the indexing wall-clock interval.
            // PSS covers this entire app process; it is not the index's peak RAM.
            final long pssBeforeKiB = stress ? sampledProcessPssKiB() : -1L;
            final String thermalBefore = stress ? sampledThermalStatus() : "unavailable";
            final String powerSaveBefore = stress ? sampledPowerSaveMode() : "unavailable";
            final long cpuBeforeMillis = stress ? Process.getElapsedCpuTime() : -1L;
            final long indexStart = SystemClock.elapsedRealtime();
            final KnowledgeLocalIndex.SyncResult first = testIndex.synchronize(vault, scan,
                    this::isCancelled, (count, sum) -> notifyProgress("synthetic FTS", count, sum));
            final long indexMillis = SystemClock.elapsedRealtime() - indexStart;
            final long cpuAfterMillis = stress ? Process.getElapsedCpuTime() : -1L;
            final long pssAfterKiB = stress ? sampledProcessPssKiB() : -1L;
            final String thermalAfter = stress ? sampledThermalStatus() : "unavailable";
            final String powerSaveAfter = stress ? sampledPowerSaveMode() : "unavailable";
            ensureRunning();
            final String retrievalMetrics = stress
                    ? benchmarkSynthetic20kRetrieval(testIndex) : "";
            final List<KnowledgeLocalIndex.Hit> hits = testIndex.search("amber", 8);
            final KnowledgeLocalIndex.SearchPage firstPage = testIndex.searchPage("", 0, 60);
            final KnowledgeLocalIndex.SearchPage lastPage = testIndex.searchPage(
                    "amber", total + 120, 60);
            if (firstPage.total != total || firstPage.offset != 0
                    || firstPage.hits.size() != Math.min(total, 60)
                    || lastPage.total != total || lastPage.hits.isEmpty()
                    || lastPage.nextOffset != -1
                    || lastPage.offset != ((total - 1) / 60) * 60) {
                throw new SyntheticMismatch("verdict=BOUNDED_FTS_PAGING_MISMATCH");
            }
            if (total > 60) {
                final KnowledgeLocalIndex.SearchPage secondPage = testIndex.searchPage("", 60, 60);
                if (secondPage.total != total || secondPage.hits.size() != 60
                        || firstPage.hits.get(59).relativePath.equals(
                                secondPage.hits.get(0).relativePath)) {
                    throw new SyntheticMismatch("verdict=NONDETERMINISTIC_FTS_PAGING");
                }
            }
            final String pagingMetrics = stress ? benchmarkSynthetic20kPaging(testIndex) : "";
            final KnowledgeLocalIndex.IndexHealth readOnlyHealth = testIndex.healthReport();
            // This second connection is ONLY for a brand-new disposable QA DB.
            // The actual user index is never opened read/write by diagnostics.
            final KnowledgeLocalIndex.IndexHealth comparisonHealth =
                    testIndex.syntheticHealthOnReadWriteConnection();
            ensureRunning();
            final boolean ftsIntegrityOk = testIndex.syntheticFtsIntegrityCheck();
            final KnowledgeDeviceQaSqliteVerdict.Result verdict =
                    KnowledgeDeviceQaSqliteVerdict.assess(total, first.indexed, hits.size(),
                            readOnlyHealth.sources, readOnlyHealth.textRows,
                            readOnlyHealth.missingTextRows, readOnlyHealth.orphanTextRows,
                            readOnlyHealth.isStructurallyHealthy(),
                            "ok".equals(readOnlyHealth.quickCheck),
                            "ok".equals(comparisonHealth.quickCheck));
            final String counts = "syntheticNotes=" + total + ", indexed=" + first.indexed
                    + ", FTS hits=" + hits.size() + ", sources=" + readOnlyHealth.sources
                    + ", fts=" + readOnlyHealth.textRows
                    + ", missingFts=" + readOnlyHealth.missingTextRows
                    + ", orphanFts=" + readOnlyHealth.orphanTextRows
                    + ", structuralHealthy=" + readOnlyHealth.isStructurallyHealthy()
                    + ", baseTablesQuickCheck=" + readOnlyHealth.baseTablesQuickCheck
                    + ", ftsStorageQuickCheck=" + readOnlyHealth.ftsStorageQuickCheck
                    + ", sqliteVersion=" + safeVersion(readOnlyHealth.sqliteVersion)
                    + ", quickCheckReadOnly=" + quickStatus(readOnlyHealth.quickCheck)
                    + ", quickCheckNotesReadOnly="
                    + scopedQuickStatus(readOnlyHealth.notesQuickCheck)
                    + ", quickCheckFtsReadOnly="
                    + scopedQuickStatus(readOnlyHealth.ftsQuickCheck)
                    + ", quickCheckSyntheticReadWrite=" + quickStatus(comparisonHealth.quickCheck)
                    + ", quickCheckNotesReadWrite="
                    + scopedQuickStatus(comparisonHealth.notesQuickCheck)
                    + ", quickCheckFtsReadWrite="
                    + scopedQuickStatus(comparisonHealth.ftsQuickCheck)
                    + ", syntheticFtsIntegrity=" + (ftsIntegrityOk ? "ok" : "not-ok")
                    + ", paging=true, verdict=" + (ftsIntegrityOk
                            ? verdict.code : "FTS_INTEGRITY_CHECK_NOT_OK");
            if (!ftsIntegrityOk || !verdict.passed) {
                throw new SyntheticMismatch(counts);
            }
            if (verdict.readOnlyDiscrepancy) {
                report.add("WARN", "SQLITE-RO-CHECK", 0,
                        "synthetic FTS quick_check differs by connection mode; "
                                + "real index remains read-only and unmodified; "
                                + "manual/engine follow-up required");
            }
            if (!stress) {
                final KnowledgeLocalIndex.SyncResult second = testIndex.synchronize(vault,
                        scan, this::isCancelled);
                if (second.reused != total || second.indexed != 0) {
                    throw new SyntheticMismatch(counts + ", incrementalReused=" + second.reused
                            + ", incrementalIndexed=" + second.indexed
                            + ", verdict=INCREMENTAL_SYNC_MISMATCH");
                }
            }
            if (!Arrays.equals(referenceHash, sha256(reference))) {
                throw new SyntheticMismatch(counts + ", verdict=SOURCE_HASH_CHANGED");
            }
            final String resourceMetrics = stress
                    ? ", processCpuMillis=" + safeMetric(cpuBeforeMillis >= 0
                            && cpuAfterMillis >= cpuBeforeMillis
                            ? cpuAfterMillis - cpuBeforeMillis : -1L)
                            + ", processPssBeforeKiB=" + safeMetric(pssBeforeKiB)
                            + ", processPssAfterKiB=" + safeMetric(pssAfterKiB)
                            + ", thermalBefore=" + thermalBefore
                            + ", thermalAfter=" + thermalAfter
                            + ", powerSaveBefore=" + powerSaveBefore
                            + ", powerSaveAfter=" + powerSaveAfter
                            + ", processPssIsSampleNotPeak=true"
                    : "";
            return counts
                    + ", indexingMillis=" + indexMillis
                    + resourceMetrics
                    + retrievalMetrics
                    + pagingMetrics
                    + (stress ? ", 20k target exercised" : ", incremental reuse verified")
                    + "; synthetic source hash unchanged; all fixtures confined to app cache";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Labels are predetermined, synthetic and intentionally adversarial.
     * Measures Android FTS4 lookup, not learned relevance or semantic proof.
     */
    private String benchmarkSynthetic20kRetrieval(final KnowledgeLocalIndex testIndex)
            throws IOException {
        final String question = "Which crimson cedar?";
        final long[] microseconds = new long[21];
        for (int attempt = -2; attempt < microseconds.length; attempt++) {
            ensureRunning();
            final long started = SystemClock.elapsedRealtimeNanos();
            final List<KnowledgeLocalIndex.Hit> ranked = testIndex.evidenceSearch(question, 6);
            final long elapsed = SystemClock.elapsedRealtimeNanos() - started;
            if (ranked.size() != 6) {
                throw new SyntheticMismatch("verdict=STRESS_RETRIEVAL_RESULT_COUNT");
            }
            for (int label = 0; label < 4; label++) {
                final int i = STRESS_NOTES - 4 + label;
                final String expected = String.format(Locale.ROOT,
                        "group-%03d/qa-%05d.md", i / 200, i);
                if (!expected.equals(ranked.get(label).relativePath)) {
                    throw new SyntheticMismatch("verdict=STRESS_PHRASE_RECALL_OR_ORDER");
                }
            }
            if (attempt >= 0) {
                microseconds[attempt] = Math.max(0, elapsed / 1_000L);
            }
        }
        Arrays.sort(microseconds);
        return ", phraseRecallAt6=4/4, phrasePrecisionAt6=4/6"
                + ", retrievalTrials=21, retrievalP50us=" + microseconds[10]
                + ", retrievalP95us=" + microseconds[19]
                + ", fixture=adversarial-two-token-only, noSemanticTruthClaim=true";
    }

    /** Two warmups and 21 measured first/last page pairs for the full 20k
     * synthetic catalogue. Counts, offsets and boundary paths are checked on
     * every call, so a fast but incorrect result cannot pass this benchmark.
     */
    private String benchmarkSynthetic20kPaging(final KnowledgeLocalIndex testIndex)
            throws IOException {
        final int pageSize = 60;
        final int lastOffset = ((STRESS_NOTES - 1) / pageSize) * pageSize;
        final long[][] microseconds = new long[2][21];
        for (int attempt = -2; attempt < microseconds[0].length; attempt++) {
            ensureRunning();
            final long firstStart = SystemClock.elapsedRealtimeNanos();
            final KnowledgeLocalIndex.SearchPage first = testIndex.searchPage("", 0, pageSize);
            final long firstElapsed = SystemClock.elapsedRealtimeNanos() - firstStart;
            if (first.total != STRESS_NOTES || first.offset != 0
                    || first.nextOffset != pageSize || first.hits.size() != pageSize
                    || !synthetic20kPath(0).equals(first.hits.get(0).relativePath)
                    || !synthetic20kPath(pageSize - 1).equals(
                            first.hits.get(pageSize - 1).relativePath)) {
                throw new SyntheticMismatch("verdict=STRESS_PAGING_FIRST_MISMATCH");
            }
            ensureRunning();
            final long lastStart = SystemClock.elapsedRealtimeNanos();
            final KnowledgeLocalIndex.SearchPage last = testIndex.searchPage(
                    "", STRESS_NOTES + pageSize, pageSize);
            final long lastElapsed = SystemClock.elapsedRealtimeNanos() - lastStart;
            if (last.total != STRESS_NOTES || last.offset != lastOffset
                    || last.nextOffset != -1 || last.hits.size() != STRESS_NOTES - lastOffset
                    || !synthetic20kPath(lastOffset).equals(last.hits.get(0).relativePath)
                    || !synthetic20kPath(STRESS_NOTES - 1).equals(
                            last.hits.get(last.hits.size() - 1).relativePath)) {
                throw new SyntheticMismatch("verdict=STRESS_PAGING_LAST_MISMATCH");
            }
            if (attempt >= 0) {
                microseconds[0][attempt] = Math.max(0, firstElapsed / 1_000L);
                microseconds[1][attempt] = Math.max(0, lastElapsed / 1_000L);
            }
        }
        Arrays.sort(microseconds[0]);
        Arrays.sort(microseconds[1]);
        return ", pagingTrials=21, pagingPageSize=60"
                + ", pagingFirstP50us=" + microseconds[0][10]
                + ", pagingFirstP95us=" + microseconds[0][19]
                + ", pagingLastP50us=" + microseconds[1][10]
                + ", pagingLastP95us=" + microseconds[1][19]
                + ", pagingBoundaryPathsVerified=true";
    }

    private static String synthetic20kPath(final int index) {
        return String.format(Locale.ROOT, "group-%03d/qa-%05d.md", index / 200, index);
    }

    /** Size limits and transaction rollback using disposable synthetic files only. */
    private String checkSyntheticLargeFiles() throws Exception {
        if (context.getCacheDir().getUsableSpace() < MIN_STRESS_AVAILABLE_BYTES) {
            throw new SkippedCheck("need at least 128 MiB free cache");
        }
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create large-file QA sandbox");
        }
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) throw new IOException("Could not create fixture vault");
            final File control = new File(vault, "a-control.md");
            final File below = new File(vault, "b-below.md");
            final File exact = new File(vault, "c-exact.md");
            final File above = new File(vault, "d-above.md");
            final File[] files = {control, below, exact, above};
            final int cap = KnowledgeLocalIndex.MAX_INDEX_BYTES_PER_NOTE;
            writeFixture(control, "oldcontrol");
            writeLargeFixture(below, cap - 1, "tailbelow");
            writeLargeFixture(exact, cap, "tailexact");
            writeLargeFixture(above, cap + 1, "tailabove");
            final byte[][] hashes = new byte[files.length][];
            for (int i = 0; i < files.length; i++) hashes[i] = sha256(files[i]);

            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-index.sqlite"));
            final KnowledgeVaultScanner.Snapshot firstScan = KnowledgeVaultScanner.scan(
                    vault, 10, this::isCancelled);
            final KnowledgeLocalIndex.SyncResult first = index.synchronize(
                    vault, firstScan, this::isCancelled);
            final KnowledgeLocalIndex.IndexHealth initial = index.healthReport();
            if (first.indexed != 4 || first.oversized != 1
                    || initial.scannedBodyRows != 3 || initial.scannedFilenameOnlyRows != 1
                    || initial.scannedMissingFts != 0
                    || index.search("tailbelow", 8).size() != 1
                    || index.search("tailexact", 8).size() != 1
                    || !index.search("tailabove", 8).isEmpty()) {
                throw new SyntheticMismatch("verdict=LARGE_BOUNDARY_COVERAGE_MISMATCH");
            }
            ensureRunning();
            final byte[] exactBytes = readFixtureBytes(exact);
            if (exactBytes.length != cap || !index.matchesIndexedEvidenceSource(
                    "c-exact.md", exact.lastModified(), exact.length(), exactBytes)) {
                throw new SyntheticMismatch("verdict=EXACT_LIMIT_SOURCE_SEAL_MISMATCH");
            }
            final String exactText = new String(exactBytes, StandardCharsets.UTF_8);
            final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                    KnowledgeEmbeddingChunks.fromNote(exactText);
            if (chunks.size() != KnowledgeEmbeddingChunks.MAX_CHUNKS_PER_NOTE
                    || !KnowledgeEmbeddingChunks.coverageTruncated(exactText, chunks)
                    || chunks.get(chunks.size() - 1).end() >= exactText.length()) {
                throw new SyntheticMismatch("verdict=LARGE_CHUNK_CAP_MISMATCH");
            }
            final KnowledgeLocalIndex.SyncResult reused = index.synchronize(
                    vault, KnowledgeVaultScanner.scan(vault, 10, this::isCancelled),
                    this::isCancelled);
            if (reused.indexed != 0 || reused.reused != 4 || reused.oversized != 1) {
                throw new SyntheticMismatch("verdict=LARGE_INCREMENTAL_COVERAGE_MISMATCH");
            }
            for (int i = 0; i < files.length; i++) {
                if (!Arrays.equals(hashes[i], sha256(files[i]))) {
                    throw new SyntheticMismatch("verdict=LARGE_SOURCE_CHANGED");
                }
            }

            // Intentional edits to disposable fixtures, not a side effect of sync.
            // Different sizes guarantee the first two sorted rows require reindex.
            writeFixture(control, "newcontrol revised");
            writeLargeFixture(below, cap - 2, "tailrevised");
            hashes[0] = sha256(control);
            hashes[1] = sha256(below);
            final KnowledgeVaultScanner.Snapshot changed = KnowledgeVaultScanner.scan(
                    vault, 10, this::isCancelled);
            final int[] checks = {0};
            boolean interrupted = false;
            try {
                index.synchronize(vault, changed, () -> isCancelled() || ++checks[0] >= 8);
            } catch (InterruptedIOException expected) {
                ensureRunning(); // External cancellation must still stop the QA.
                interrupted = true;
            }
            if (!interrupted || checks[0] != 8
                    || index.search("oldcontrol", 8).size() != 1
                    || !index.search("newcontrol", 8).isEmpty()
                    || index.search("tailbelow", 8).size() != 1
                    || !index.search("tailrevised", 8).isEmpty()
                    || index.matchesIndexedEvidenceSource("a-control.md",
                            control.lastModified(), control.length(), readFixtureBytes(control))) {
                throw new SyntheticMismatch("verdict=LARGE_CANCEL_ROLLBACK_MISMATCH");
            }
            final KnowledgeLocalIndex.SyncResult recovered = index.synchronize(
                    vault, changed, this::isCancelled);
            final KnowledgeLocalIndex.IndexHealth finalHealth = index.healthReport();
            if (recovered.indexed != 2 || recovered.reused != 2 || recovered.oversized != 1
                    || finalHealth.scannedBodyRows != 3 || finalHealth.scannedFilenameOnlyRows != 1
                    || finalHealth.scannedMissingFts != 0
                    || !index.search("oldcontrol", 8).isEmpty()
                    || index.search("newcontrol", 8).size() != 1
                    || index.search("tailrevised", 8).size() != 1) {
                throw new SyntheticMismatch("verdict=LARGE_RECOVERY_MISMATCH");
            }
            for (int i = 0; i < files.length; i++) {
                if (!Arrays.equals(hashes[i], sha256(files[i]))) {
                    throw new SyntheticMismatch("verdict=LARGE_SOURCE_CHANGED");
                }
            }
            return "syntheticFiles=4, byteCap=" + cap
                    + ", boundaryCases=3, indexedBodies=3, filenameOnly=1"
                    + ", exactLimitSeal=true, chunkCap=" + chunks.size()
                    + ", truncated=true, incrementalReuse=4, cancelledRead=true"
                    + ", rollback=true, recovered=true, sourceHashesUnchanged=true";
        } finally {
            removeSandbox(sandbox);
        }
    }

    private static void writeLargeFixture(final File file, final int size, final String marker)
            throws IOException {
        final byte[] tail = ("\n" + marker + "\n").getBytes(StandardCharsets.UTF_8);
        final byte[] block = new byte[8192];
        final byte[] line = "synthetic padding line\n".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < block.length; i++) block[i] = line[i % line.length];
        int remaining = size - tail.length;
        try (FileOutputStream out = new FileOutputStream(file)) {
            while (remaining > 0) {
                final int count = Math.min(remaining, block.length);
                out.write(block, 0, count);
                remaining -= count;
            }
            out.write(tail);
        }
    }

    /** Synthetic rename, complete/partial scan and cancellation regression. */
    private String checkSyntheticReconciliation() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create reconciliation sandbox");
        }
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) {
                throw new IOException("Could not create reconciliation fixture vault");
            }
            final File alpha = new File(vault, "alpha.md");
            final File oldName = new File(vault, "beta.md");
            final File newName = new File(vault, "gamma.md");
            final String alphaText = "# Alpha\nSynthetic amber source points to [[beta]].\n";
            final String betaText = "# Beta\nSynthetic violet source.\n";
            writeFixture(alpha, alphaText);
            writeFixture(oldName, betaText);
            final byte[] unchangedHash = sha256(alpha);
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-reconciliation.sqlite"));
            final KnowledgeVaultScanner.Snapshot firstScan = KnowledgeVaultScanner.scan(
                    vault, 10, this::isCancelled);
            // Simulate a populated v3 index. The v4 upgrade must preserve its
            // FTS row, verify source text, and backfill the missing byte seal.
            final File legacyDb = new File(sandbox, "qa-v3-migration.sqlite");
            try (SQLiteDatabase legacy = SQLiteDatabase.openOrCreateDatabase(legacyDb, null)) {
                legacy.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + "path TEXT NOT NULL UNIQUE, modified INTEGER NOT NULL, "
                        + "size INTEGER NOT NULL, title TEXT NOT NULL, "
                        + "oversized INTEGER NOT NULL, generation TEXT NOT NULL)");
                legacy.execSQL("CREATE VIRTUAL TABLE documents_fts "
                        + "USING fts4(path, title, body, tokenize=unicode61)");
                legacy.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
                legacy.execSQL("INSERT INTO notes(id,path,modified,size,title,oversized,generation) "
                                + "VALUES(1,?,?,?,?,0,'old-generation')",
                        new Object[]{"alpha.md", alpha.lastModified(), alpha.length(), "Alpha"});
                legacy.execSQL("INSERT INTO documents_fts(docid,path,title,body) VALUES(1,?,?,?)",
                        new Object[]{"alpha.md", "Alpha", alphaText});
                legacy.execSQL("INSERT INTO meta(key,value) VALUES('root',?)",
                        new Object[]{vault.getCanonicalPath()});
                legacy.execSQL("INSERT INTO meta(key,value) VALUES('last_scan_generation',"
                        + "'old-generation')");
                legacy.execSQL("PRAGMA user_version=3");
            }
            final KnowledgeLocalIndex migratedIndex = new KnowledgeLocalIndex(legacyDb);
            final KnowledgeLocalIndex.SyncResult migrated = migratedIndex.synchronize(
                    vault, firstScan, this::isCancelled);
            if (migrated.reused != 1 || migrated.indexed != 1
                    || !migratedIndex.matchesIndexedEvidenceSource("alpha.md", alpha.lastModified(),
                            alpha.length(), alphaText.getBytes(StandardCharsets.UTF_8))) {
                throw new SyntheticMismatch("verdict=V3_SOURCE_SEAL_MIGRATION_MISMATCH");
            }
            final KnowledgeLocalIndex.SyncResult first = testIndex.synchronize(
                    vault, firstScan, this::isCancelled);
            if (first.indexed != 2 || first.removed != 0
                    || testIndex.possibleBacklinks("beta.md", 10).size() != 1) {
                throw new SyntheticMismatch("verdict=INITIAL_RECONCILIATION_MISMATCH");
            }
            if (!testIndex.matchesIndexedEvidenceText("alpha.md", alpha.lastModified(),
                    alpha.length(), alphaText)
                    || testIndex.matchesIndexedEvidenceText("alpha.md", alpha.lastModified(),
                            alpha.length(), alphaText.replace("amber", "amper"))) {
                throw new SyntheticMismatch("verdict=INDEXED_SOURCE_HASH_MISMATCH");
            }
            final byte[] indexedAlpha = alphaText.getBytes(StandardCharsets.UTF_8);
            final byte[] rewrittenAlpha = alphaText.replace("amber", "amper")
                    .getBytes(StandardCharsets.UTF_8);
            if (!testIndex.matchesIndexedEvidenceSource("alpha.md", alpha.lastModified(),
                    alpha.length(), indexedAlpha)
                    || testIndex.matchesIndexedEvidenceSource("alpha.md", alpha.lastModified(),
                            alpha.length(), rewrittenAlpha)) {
                throw new SyntheticMismatch("verdict=RAW_SOURCE_SEAL_MISMATCH");
            }
            final List<KnowledgeLocalIndex.Hit> rankedEvidence =
                    testIndex.evidenceSearch("synthetic violet", 10);
            if (rankedEvidence.size() != 2
                    || !"beta.md".equals(rankedEvidence.get(0).relativePath)) {
                throw new SyntheticMismatch("verdict=ALL_TERM_RANKING_MISMATCH");
            }
            if (!oldName.renameTo(newName)) {
                throw new IOException("Synthetic rename failed");
            }
            final KnowledgeVaultScanner.Snapshot renamedScan = KnowledgeVaultScanner.scan(
                    vault, 10, this::isCancelled);
            final KnowledgeLocalIndex.SyncResult renamed = testIndex.synchronize(
                    vault, renamedScan, this::isCancelled);
            boolean foundAlpha = false;
            boolean foundGamma = false;
            boolean foundObsoleteBeta = false;
            for (final KnowledgeLocalIndex.Hit hit : testIndex.search("", 10)) {
                foundAlpha |= "alpha.md".equals(hit.relativePath);
                foundGamma |= "gamma.md".equals(hit.relativePath);
                foundObsoleteBeta |= "beta.md".equals(hit.relativePath);
            }
            if (renamed.indexed != 1 || renamed.reused != 1 || renamed.removed != 1
                    || renamed.unverified != 0 || renamed.keptMissingEntries
                    || !foundAlpha || !foundGamma || foundObsoleteBeta
                    || !testIndex.search("violet", 10).get(0).relativePath.equals("gamma.md")
                    || testIndex.possibleBacklinks("gamma.md", 10).size() != 0) {
                throw new SyntheticMismatch("verdict=FULL_SCAN_RENAME_MISMATCH");
            }
            final KnowledgeVaultScanner.Snapshot partialScan = KnowledgeVaultScanner.scan(
                    vault, 1, this::isCancelled);
            final KnowledgeLocalIndex.SyncResult partial = testIndex.synchronize(
                    vault, partialScan, this::isCancelled);
            int unverifiedHits = 0;
            final List<KnowledgeLocalIndex.Hit> partialHits = testIndex.search("", 10);
            for (final KnowledgeLocalIndex.Hit hit : partialHits) {
                if (!hit.confirmedInLastScan) {
                    unverifiedHits++;
                }
            }
            if (!partial.keptMissingEntries || partial.removed != 0
                    || partial.unverified != 1 || unverifiedHits != 1
                    || partialHits.size() != 2 || !partialHits.get(0).confirmedInLastScan
                    || testIndex.evidenceSearch("synthetic", 10).size() != 1) {
                throw new SyntheticMismatch("verdict=PARTIAL_SCAN_MISMATCH");
            }
            if (testIndex.matchesIndexedEvidenceText("gamma.md", newName.lastModified(),
                    newName.length(), betaText)
                    || testIndex.matchesIndexedEvidenceSource("gamma.md", newName.lastModified(),
                            newName.length(), betaText.getBytes(StandardCharsets.UTF_8))) {
                throw new SyntheticMismatch("verdict=UNVERIFIED_INDEXED_TEXT_ACCEPTED");
            }
            final List<KnowledgeLocalIndex.Hit> partialEvidence =
                    testIndex.evidenceSearch("amber violet synthetic", 10);
            // Catch a formerly silent FTS4 multi-term OR zero-hit failure.
            if (partialEvidence.size() != 1
                    || !"alpha.md".equals(partialEvidence.get(0).relativePath)) {
                throw new SyntheticMismatch("verdict=PARTIAL_OR_EVIDENCE_MISMATCH");
            }
            for (final KnowledgeLocalIndex.Hit evidence : partialEvidence) {
                if (!evidence.confirmedInLastScan) {
                    throw new SyntheticMismatch("verdict=UNVERIFIED_EVIDENCE");
                }
            }
            final KnowledgeLocalIndex.SyncResult restored = testIndex.synchronize(
                    vault, renamedScan, this::isCancelled);
            if (restored.reused != 2 || restored.unverified != 0) {
                throw new SyntheticMismatch("verdict=FULL_RESCAN_MISMATCH");
            }
            if (testIndex.evidenceSearch("amber violet synthetic", 10).size() != 2) {
                throw new SyntheticMismatch("verdict=RESTORED_OR_EVIDENCE_MISMATCH");
            }
            boolean cancelled = false;
            try {
                testIndex.synchronize(vault, renamedScan, () -> true);
            } catch (InterruptedIOException expected) {
                cancelled = true;
            }
            if (!cancelled || testIndex.search("", 10).size() != 2
                    || !testIndex.search("", 10).get(0).confirmedInLastScan
                    || !Arrays.equals(unchangedHash, sha256(alpha))) {
                throw new SyntheticMismatch("verdict=CANCELLATION_ROLLBACK_MISMATCH");
            }
            return "renamed=1, derivedOldRemoved=1, partialUnverified=1, "
                    + "partialRemoved=0, evidenceExcluded=true, "
                    + "v3Migration=true, rawSourceSeal=true, cancelRollback=true, "
                    + "sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Adversarial path ordering with opposite artificial statements, no LLM. */
    private String checkSyntheticPhraseRetrieval() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create lexical sandbox");
        }
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) {
                throw new IOException("Could not create lexical fixture vault");
            }
            final File reference = new File(vault, "a-00.md");
            for (int i = 0; i < 30; i++) {
                writeFixture(new File(vault, String.format(Locale.ROOT, "a-%02d.md", i)),
                        "# Decoy\nAmber synthetic-distance violet.\n");
                writeFixture(new File(vault, String.format(Locale.ROOT, "r-%02d.md", i)),
                        "# Ложное совпадение\nПамять synthetic-distance синтез.\n");
            }
            final byte[] unchanged = sha256(reference);
            writeFixture(new File(vault, "z-support.md"),
                    "# Evidence\nAmber violet supports an artificial statement.\n");
            writeFixture(new File(vault, "z-refute.md"),
                    "# Evidence\nAmber violet refutes an artificial statement.\n");
            writeFixture(new File(vault, "z-r-support.md"),
                    "# Доказательство\nПамять синтез поддерживает вымышленное утверждение.\n");
            writeFixture(new File(vault, "z-r-refute.md"),
                    "# Доказательство\nПамять синтез опровергает вымышленное утверждение.\n");
            // These titles contain both query prefixes but no adjacent phrase.
            // They should win only *within* the later all-term pass, after
            // both true phrase hits, despite their late alphabetical paths.
            writeFixture(new File(vault, "z-title-en.md"),
                    "# Violet related to amber\nAmber synthetic-distance violet.\n");
            writeFixture(new File(vault, "z-title-ru.md"),
                    "# Синтез и память\nПамять synthetic-distance синтез.\n");
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-phrase.sqlite"));
            testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 80,
                    this::isCancelled), this::isCancelled);
            final List<KnowledgeLocalIndex.Hit> ranked =
                    testIndex.evidenceSearch("Which amber violet?", 6);
            final List<KnowledgeLocalIndex.Hit> naturalEnglish =
                    testIndex.evidenceSearch("Tell me about amber violet", 6);
            final List<KnowledgeLocalIndex.Hit> naturalRussian =
                    testIndex.evidenceSearch("Расскажи, что известно про память синтез?", 6);
            if (ranked.size() != 6 || !"z-refute.md".equals(ranked.get(0).relativePath)
                    || !"z-support.md".equals(ranked.get(1).relativePath)
                    || !"z-title-en.md".equals(ranked.get(2).relativePath)
                    || naturalEnglish.size() != 6
                    || !"z-refute.md".equals(naturalEnglish.get(0).relativePath)
                    || !"z-support.md".equals(naturalEnglish.get(1).relativePath)
                    || !"z-title-en.md".equals(naturalEnglish.get(2).relativePath)
                    || naturalRussian.size() != 6
                    || !"z-r-refute.md".equals(naturalRussian.get(0).relativePath)
                    || !"z-r-support.md".equals(naturalRussian.get(1).relativePath)
                    || !"z-title-ru.md".equals(naturalRussian.get(2).relativePath)
                    || !Arrays.equals(unchanged, sha256(reference))) {
                throw new SyntheticMismatch("verdict=PHRASE_OR_TITLE_PRIORITY_OR_CONFLICT_LOSS");
            }
            return "syntheticNotes=66, exactPhraseTop2=true, enRuQuestionFraming=true, "
                    + "titlePriorityWithinAllPass=true, "
                    + "opposingSourcesPreserved=true, noSemanticProof=true, "
                    + "sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Confirm that a long note's approved excerpt follows the phrase-ranked
     * evidence, not an unrelated first token. All text is artificial, in RAM.
     */
    private String checkSyntheticExcerptSelection() {
        final String padding = new String(new char[1400]).replace('\0', 'x');
        final String english = "Amber appears alone at the beginning.\n" + padding
                + "\nAMBER, violet supports an artificial example.";
        final String russian = "Память упомянута отдельно.\n" + padding
                + "\nПАМЯТЬЮ — синтезом объясняется вымышленный пример.";
        final String multiTerm = "Amber appears alone near the beginning.\n" + padding
                + "\nViolet cobalt willow citrine form a later artificial cluster.";
        final String enExcerpt = KnowledgeLlmEvidence.excerpt(
                english, "Tell me about amber violet");
        final String ruExcerpt = KnowledgeLlmEvidence.excerpt(
                russian, "Расскажи, что известно про память синтез?");
        final String multiExcerpt = KnowledgeLlmEvidence.excerpt(
                multiTerm, "amber violet cobalt willow citrine");
        final String deceptiveGap = "Amber"
                + new String(new char[1100]).replace('\0', '-') + "violet is too far.\n"
                + padding + "\nAMBER, violet are close together.";
        final String boundedExcerpt = KnowledgeLlmEvidence.excerpt(deceptiveGap, "amber violet");
        final KnowledgeLlmEvidence.TermCoverage missing = KnowledgeLlmEvidence.termCoverage(
                "amber violet cobalt", Arrays.asList(
                        new KnowledgeLlmEvidence.Item("amber.md", "Chamber is unrelated."),
                        new KnowledgeLlmEvidence.Item("violet.md", "VIOLET and cobalt are here.")));
        final List<Integer> diverse = KnowledgeLlmEvidence.selectLexicalIndices(
                "amber violet cobalt", Arrays.asList(
                        new KnowledgeLlmEvidence.Item("first.md", "Amber is supported."),
                        new KnowledgeLlmEvidence.Item("opposite.md", "Amber is not supported."),
                        new KnowledgeLlmEvidence.Item("repeat.md", "Amber again."),
                        new KnowledgeLlmEvidence.Item("complement.md", "Violet cobalt here.")), 3);
        if (!enExcerpt.contains("AMBER, violet supports")
                || enExcerpt.contains("Amber appears alone")
                || !ruExcerpt.contains("ПАМЯТЬЮ — синтезом объясняется")
                || ruExcerpt.contains("Память упомянута отдельно")
                || !multiExcerpt.contains("Violet cobalt willow citrine")
                || multiExcerpt.contains("Amber appears alone")
                || !boundedExcerpt.contains("AMBER, violet are close together")
                || boundedExcerpt.contains("violet is too far")
                || missing.total != 3 || missing.matched != 2 || !missing.isIncomplete()
                || !diverse.equals(Arrays.asList(0, 1, 3))
                || enExcerpt.length() > KnowledgeLlmEvidence.MAX_EXCERPT_CHARS + 4
                || ruExcerpt.length() > KnowledgeLlmEvidence.MAX_EXCERPT_CHARS + 4
                || multiExcerpt.length() > KnowledgeLlmEvidence.MAX_EXCERPT_CHARS + 4
                || boundedExcerpt.length() > KnowledgeLlmEvidence.MAX_EXCERPT_CHARS + 4) {
            throw new SyntheticMismatch("verdict=EXCERPT_PHRASE_PRIORITY_LOST");
        }
        return "syntheticQuestions=4, enRuPhraseAligned=true, "
                + "multiTermCoverageAligned=true, bounded=true, "
                + "longPunctuationGapRejected=true, lexicalCoverageWarning=true, "
                + "rankedTopTwoPreserved=true, complementarySourceSelected=true, "
                + "sourceReadOnly=true, noProviderCall=true; in-memory text only";
    }

    /** Test provider completion policy without any real model or network. */
    private String checkSyntheticLlmCompletion() throws Exception {
        final String answer = "A fully synthetic response [1].";
        if (!answer.equals(KnowledgeLlmClient.validatedAnswer(answer, "stop"))
                || !answer.equals(KnowledgeLlmClient.validatedAnswer(answer, ""))) {
            throw new SyntheticMismatch("verdict=COMPLETE_ANSWER_REJECTED");
        }
        int refused = 0;
        for (final String reason : Arrays.asList("length", "content_filter",
                "tool_calls", "function_call", "aborted")) {
            try {
                KnowledgeLlmClient.validatedAnswer(answer, reason);
            } catch (KnowledgeLlmClient.IncompleteResponseException expected) {
                refused++;
            }
        }
        final char[] oversized = new char[12_001];
        Arrays.fill(oversized, 'x');
        try {
            KnowledgeLlmClient.validatedAnswer(new String(oversized), "stop");
        } catch (KnowledgeLlmClient.IncompleteResponseException expected) {
            refused++;
        }
        if (refused != 6) {
            throw new SyntheticMismatch("verdict=INCOMPLETE_RESPONSE_PRESENTED");
        }
        return "syntheticCases=8, explicitIncompleteRefused=5, oversizedRefused=true, "
                + "completeAccepted=true; no network or user data";
    }

    /** Pure, count-only quote attribution fixture; no network or user vault. */
    private String checkSyntheticLocalCitations() {
        final List<KnowledgeLlmEvidence.Item> sources = Arrays.asList(
                new KnowledgeLlmEvidence.Item("synthetic-one.md", "Amber violet is true."),
                new KnowledgeLlmEvidence.Item("synthetic-two.md", "Amber violet is false."));
        final KnowledgeLlmCitationAudit.Review correct = KnowledgeLlmCitationAudit.inspect(
                "«Amber violet is true.» [1], «Amber violet is false.» [2]", sources);
        final KnowledgeLlmCitationAudit.Review laundered = KnowledgeLlmCitationAudit.inspect(
                "«Amber violet is true.» [2]. A different sentence cites [1].", sources);
        final KnowledgeLlmCitationAudit.Review mixed = KnowledgeLlmCitationAudit.inspect(
                "«Amber violet is true.» [1][2]", sources);
        final KnowledgeLlmCitationAudit.Review unicodeFake = KnowledgeLlmCitationAudit.inspect(
                "«Amber violet is true.» [１][١][𝟙]", sources);
        final KnowledgeLlmCitationAudit.Review contrastiveQuote =
                KnowledgeLlmCitationAudit.inspect(
                        "«Amber violet is true.», однако a different invented claim [1].",
                        sources);
        if (correct.unverifiedQuotes != 0 || correct.mismatchedQuoteCitations != 0
                || laundered.unverifiedQuotes != 1 || laundered.mismatchedQuoteCitations != 1
                || mixed.unverifiedQuotes != 0 || mixed.mismatchedQuoteCitations != 1
                || unicodeFake.referenceCount != 0 || unicodeFake.invalidReferences != 3
                || unicodeFake.unverifiedQuotes != 1
                || contrastiveQuote.unverifiedQuotes != 1) {
            throw new SyntheticMismatch("verdict=LOCAL_CITATION_ATTRIBUTION_MISMATCH");
        }
        return "syntheticSources=2, localQuotesVerified=true, "
                + "distantCitationLaunderingRejected=true, mixedSourcesFlagged=true, "
                + "unicodeDigitSpoofRejected=true, quoteContrastLaunderingRejected=true; "
                + "no model request or selected vault access";
    }

    /** Code samples cannot masquerade as cited claims; content is synthetic. */
    private String checkSyntheticCitationCoverage() {
        final List<KnowledgeLlmEvidence.Item> sources = Arrays.asList(
                new KnowledgeLlmEvidence.Item("synthetic-one.md", "Amber violet is true."),
                new KnowledgeLlmEvidence.Item("synthetic-two.md", "Amber violet is false."));
        final KnowledgeLlmCitationAudit.Review covered = KnowledgeLlmCitationAudit.inspect(
                "Amber violet is true [1]. Amber violet is false [2].", sources);
        final KnowledgeLlmCitationAudit.Review uncited = KnowledgeLlmCitationAudit.inspect(
                "Amber violet is true [1]. Another unsupported synthetic claim is asserted.",
                sources);
        final KnowledgeLlmCitationAudit.Review spoofed = KnowledgeLlmCitationAudit.inspect(
                "```\nAmber violet is true [1].\n```\n"
                        + "Another unsupported synthetic claim is asserted.", sources);
        final KnowledgeLlmCitationAudit.Review htmlHidden = KnowledgeLlmCitationAudit.inspect(
                "The first unsupported synthetic claim is asserted.\n"
                        + "<span title=\"[1] «False quote»\">visible text</span>\n"
                        + "<script>[2] «Fake quote»</script>\n"
                        + "The final unsupported synthetic claim is asserted.", sources);
        final KnowledgeLlmCitationAudit.Review htmlVisible = KnowledgeLlmCitationAudit.inspect(
                "<span data-source='[2]'>Amber violet is true [1].</span>", sources);
        final KnowledgeLlmCitationAudit.Review wrappedReference =
                KnowledgeLlmCitationAudit.inspect(
                        "An invented claim uses [1] \n  [bibliography] as a link.", sources);
        final KnowledgeLlmCitationAudit.Review escapedBacktick =
                KnowledgeLlmCitationAudit.inspect(
                        "Amber violet is true \\`[1] on screen [1].", sources);
        final KnowledgeLlmCitationAudit.Review actualCode =
                KnowledgeLlmCitationAudit.inspect(
                        "Amber violet is true `[2] \\` [2]` then [1].", sources);
        final KnowledgeLlmCitationAudit.Review contrasting =
                KnowledgeLlmCitationAudit.inspect(
                        "Amber violet is true [1], но an invented unrelated conclusion is certain.",
                        sources);
        final KnowledgeLlmCitationAudit.Review simpleComma =
                KnowledgeLlmCitationAudit.inspect(
                        "Amber violet is true [1], and the example merely continues.", sources);
        if (covered.uncitedProseSpans != 0 || uncited.uncitedProseSpans != 1
                || !uncited.hasValidReferences() || spoofed.hasValidReferences()
                || spoofed.referenceCount != 0 || spoofed.uncitedProseSpans != 1
                || htmlHidden.referenceCount != 0 || htmlHidden.invalidReferences != 0
                || htmlHidden.quotedPassages != 0 || htmlHidden.uncitedProseSpans != 2
                || htmlVisible.referenceCount != 1 || htmlVisible.invalidReferences != 0
                || htmlVisible.uncitedProseSpans != 0
                || wrappedReference.referenceCount != 0 || wrappedReference.invalidReferences != 0
                || escapedBacktick.referenceCount != 2 || actualCode.referenceCount != 1
                || contrasting.uncitedProseSpans != 1 || simpleComma.uncitedProseSpans != 0) {
            throw new SyntheticMismatch("verdict=UNCITED_CLAIM_OR_CODE_REFERENCE_LAUNDERING");
        }
        return "syntheticSources=2, mixedCitationCoverageFlagged=true, "
                + "codeFenceCitationsExcluded=true, htmlNonProseExcluded=true, "
                + "htmlVisibleTextPreserved=true, heuristicNotSemanticProof=true; "
                + "softWrappedReferenceExcluded=true, escapedBacktickHandled=true, "
                + "contrastiveClauseIsolation=true, ordinaryCommaPreserved=true, "
                + "no network or selected vault access";
    }

    /** A numbered reference is not enough: inspect local lexical anchors and
     * explicit opposing synthetic source labels, without calling a model. */
    private String checkSyntheticClaimAnchors() {
        final List<KnowledgeLlmEvidence.Item> sources = Arrays.asList(
                new KnowledgeLlmEvidence.Item("one.md", "Amber violet is true."),
                new KnowledgeLlmEvidence.Item("two.md", "Amber violet is false."));
        final KnowledgeLlmCitationAudit.Review correct = KnowledgeLlmCitationAudit.inspect(
                "Amber violet is true [1]. Amber violet is false [2].", sources);
        final KnowledgeLlmCitationAudit.Review wrong = KnowledgeLlmCitationAudit.inspect(
                "Amber violet is true [2]. A fabricated unrelated conclusion is certain [1].",
                sources);
        final KnowledgeLlmCitationAudit.Review numeric = KnowledgeLlmCitationAudit.inspect(
                "The observed temperature measured 42 degrees [1].",
                Collections.singletonList(new KnowledgeLlmEvidence.Item("temperature.md",
                        "The observed temperature measured 24.0 degrees.")));
        final KnowledgeLlmCitationAudit.Review partiallyMatchingNumbers =
                KnowledgeLlmCitationAudit.inspect(
                        "Battery runtime measured 60 minutes and temperature measured 42 degrees [1].",
                        Collections.singletonList(new KnowledgeLlmEvidence.Item("battery.md",
                                "Battery runtime measured 60 minutes and temperature measured 24 degrees.")));
        final KnowledgeLlmCitationAudit.Review boilerplate = KnowledgeLlmCitationAudit.inspect(
                "This that were with about is true [1].", Arrays.asList(
                        new KnowledgeLlmEvidence.Item("generic-true.md",
                                "This that were with about is true."),
                        new KnowledgeLlmEvidence.Item("generic-false.md",
                                "This that were with about is false.")));
        if (correct.weakTextAttributions != 0 || correct.polarityMismatchedCitations != 0
                || correct.potentiallyOpposingSources != 1
                || wrong.weakTextAttributions != 1
                || wrong.polarityMismatchedCitations != 1
                || wrong.potentiallyOpposingSources != 1
                || wrong.flaggedSpans.size() != 2
                || wrong.flaggedSpans.get(0).sourceNumber != 2
                || wrong.flaggedSpans.get(1).sourceNumber != 1
                || numeric.numericMismatchedCitations != 1
                || numeric.weakTextAttributions != 0
                || numeric.flaggedSpans.size() != 1
                || numeric.flaggedSpans.get(0).kind
                        != KnowledgeLlmCitationAudit.Flag.Kind.NUMERIC_MISMATCH
                || partiallyMatchingNumbers.numericMismatchedCitations != 1
                || partiallyMatchingNumbers.weakTextAttributions != 0
                || boilerplate.potentiallyOpposingSources != 0) {
            throw new SyntheticMismatch("verdict=CLAIM_SOURCE_ANCHOR_WARNING_LOST");
        }
        return "syntheticOpposingSources=2, weakAttributionFlagged=true, "
                + "explicitBooleanMismatchFlagged=true, sourceConflictFlagged=true, "
                + "numericMismatchFlagged=true, partialNumberOverlapFlagged=true, "
                + "genericWordConflictsExcluded=true, "
                + "exactAnswerOffsets=true, sourceNumbersRetained=true, "
                + "notSemanticProof=true, noNetwork=true, selectedVaultUntouched=true";
    }

    /** The hybrid shortlist should not silently lose its second modality. */
    private String checkSyntheticHybridBalance() {
        final List<Integer> selected = KnowledgeHybridRanking.selectBalancedIndices(
                Arrays.asList("lex-one.md", "lex-opposite.md", "lex-third.md", "semantic.md"),
                Arrays.asList("lex-one.md", "lex-opposite.md", "lex-third.md"),
                Arrays.asList("semantic.md"), 3);
        final List<String> lexicalRanks = Arrays.asList("decoy-lex-a.md", "truth-support.md",
                "truth-refute.md", "lexical-only-true.md", "decoy-lex-b.md");
        final List<String> semanticRanks = Arrays.asList("decoy-sem-a.md", "truth-support.md",
                "truth-refute.md", "semantic-only-true.md", "decoy-sem-b.md");
        final List<String> fused = KnowledgeHybridRanking.combine(lexicalRanks, semanticRanks, 6);
        final List<String> duplicated = KnowledgeHybridRanking.combine(Arrays.asList(
                "decoy-lex-a.md", "decoy-lex-a.md", "truth-support.md", "truth-refute.md",
                "truth-refute.md", "lexical-only-true.md", "decoy-lex-b.md"), semanticRanks, 6);
        final List<String> gold = Arrays.asList("truth-support.md", "truth-refute.md",
                "lexical-only-true.md", "semantic-only-true.md");
        int recovered = 0;
        for (final String path : fused) if (gold.contains(path)) recovered++;
        final String source = "Amber violet is the actual artificial observation.\n"
                + new String(new char[1100]).replace('\0', 'x')
                + "\nThis distant vector passage concerns an unrelated synthetic item.";
        final String lexical = KnowledgeLlmEvidence.excerpt(source, "amber violet");
        final String vector = KnowledgeEmbeddingChunks.atOffset(source,
                source.indexOf("This distant vector passage"), 60);
        final String chosen = KnowledgeLlmEvidence.chooseHybridExcerpt(
                "amber violet", lexical, vector);
        final String strongVector = "Amber and violet appear in this vector passage.";
        if (!selected.equals(Arrays.asList(0, 1, 3))
                || !fused.equals(duplicated) || fused.size() != 6 || recovered != 4
                || !fused.subList(0, 2).equals(Arrays.asList("truth-support.md", "truth-refute.md"))
                || !KnowledgeHybridRanking.selectBalancedIndices(fused,
                        lexicalRanks, semanticRanks, 6).equals(Arrays.asList(0, 1, 2, 3, 4, 5))
                || !chosen.equals(lexical) || !chosen.contains("Amber violet is the actual")
                || !strongVector.equals(KnowledgeLlmEvidence.chooseHybridExcerpt(
                        "amber violet", "Only amber is mentioned.", strongVector))
                || !KnowledgeLlmEvidence.chooseHybridExcerpt("Расскажи про память синтез",
                        "ПАМЯТЬЮ — синтезом связан пример.",
                        "Память рассматривали раньше, а синтез позднее.")
                        .startsWith("ПАМЯТЬЮ")) {
            throw new SyntheticMismatch("verdict=HYBRID_MODALITY_DISCARDED");
        }
        return "syntheticCandidates=4, originalTopTwoPreserved=true, "
                + "semanticRepresentativeIncluded=true, boundedAndReadOnly=true, "
                + "duplicateRankInvariant=true, syntheticFusionRecallAt6=4/4, "
                + "sharedOpposingSourcesTopTwo=true, "
                + "sharedSourceLexicalPhraseVisible=true, strongerVectorRetained=true, "
                + "russianPrefixPassageSupported=true, "
                + "noModelCall=true, selectedVaultUntouched=true";
    }

    /** End-to-end Android SQLite retrieval and RRF on disposable, labeled bytes.
     * Hand-assigned vectors test index integration, not an embedding provider.
     */
    private String checkSyntheticHybridIndex() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Could not create hybrid sandbox");
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) throw new IOException("Could not create hybrid fixture vault");
            final String[] paths = {"lexical-only.md", "refute.md", "semantic-only.md",
                    "support.md", "tampered.md", "decoy.md"};
            final String[] bodies = {
                    "# Lexical only\nAmber violet appears in a purely lexical clue.\n",
                    "# Refutation\nAmber violet is false in this artificial report.\n",
                    "# Semantic only\nThe fabricated reference concerns a hidden item.\n",
                    "# Support\nAmber violet is true in this artificial report.\n",
                    "# Tampered\nAmber violet was noted in a stale test.\n",
                    "# Decoy\nAmber appears with a different token in this decoy.\n"
            };
            for (int i = 0; i < paths.length; i++) {
                ensureRunning();
                writeFixture(new File(vault, paths[i]), bodies[i]);
            }
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-hybrid.sqlite"));
            testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 12,
                    this::isCancelled), this::isCancelled);
            final String model = "qa-synthetic-hybrid-vectors";
            final float[] query = KnowledgeEmbeddingVectors.normalize(
                    new float[]{1, 0, 0, 0, 0, 0, 0, 0});
            final float[] opposite = KnowledgeEmbeddingVectors.normalize(
                    new float[]{-1, 0, 0, 0, 0, 0, 0, 0});
            for (int i = 0; i < paths.length; i++) {
                ensureRunning();
                final File file = new File(vault, paths[i]);
                final byte[] sourceHash = sha256(file);
                final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                        KnowledgeEmbeddingChunks.fromNote(bodies[i]);
                if (chunks.size() != 1 || testIndex.beginEmbedding(paths[i],
                        file.lastModified(), file.length(), model, 1, false, sourceHash) != 0) {
                    throw new SyntheticMismatch("verdict=HYBRID_INDEX_CHECKPOINT_MISMATCH");
                }
                final float[] vector = i == 0 || i == 5 ? opposite : query;
                testIndex.appendEmbeddingBatch(paths[i], file.lastModified(), file.length(),
                        model, chunks, 0, new float[][]{vector}, sourceHash);
            }
            final File stale = new File(vault, "tampered.md");
            final long indexedModified = stale.lastModified();
            final long indexedSize = stale.length();
            writeFixture(stale, bodies[4].replace("violet", "VIOLET"));
            if (stale.length() != indexedSize || !stale.setLastModified(indexedModified)
                    || !KnowledgeLlmEvidence.matchesIndexedSnapshot(
                            stale, indexedModified, indexedSize)
                    || testIndex.matchesIndexedEvidenceSource("tampered.md",
                            indexedModified, indexedSize, readFixtureBytes(stale))) {
                throw new SyntheticMismatch("verdict=HYBRID_STALE_BYTES_ACCEPTED");
            }

            final List<KnowledgeLocalIndex.Hit> lexical =
                    testIndex.evidenceSearch("amber violet", 8);
            final List<KnowledgeLocalIndex.SemanticHit> semantic =
                    testIndex.semanticSearch(model, query, 8);
            final List<String> lexicalPaths = new ArrayList<>();
            final List<String> semanticPaths = new ArrayList<>();
            final Map<String, KnowledgeLocalIndex.Hit> lexicalByPath = new HashMap<>();
            final Map<String, KnowledgeLocalIndex.SemanticHit> semanticByPath = new HashMap<>();
            for (final KnowledgeLocalIndex.Hit hit : lexical) {
                lexicalPaths.add(hit.relativePath);
                lexicalByPath.put(hit.relativePath, hit);
            }
            for (final KnowledgeLocalIndex.SemanticHit hit : semantic) {
                semanticPaths.add(hit.relativePath);
                semanticByPath.put(hit.relativePath, hit);
            }
            if (!lexicalPaths.equals(Arrays.asList("lexical-only.md", "refute.md",
                    "support.md", "tampered.md", "decoy.md"))
                    || !semanticPaths.equals(Arrays.asList("refute.md", "semantic-only.md",
                            "support.md", "tampered.md"))) {
                throw new SyntheticMismatch("verdict=HYBRID_INDEX_CHANNEL_RANKS");
            }
            final List<String> fused = KnowledgeHybridRanking.combine(
                    lexicalPaths, semanticPaths, 8);
            final List<String> verified = new ArrayList<>();
            for (final String path : fused) {
                ensureRunning();
                final KnowledgeLocalIndex.SemanticHit vector = semanticByPath.get(path);
                final KnowledgeLocalIndex.Hit text = lexicalByPath.get(path);
                final long modified = vector != null ? vector.modifiedAtMillis : text.modifiedAtMillis;
                final long size = vector != null ? vector.sizeBytes : text.sizeBytes;
                final File file = new File(vault, path);
                final byte[] currentBytes = readFixtureBytes(file);
                if (!KnowledgeLlmEvidence.matchesIndexedSnapshot(file, modified, size)
                        || !testIndex.matchesIndexedEvidenceSource(
                                path, modified, size, currentBytes)) {
                    continue;
                }
                if (vector != null && (vector.excerptStart < 0 || vector.excerptLength < 1
                        || KnowledgeEmbeddingChunks.atOffset(
                                new String(currentBytes, StandardCharsets.UTF_8),
                                vector.excerptStart, vector.excerptLength).trim().isEmpty())) {
                    throw new SyntheticMismatch("verdict=HYBRID_INDEX_VECTOR_OFFSET");
                }
                verified.add(path);
            }
            final List<String> selected = new ArrayList<>();
            for (final int index : KnowledgeHybridRanking.selectBalancedIndices(
                    verified, lexicalPaths, semanticPaths, 4)) {
                selected.add(verified.get(index));
            }
            final List<String> gold = Arrays.asList("refute.md", "support.md",
                    "lexical-only.md", "semantic-only.md");
            if (fused.size() != 6 || verified.size() != 5 || selected.size() != 4
                    || !selected.containsAll(gold) || selected.contains("tampered.md")
                    || !selected.subList(0, 2).containsAll(gold.subList(0, 2))) {
                throw new SyntheticMismatch("verdict=HYBRID_INDEX_FUSION_RECALL");
            }

            final long[] microseconds = new long[21];
            for (int attempt = -2; attempt < microseconds.length; attempt++) {
                ensureRunning();
                final long started = SystemClock.elapsedRealtimeNanos();
                final List<KnowledgeLocalIndex.SemanticHit> ranked =
                        testIndex.semanticSearch(model, query, 8);
                final long elapsed = SystemClock.elapsedRealtimeNanos() - started;
                if (ranked.size() != semantic.size()
                        || !ranked.get(0).relativePath.equals(semantic.get(0).relativePath)) {
                    throw new SyntheticMismatch("verdict=HYBRID_INDEX_TIMED_RANK_MISMATCH");
                }
                if (attempt >= 0) microseconds[attempt] = Math.max(0, elapsed / 1_000L);
            }
            Arrays.sort(microseconds);
            return "syntheticNotes=6, indexedVectors=6, lexicalCandidates=5, "
                    + "semanticCandidates=4, sharedOpposingSources=true, "
                    + "lexicalOnlyRecovered=true, semanticOnlyRecovered=true, "
                    + "hybridVerifiedRecallAt4=4/4, staleSameMetadataBytesRejected=true, "
                    + "semanticTrials=21, semanticP50us=" + microseconds[10]
                    + ", semanticP95us=" + microseconds[19]
                    + ", artificialVectorsOnly=true, noModelCall=true, "
                    + "selectedVaultUntouched=true";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Verify that a later chunk can win cosine ranking and that a partial
     * embedding upload never becomes retrievable. No external model is called.
     */
    private String checkSyntheticMultichunkIndex() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create chunk sandbox");
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) throw new IOException("Cannot create chunk vault");
            final File note = new File(vault, "multi.md");
            final String body = "# Artificial multi-chunk note\n"
                    + new String(new char[920]).replace('\0', 'x')
                    + "\nThe late artificial chunk is the exact vector match.\n";
            writeFixture(note, body);
            final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                    KnowledgeEmbeddingChunks.fromNote(body);
            if (chunks.size() != 2 || chunks.get(1).start <= chunks.get(0).start
                    || !chunks.get(1).text.contains("late artificial chunk")) {
                throw new SyntheticMismatch("verdict=EMBED_MULTICHUNK_FIXTURE_INVALID");
            }
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-multichunk.sqlite"));
            testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 4,
                    this::isCancelled), this::isCancelled);
            final String model = "qa-synthetic-two-chunks";
            final byte[] digest = sha256(note);
            final long modified = note.lastModified();
            final long size = note.length();
            final float[] exact = KnowledgeEmbeddingVectors.normalize(
                    new float[]{1, 0, 0, 0, 0, 0, 0, 0});
            final float[] near = KnowledgeEmbeddingVectors.normalize(
                    new float[]{0.9f, 0.4358899f, 0, 0, 0, 0, 0, 0});
            if (testIndex.beginEmbedding("multi.md", modified, size,
                    model, chunks.size(), false, digest) != 0) {
                throw new SyntheticMismatch("verdict=EMBED_MULTICHUNK_CHECKPOINT_INVALID");
            }
            testIndex.appendEmbeddingBatch("multi.md", modified, size, model,
                    chunks, 0, new float[][]{near}, digest);
            if (testIndex.hasEmbeddings("multi.md", modified, size, model)
                    || !testIndex.semanticSearch(model, exact, 8).isEmpty()) {
                throw new SyntheticMismatch("verdict=EMBED_PARTIAL_CHUNK_DISCLOSED");
            }
            testIndex.appendEmbeddingBatch("multi.md", modified, size, model,
                    chunks, 1, new float[][]{exact}, digest);
            final List<KnowledgeLocalIndex.SemanticHit> hits =
                    testIndex.semanticSearch(model, exact, 8);
            // A one-chunk cap cannot in general guarantee that the best of
            // two candidate chunks was inspected: both can share exact LSH
            // signatures. Verify the cap without claiming nearest-neighbor
            // completeness. A two-chunk cap must recover the better excerpt.
            final List<KnowledgeLocalIndex.SemanticHit> tinyBudget =
                    testIndex.syntheticSemanticSearchWithBudget(model, exact, 8, 1);
            final List<KnowledgeLocalIndex.SemanticHit> twoChunkBudget =
                    testIndex.syntheticSemanticSearchWithBudget(model, exact, 8, 2);
            if (!testIndex.hasEmbeddings("multi.md", modified, size, model)
                    || testIndex.embeddingNoteCount(model) != 1 || hits.size() != 1
                    || !"multi.md".equals(hits.get(0).relativePath)
                    || hits.get(0).score < 0.999
                    || hits.get(0).excerptStart != chunks.get(1).start
                    || hits.get(0).excerptLength != chunks.get(1).text.length()
                    || !KnowledgeEmbeddingChunks.atOffset(body, hits.get(0).excerptStart,
                            hits.get(0).excerptLength).contains("late artificial chunk")
                    || !testIndex.matchesIndexedEvidenceSource(
                            "multi.md", modified, size, readFixtureBytes(note))) {
                throw new SyntheticMismatch("verdict=EMBED_MULTICHUNK_BEST_SOURCE_LOST");
            }
            if (tinyBudget.size() != 1
                    || !"multi.md".equals(tinyBudget.get(0).relativePath)
                    || tinyBudget.get(0).score < 0.89
                    || (tinyBudget.get(0).excerptStart != chunks.get(0).start
                            && tinyBudget.get(0).excerptStart != chunks.get(1).start)
                    || twoChunkBudget.size() != 1
                    || !"multi.md".equals(twoChunkBudget.get(0).relativePath)
                    || twoChunkBudget.get(0).score < 0.999
                    || twoChunkBudget.get(0).excerptStart != chunks.get(1).start) {
                throw new SyntheticMismatch("verdict=EMBED_MULTICHUNK_BUDGET_MISMATCH");
            }
            return "syntheticNotes=1, chunks=2, incompleteExcluded=true, "
                    + "bestLaterChunkSelected=true, perPathDeduplicated=true, "
                    + "oneCandidateBudgetBounded=true, exactMatchAtTwoChunkBudget=true, "
                    + "rawByteSealVerified=true, noModelCall=true, "
                    + "selectedVaultUntouched=true";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Cross-pass duplicates must not crowd out another source within a
     * tiny, explicit budget. This uses only three cache-generated files.
     */
    private String checkSyntheticLshOverlapBudget() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create overlap sandbox");
        try {
            final File vault = new File(sandbox, "vault");
            if (!vault.mkdir()) throw new IOException("Cannot create overlap vault");
            final String[] paths = {
                    "a-overlap.md", "z-neighbor.md", "zz-unreachable.md"};
            final float[] cosines = {0.99f, 0.98f, 0.80f};
            final File[] notes = new File[paths.length];
            final String[] bodies = new String[paths.length];
            for (int i = 0; i < paths.length; i++) {
                notes[i] = new File(vault, paths[i]);
                bodies[i] = "# Synthetic isolated LSH overlap " + i + "\n";
                writeFixture(notes[i], bodies[i]);
            }
            final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                    new File(sandbox, "qa-overlap.sqlite"));
            testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 4,
                    this::isCancelled), this::isCancelled);
            final String model = "qa-lsh-overlap-budget";
            final float[] exact = KnowledgeEmbeddingVectors.normalize(
                    new float[]{1, 0, 0, 0, 0, 0, 0, 0});
            for (int i = 0; i < paths.length; i++) {
                final float cosine = cosines[i];
                final float[] vector = new float[8];
                vector[0] = cosine;
                // The neighbor-only vector uses a different rotation plane:
                // float32 rounding near one LSH hyperplane is otherwise unstable.
                vector[i == 1 ? 7 : 1] = (float) Math.sqrt(1 - cosine * cosine);
                final float[] normalized = KnowledgeEmbeddingVectors.normalize(vector);
                final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                        KnowledgeEmbeddingChunks.fromNote(bodies[i]);
                if (chunks.size() != 1 || testIndex.beginEmbedding(paths[i],
                        notes[i].lastModified(), notes[i].length(), model, 1,
                        false, sha256(notes[i])) != 0) {
                    throw new SyntheticMismatch("verdict=EMBED_OVERLAP_FIXTURE_INVALID");
                }
                testIndex.appendEmbeddingBatch(paths[i], notes[i].lastModified(),
                        notes[i].length(), model, chunks, 0,
                        new float[][]{normalized}, sha256(notes[i]));
            }
            final List<KnowledgeLocalIndex.SemanticHit> limited =
                    testIndex.syntheticSemanticSearchWithBudget(model, exact, 8, 2);
            if (testIndex.embeddingNoteCount(model) != 3 || limited.size() != 2
                    || !paths[0].equals(limited.get(0).relativePath)
                    || !paths[1].equals(limited.get(1).relativePath)
                    || limited.get(0).score <= limited.get(1).score
                    || !testIndex.matchesIndexedEvidenceSource(paths[0],
                            notes[0].lastModified(), notes[0].length(),
                            readFixtureBytes(notes[0]))
                    || !testIndex.matchesIndexedEvidenceSource(paths[1],
                            notes[1].lastModified(), notes[1].length(),
                            readFixtureBytes(notes[1]))) {
                throw new SyntheticMismatch("verdict=EMBED_OVERLAP_BUDGET_DOUBLE_COUNT");
            }
            return "syntheticNotes=3, candidateBudget=2, "
                    + "exactAndNeighborOverlapDeduplicated=true, "
                    + "neighborOnlySourceRecovered=true, "
                    + "sourceBytesSealed=true, noModelCall=true, "
                    + "selectedVaultUntouched=true";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Diagnose unshipped quota policies in three disposable indexes:
     * balanced, skewed, and repeated sampling of early same-bucket chunks.
     * All vectors and Markdown files are artificial; production search is not
     * switched to this policy.
     */
    private String checkSyntheticSourceQuotaBudget() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create quota sandbox");
        try {
            checkSyntheticSourceQuotaScenario(sandbox, 0);
            checkSyntheticSourceQuotaScenario(sandbox, 1);
            final String overlapTiming = checkSyntheticSourceQuotaScenario(sandbox, 2);
            return "syntheticScenarios=3, balancedNotes=4, balancedChunks=16, "
                    + "balancedBudget=12, uniformLateExactRecovered=true, "
                    + "skewNotes=5, skewBudget=6, skewLateOnlyStillMissed=true, "
                    + "sampleThenQuotaSkewRecovered=true, tightSampleBudgetBounded=true, "
                    + "overlapNotes=8, overlapBudget=32, dedupLateBestRecovered=true, "
                    + "memoryDedupLateBestRecovered=true, memoryRawRetryCap=4096, "
                    + "exactChunkOffsetVerified=true, rawByteSealVerified=true, "
                    + "candidatePolicyUnshipped=true, noModelCall=true, "
                    + "selectedVaultUntouched=true, " + overlapTiming;
        } finally {
            removeSandbox(sandbox);
        }
    }

    private String checkSyntheticSourceQuotaScenario(final File sandbox,
                                                     final int scenario) throws Exception {
        final boolean skew = scenario == 1;
        final boolean overlap = scenario == 2;
        final File vault = new File(sandbox, overlap ? "overlap-vault"
                : skew ? "skew-vault" : "uniform-vault");
        if (!vault.mkdir()) throw new IOException("Cannot create quota vault");
        final String[] paths = overlap
                ? new String[]{"a-0.md", "a-1.md", "a-2.md", "a-3.md",
                        "a-4.md", "a-5.md", "a-6.md", "z-target.md"}
                : skew ? new String[]{"a-long.md", "b-short.md", "c-short.md",
                        "d-short.md", "z-target.md"}
                : new String[]{"a-0.md", "a-1.md", "a-2.md", "z-target.md"};
        final int targetChunk = overlap ? 3 : skew ? 1 : 2;
        final int budget = overlap ? 32 : skew ? 6 : 12;
        final File[] notes = new File[paths.length];
        final List<List<KnowledgeEmbeddingChunks.Chunk>> allChunks = new ArrayList<>();
        final String longBody = new String(new char[3000]).replace('\0', 'x');
        int totalChunks = 0;
        for (int i = 0; i < paths.length; i++) {
            notes[i] = new File(vault, paths[i]);
            final boolean longNote = !skew || i == 0 || i == paths.length - 1;
            final String body = longNote ? longBody : "# Synthetic short source " + i + "\n";
            writeFixture(notes[i], body);
            final List<KnowledgeEmbeddingChunks.Chunk> chunks =
                    KnowledgeEmbeddingChunks.fromNote(body);
            if (chunks.size() != (longNote ? 4 : 1)) {
                throw new SyntheticMismatch("verdict=EMBED_QUOTA_FIXTURE_INVALID");
            }
            allChunks.add(chunks);
            totalChunks += chunks.size();
        }
        if (totalChunks != (overlap ? 32 : skew ? 11 : 16)) {
            throw new SyntheticMismatch("verdict=EMBED_QUOTA_CHUNK_COUNT_INVALID");
        }
        final KnowledgeLocalIndex testIndex = new KnowledgeLocalIndex(
                new File(sandbox, overlap ? "qa-quota-dedup.sqlite"
                        : skew ? "qa-quota-skew.sqlite" : "qa-quota-uniform.sqlite"));
        testIndex.synchronize(vault, KnowledgeVaultScanner.scan(vault, 8,
                this::isCancelled), this::isCancelled);
        final String model = "qa-synthetic-source-quota";
        final float[] exact = KnowledgeEmbeddingVectors.normalize(
                new float[]{1, 0, 0, 0, 0, 0, 0, 0});
        final float[] near = KnowledgeEmbeddingVectors.normalize(
                new float[]{0.99f, 0.14106736f, 0, 0, 0, 0, 0, 0});
        final float[] hidden = KnowledgeEmbeddingVectors.normalize(
                new float[]{0.8f, 0.6f, 0, 0, 0, 0, 0, 0});
        final float[] lateBetter = KnowledgeEmbeddingVectors.normalize(
                new float[]{0.999f, (float) Math.sqrt(1 - .999 * .999),
                        0, 0, 0, 0, 0, 0});
        for (int i = 0; i < paths.length; i++) {
            final File note = notes[i];
            final List<KnowledgeEmbeddingChunks.Chunk> chunks = allChunks.get(i);
            final byte[] digest = sha256(note);
            if (testIndex.beginEmbedding(paths[i], note.lastModified(), note.length(),
                    model, chunks.size(), false, digest) != 0) {
                throw new SyntheticMismatch("verdict=EMBED_QUOTA_CHECKPOINT_INVALID");
            }
            final float[][] vectors = new float[chunks.size()][];
            for (int j = 0; j < chunks.size(); j++) {
                vectors[j] = i == paths.length - 1
                        ? (overlap ? (j == targetChunk ? lateBetter : near)
                                : (j == targetChunk ? exact : hidden)) : near;
            }
            testIndex.appendEmbeddingBatch(paths[i], note.lastModified(), note.length(),
                    model, chunks, 0, vectors, digest);
            if (!testIndex.hasEmbeddings(paths[i], note.lastModified(), note.length(), model)
                    || !testIndex.matchesIndexedEvidenceSource(paths[i],
                            note.lastModified(), note.length(), readFixtureBytes(note))) {
                throw new SyntheticMismatch("verdict=EMBED_QUOTA_SOURCE_SEAL_INVALID");
            }
        }
        final List<KnowledgeLocalIndex.SemanticHit> existing =
                testIndex.syntheticSemanticSearchWithBudget(model, exact, 8, budget);
        final List<KnowledgeLocalIndex.SemanticHit> quota =
                testIndex.syntheticSemanticSearchQuotaWithBudget(model, exact, 8, budget);
        final List<KnowledgeLocalIndex.SemanticHit> sampled =
                testIndex.syntheticSemanticSearchSampleQuotaWithBudget(model, exact, 8, budget);
        final List<KnowledgeLocalIndex.SemanticHit> deduplicated =
                testIndex.syntheticSemanticSearchDedupSampleQuotaWithBudget(
                        model, exact, 8, budget);
        final List<KnowledgeLocalIndex.SemanticHit> inMemory =
                testIndex.syntheticSemanticSearchMemorySampleQuotaWithBudget(
                        model, exact, 8, budget);
        final List<KnowledgeLocalIndex.SemanticHit> tightSample =
                testIndex.syntheticSemanticSearchSampleQuotaWithBudget(model, exact, 8, 1);
        final String target = paths[paths.length - 1];
        boolean existingContainsTarget = false;
        boolean quotaContainsTarget = false;
        for (final KnowledgeLocalIndex.SemanticHit hit : existing) {
            if (target.equals(hit.relativePath)) existingContainsTarget = true;
        }
        for (final KnowledgeLocalIndex.SemanticHit hit : quota) {
            if (target.equals(hit.relativePath)) quotaContainsTarget = true;
        }
        if (testIndex.embeddingNoteCount(model) != paths.length
                || sampled.isEmpty() || deduplicated.isEmpty() || inMemory.isEmpty()
                || tightSample.size() != 1
                || !paths[0].equals(tightSample.get(0).relativePath)) {
            throw new SyntheticMismatch("verdict=EMBED_QUOTA_GENERAL_CHECK_FAILED");
        }
        final int expectedOffset = allChunks.get(paths.length - 1).get(targetChunk).start;
        if (overlap) {
            if (!target.equals(deduplicated.get(0).relativePath)
                    || deduplicated.get(0).score < .998
                    || deduplicated.get(0).excerptStart != expectedOffset
                    || deduplicated.get(0).score < sampled.get(0).score
                    || !target.equals(inMemory.get(0).relativePath)
                    || inMemory.get(0).score < .998
                    || inMemory.get(0).excerptStart != expectedOffset) {
                throw new SyntheticMismatch("verdict=EMBED_QUOTA_DEDUP_LATE_BEST_LOST");
            }
        } else if (existingContainsTarget || quotaContainsTarget == skew
                || !target.equals(sampled.get(0).relativePath)
                || sampled.get(0).score < .999
                || sampled.get(0).excerptStart != expectedOffset
                || !target.equals(deduplicated.get(0).relativePath)
                || deduplicated.get(0).score < .999
                || deduplicated.get(0).excerptStart != expectedOffset
                || !target.equals(inMemory.get(0).relativePath)
                || inMemory.get(0).score < .999
                || inMemory.get(0).excerptStart != expectedOffset
                || (!skew && (quota.isEmpty()
                        || !target.equals(quota.get(0).relativePath)
                        || quota.get(0).score < .999
                        || quota.get(0).excerptStart != expectedOffset))) {
            throw new SyntheticMismatch(skew
                    ? "verdict=EMBED_QUOTA_SKEW_EXPECTATION_CHANGED"
                    : "verdict=EMBED_QUOTA_BALANCED_LATE_EXACT_LOST");
        }
        if (!overlap) return "";
        // Small artificial-vector microtimings only, never a 20k-vault
        // latency claim. Warm each policy twice before 21 measured calls.
        final long[][] microseconds = new long[3][21];
        int sampleBaselineTargetFirstTrials = 0;
        for (int policy = 0; policy < microseconds.length; policy++) {
            for (int attempt = -2; attempt < microseconds[policy].length; attempt++) {
                if (isCancelled()) {
                    throw new InterruptedIOException("Synthetic quota QA cancelled");
                }
                final long started = SystemClock.elapsedRealtimeNanos();
                final List<KnowledgeLocalIndex.SemanticHit> timed = policy == 0
                        ? testIndex.syntheticSemanticSearchSampleQuotaWithBudget(
                                model, exact, 8, budget)
                        : policy == 1
                                ? testIndex.syntheticSemanticSearchDedupSampleQuotaWithBudget(
                                        model, exact, 8, budget)
                                : testIndex.syntheticSemanticSearchMemorySampleQuotaWithBudget(
                                        model, exact, 8, budget);
                final long elapsed = SystemClock.elapsedRealtimeNanos() - started;
                if (timed.isEmpty()) {
                    throw new SyntheticMismatch("verdict=EMBED_QUOTA_TIMING_EMPTY");
                }
                // SAMPLE_THEN_QUOTA deliberately revisits candidates and can
                // miss the later best chunk. Timing that weaker control must
                // not suddenly require a guarantee the untimed QA never did.
                // The two deduplicated policies, however, must keep the late
                // target and its exact original-source excerpt.
                if (policy != 0 && (!target.equals(timed.get(0).relativePath)
                        || timed.get(0).score < .998
                        || timed.get(0).excerptStart != expectedOffset)) {
                    throw new SyntheticMismatch("verdict=EMBED_QUOTA_TIMING_RECOVERY_LOST");
                }
                if (attempt >= 0) {
                    microseconds[policy][attempt] = Math.max(0, elapsed / 1_000L);
                    if (policy == 0 && target.equals(timed.get(0).relativePath)) {
                        sampleBaselineTargetFirstTrials++;
                    }
                }
            }
            Arrays.sort(microseconds[policy]);
        }
        return "overlapTimingNotes=8, overlapTimingTrials=21, "
                + "overlapSampleBaselineTargetFirstTrials="
                + sampleBaselineTargetFirstTrials + "/21, "
                + "overlapSampleP50us=" + microseconds[0][10]
                + ", overlapSampleP95us=" + microseconds[0][19]
                + ", overlapTempP50us=" + microseconds[1][10]
                + ", overlapTempP95us=" + microseconds[1][19]
                + ", overlapMemoryP50us=" + microseconds[2][10]
                + ", overlapMemoryP95us=" + microseconds[2][19]
                + ", timingsNotRepresentative20k=true";
    }

    /** Synthetic cache-only post-approval mutation; no LLM call is made. */
    private String checkSyntheticConsentSourceRevision() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Cannot create consent sandbox");
        try {
            final File file = new File(sandbox, "approved.md");
            final byte[] approved = "Amber violet is true.".getBytes(StandardCharsets.UTF_8);
            final byte[] changed = "Amber violet is fake.".getBytes(StandardCharsets.UTF_8);
            if (approved.length != changed.length) {
                throw new SyntheticMismatch("verdict=FIXTURE_SIZE_MISMATCH");
            }
            writeFixture(file, "Amber violet is true.");
            final long modified = file.lastModified();
            final KnowledgeLlmEvidence.ConsentSeal seal = new KnowledgeLlmEvidence.ConsentSeal(
                    "approved.md", modified, file.length(), approved);
            if (!seal.matchesCurrentBytes(approved)
                    || !KnowledgeLlmEvidence.matchesIndexedSnapshot(file, modified, approved.length)) {
                throw new SyntheticMismatch("verdict=APPROVED_SEAL_INVALID");
            }
            writeFixture(file, "Amber violet is fake.");
            if (!file.setLastModified(modified)
                    || !KnowledgeLlmEvidence.matchesIndexedSnapshot(file,
                            modified, approved.length)
                    || seal.matchesCurrentBytes(changed)) {
                throw new SyntheticMismatch("verdict=SAME_METADATA_EDIT_NOT_REJECTED");
            }
            return "syntheticSource=1, approvedBytesSealed=true, "
                    + "sameSizeSameMtimeRewriteRejected=true, noModelCall=true, "
                    + "selectedVaultUntouched=true; temporary cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Exercise decision preview, append-only retraction and stale-head rejection. */
    private String checkSyntheticDecisionLifecycle() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create decision sandbox");
        }
        try {
            ensureRunning();
            final String source = "# Synthetic test\nСтресс приводит к бессоннице.\n";
            final String relativePath = "synthetic-decision.md";
            final String workspace = new File(sandbox, "workspace").getAbsolutePath();
            final JSONObject inspected = KnowledgePythonBridge.inspect(context,
                    relativePath, source);
            final String fragmentId = inspected.getJSONArray("fragments")
                    .getJSONObject(1).getString("id");
            final JSONObject preview = KnowledgePythonBridge.preview(context,
                    workspace, relativePath, source, fragmentId);
            final String reading = preview.getJSONObject("preview").getJSONArray("options")
                    .getJSONObject(0).getString("reading_id");
            final String initialHead = preview.isNull("journal_head") ? null
                    : preview.getString("journal_head");
            final JSONObject committed = KnowledgePythonBridge.decide(context, workspace,
                    relativePath, source, fragmentId, reading, "fact",
                    preview.getString("source_hash"), initialHead);
            final JSONObject listing = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            if (listing.getInt("total") != 1
                    || listing.getJSONArray("records").length() != 1) {
                throw new SyntheticMismatch("verdict=DECISION_LIST_MISMATCH");
            }
            final String recordId = listing.getJSONArray("records").getJSONObject(0)
                    .getString("record_id");
            final JSONObject retractionPreview = KnowledgePythonBridge.previewRetraction(
                    context, workspace, recordId);
            if (!retractionPreview.getBoolean("read_only")
                    || !committed.getString("journal_head").equals(
                            retractionPreview.getString("journal_head"))) {
                throw new SyntheticMismatch("verdict=DECISION_PREVIEW_MISMATCH");
            }
            boolean staleRejected = false;
            try {
                KnowledgePythonBridge.retractDecision(context, workspace,
                        recordId, "J:stale-head-for-device-qa");
            } catch (Exception expected) {
                staleRejected = true;
            }
            if (!staleRejected || KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0).getInt("total") != 1) {
                throw new SyntheticMismatch("verdict=STALE_HEAD_NOT_REJECTED");
            }
            ensureRunning();
            final JSONObject retracted = KnowledgePythonBridge.retractDecision(context,
                    workspace, recordId, retractionPreview.getString("journal_head"));
            if (!"retract".equals(retracted.getString("decision"))
                    || retracted.getJSONArray("journal_ids").length() != 1
                    || KnowledgePythonBridge.activeDecisions(context, workspace, 0)
                            .getInt("total") != 0) {
                throw new SyntheticMismatch("verdict=RETRACTION_MISMATCH");
            }
            boolean repeatedRejected = false;
            try {
                KnowledgePythonBridge.retractDecision(context, workspace, recordId,
                        retracted.getString("journal_head"));
            } catch (Exception expected) {
                repeatedRejected = true;
            }
            if (!repeatedRejected || !preview.getString("source_hash").equals(
                    KnowledgePythonBridge.preview(context, workspace, relativePath,
                            source, fragmentId).getString("source_hash"))) {
                throw new SyntheticMismatch("verdict=REPEAT_OR_SOURCE_MISMATCH");
            }
            return "syntheticAccepted=1, activeAfterRetract=0, journalAppended=true, "
                    + "staleHeadRejected=true, repeatedRetractRejected=true, "
                    + "sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** One accepted synthetic statement, explicit one-node revision, no source writes. */
    private String checkSyntheticRevision() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create revision sandbox");
        }
        try {
            ensureRunning();
            final String source = "# Synthetic test\nСтресс приводит к бессоннице.\n";
            final String replacement = "Стресс вызывает усталость.";
            final String relativePath = "synthetic-revision.md";
            final String workspace = new File(sandbox, "workspace").getAbsolutePath();
            final String fragment = KnowledgePythonBridge.inspect(context,
                    relativePath, source).getJSONArray("fragments")
                    .getJSONObject(1).getString("id");
            final JSONObject first = KnowledgePythonBridge.preview(context,
                    workspace, relativePath, source, fragment);
            final JSONObject accepted = KnowledgePythonBridge.decide(context,
                    workspace, relativePath, source, fragment,
                    first.getJSONObject("preview").getJSONArray("options")
                            .getJSONObject(0).getString("reading_id"),
                    "fact", first.getString("source_hash"), null);
            final JSONObject listing = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            if (listing.getInt("total") != 1) {
                throw new SyntheticMismatch("verdict=INITIAL_REVISION_LIST_MISMATCH");
            }
            final String oldId = listing.getJSONArray("records").getJSONObject(0)
                    .getString("record_id");
            final JSONObject preview = KnowledgePythonBridge.previewRevision(context,
                    workspace, oldId, replacement);
            if (!preview.getBoolean("read_only")
                    || !preview.getBoolean("requires_human_confirmation")
                    || preview.getJSONArray("options").length() != 1
                    || !preview.getString("journal_head").equals(
                            accepted.getString("journal_head"))) {
                throw new SyntheticMismatch("verdict=REVISION_PREVIEW_MISMATCH");
            }
            final String reading = preview.getJSONArray("options")
                    .getJSONObject(0).getString("reading_id");
            boolean staleRejected = false;
            try {
                KnowledgePythonBridge.reviseDecision(context, workspace, oldId,
                        replacement, reading, "synthetic", preview.getString("statement_hash"),
                        "J:stale-head-for-device-qa");
            } catch (Exception expected) {
                staleRejected = true;
            }
            if (!staleRejected || KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0).getInt("total") != 1) {
                throw new SyntheticMismatch("verdict=REVISION_STALE_HEAD_NOT_REJECTED");
            }
            ensureRunning();
            final JSONObject revised = KnowledgePythonBridge.reviseDecision(context,
                    workspace, oldId, replacement, reading, "synthetic manual correction",
                    preview.getString("statement_hash"), preview.getString("journal_head"));
            final JSONObject active = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            if (!"revise".equals(revised.getString("decision"))
                    || revised.getJSONArray("journal_ids").length() != 1
                    || oldId.equals(revised.getString("new_record_id"))
                    || active.getInt("total") != 1
                    || !revised.getString("new_record_id").equals(active
                            .getJSONArray("records").getJSONObject(0).getString("record_id"))) {
                throw new SyntheticMismatch("verdict=REVISION_COMMIT_MISMATCH");
            }
            boolean replayRejected = false;
            try {
                KnowledgePythonBridge.reviseDecision(context, workspace, oldId,
                        replacement, reading, "again", preview.getString("statement_hash"),
                        revised.getString("journal_head"));
            } catch (Exception expected) {
                replayRejected = true;
            }
            if (!replayRejected || !first.getString("source_hash").equals(
                    KnowledgePythonBridge.preview(context, workspace, relativePath,
                            source, fragment).getString("source_hash"))) {
                throw new SyntheticMismatch("verdict=REVISION_REPLAY_OR_SOURCE_MISMATCH");
            }
            return "syntheticRevisions=1, activeAfterRevise=1, oldObsoleted=true, "
                    + "staleHeadRejected=true, replayRejected=true, "
                    + "sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** One atomic split in a private synthetic journal, with stale/replay protection. */
    private String checkSyntheticSplit() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create split sandbox");
        }
        try {
            ensureRunning();
            final String source = "# Synthetic test\nСтресс приводит к бессоннице.\n";
            final String firstStatement = "Стресс вызывает усталость.";
            final String secondStatement = "Шум вызывает бессонницу.";
            final String path = "synthetic-split.md";
            final String workspace = new File(sandbox, "workspace").getAbsolutePath();
            final String fragment = KnowledgePythonBridge.inspect(context, path, source)
                    .getJSONArray("fragments").getJSONObject(1).getString("id");
            final JSONObject initial = KnowledgePythonBridge.preview(context,
                    workspace, path, source, fragment);
            KnowledgePythonBridge.decide(context, workspace, path, source, fragment,
                    initial.getJSONObject("preview").getJSONArray("options")
                            .getJSONObject(0).getString("reading_id"), "fact",
                    initial.getString("source_hash"), null);
            final JSONObject listing = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            if (listing.getInt("total") != 1) {
                throw new SyntheticMismatch("verdict=SPLIT_INITIAL_LIST_MISMATCH");
            }
            final String old = listing.getJSONArray("records").getJSONObject(0)
                    .getString("record_id");
            final JSONObject preview = KnowledgePythonBridge.previewSplit(context,
                    workspace, old, firstStatement, secondStatement);
            if (!preview.getBoolean("read_only")
                    || !preview.getBoolean("requires_human_confirmation")
                    || preview.getJSONArray("first_options").length() != 1
                    || preview.getJSONArray("second_options").length() != 1) {
                throw new SyntheticMismatch("verdict=SPLIT_PREVIEW_MISMATCH");
            }
            final String firstReading = preview.getJSONArray("first_options")
                    .getJSONObject(0).getString("reading_id");
            final String secondReading = preview.getJSONArray("second_options")
                    .getJSONObject(0).getString("reading_id");
            boolean staleRejected = false;
            try {
                KnowledgePythonBridge.splitDecision(context, workspace, old,
                        firstStatement, secondStatement, firstReading, secondReading,
                        "synthetic", preview.getString("split_hash"), "J:stale-head");
            } catch (Exception expected) {
                staleRejected = true;
            }
            if (!staleRejected || KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0).getInt("total") != 1) {
                throw new SyntheticMismatch("verdict=SPLIT_STALE_HEAD_NOT_REJECTED");
            }
            ensureRunning();
            final JSONObject split = KnowledgePythonBridge.splitDecision(context,
                    workspace, old, firstStatement, secondStatement,
                    firstReading, secondReading, "explicit synthetic split",
                    preview.getString("split_hash"), preview.getString("journal_head"));
            final JSONObject active = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            if (!"split".equals(split.getString("decision"))
                    || split.getJSONArray("journal_ids").length() != 1
                    || split.getJSONArray("new_record_ids").length() != 2
                    || active.getInt("total") != 2) {
                throw new SyntheticMismatch("verdict=SPLIT_COMMIT_MISMATCH");
            }
            boolean replayRejected = false;
            try {
                KnowledgePythonBridge.splitDecision(context, workspace, old,
                        firstStatement, secondStatement, firstReading, secondReading,
                        "repeat", preview.getString("split_hash"), split.getString("journal_head"));
            } catch (Exception expected) {
                replayRejected = true;
            }
            if (!replayRejected || !initial.getString("source_hash").equals(
                    KnowledgePythonBridge.preview(context, workspace, path,
                            source, fragment).getString("source_hash"))) {
                throw new SyntheticMismatch("verdict=SPLIT_REPLAY_OR_SOURCE_MISMATCH");
            }
            return "syntheticSplits=1, activeAfterSplit=2, oldObsoleted=true, "
                    + "atomicJournalEntry=true, staleHeadRejected=true, replayRejected=true, "
                    + "sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Two explicit synthetic records merged into one by a single private journal event. */
    private String checkSyntheticMerge() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) {
            throw new IOException("Could not create merge sandbox");
        }
        try {
            ensureRunning();
            final String workspace = new File(sandbox, "workspace").getAbsolutePath();
            final String firstText = "# Synthetic A\nСтресс приводит к бессоннице.\n";
            final String secondText = "# Synthetic B\nШум вызывает бессонницу.\n";
            final String firstPath = "synthetic-merge-a.md";
            final String secondPath = "synthetic-merge-b.md";
            final String firstFragment = KnowledgePythonBridge.inspect(context, firstPath,
                    firstText).getJSONArray("fragments").getJSONObject(1).getString("id");
            final JSONObject firstPreview = KnowledgePythonBridge.preview(context,
                    workspace, firstPath, firstText, firstFragment);
            final JSONObject accepted = KnowledgePythonBridge.decide(context, workspace,
                    firstPath, firstText, firstFragment,
                    firstPreview.getJSONObject("preview").getJSONArray("options")
                            .getJSONObject(0).getString("reading_id"), "fact",
                    firstPreview.getString("source_hash"), null);
            final String secondFragment = KnowledgePythonBridge.inspect(context, secondPath,
                    secondText).getJSONArray("fragments").getJSONObject(1).getString("id");
            final JSONObject secondPreview = KnowledgePythonBridge.preview(context,
                    workspace, secondPath, secondText, secondFragment);
            KnowledgePythonBridge.decide(context, workspace, secondPath,
                    secondText, secondFragment,
                    secondPreview.getJSONObject("preview").getJSONArray("options")
                            .getJSONObject(0).getString("reading_id"), "fact",
                    secondPreview.getString("source_hash"), accepted.getString("journal_head"));
            final JSONObject listing = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            if (listing.getInt("total") != 2) {
                throw new SyntheticMismatch("verdict=MERGE_INITIAL_LIST_MISMATCH");
            }
            final String firstId = listing.getJSONArray("records")
                    .getJSONObject(0).getString("record_id");
            final String secondId = listing.getJSONArray("records")
                    .getJSONObject(1).getString("record_id");
            final String mergedText = "Кофе вызывает бессонницу.";
            final JSONObject preview = KnowledgePythonBridge.previewMerge(context,
                    workspace, firstId, secondId, mergedText);
            if (!preview.getBoolean("read_only")
                    || !preview.getBoolean("requires_human_confirmation")
                    || preview.getJSONArray("old_summaries").length() != 2
                    || preview.getJSONArray("options").length() != 1) {
                throw new SyntheticMismatch("verdict=MERGE_PREVIEW_MISMATCH");
            }
            final String reading = preview.getJSONArray("options")
                    .getJSONObject(0).getString("reading_id");
            boolean staleRejected = false;
            try {
                KnowledgePythonBridge.mergeDecisions(context, workspace,
                        firstId, secondId, mergedText, reading, "synthetic",
                        preview.getString("statement_hash"), "J:stale-head");
            } catch (Exception expected) {
                staleRejected = true;
            }
            if (!staleRejected || KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0).getInt("total") != 2) {
                throw new SyntheticMismatch("verdict=MERGE_STALE_HEAD_NOT_REJECTED");
            }
            ensureRunning();
            final JSONObject merged = KnowledgePythonBridge.mergeDecisions(context,
                    workspace, firstId, secondId, mergedText, reading,
                    "explicit synthetic merge", preview.getString("statement_hash"),
                    preview.getString("journal_head"));
            final JSONObject remaining = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            if (!"merge".equals(merged.getString("decision"))
                    || merged.getJSONArray("journal_ids").length() != 1
                    || remaining.getInt("total") != 1
                    || !merged.getString("new_record_id").equals(
                            remaining.getJSONArray("records").getJSONObject(0)
                                    .getString("record_id"))) {
                throw new SyntheticMismatch("verdict=MERGE_COMMIT_MISMATCH");
            }
            boolean replayRejected = false;
            try {
                KnowledgePythonBridge.mergeDecisions(context, workspace,
                        firstId, secondId, mergedText, reading, "repeat",
                        preview.getString("statement_hash"), merged.getString("journal_head"));
            } catch (Exception expected) {
                replayRejected = true;
            }
            if (!replayRejected || !firstPreview.getString("source_hash").equals(
                    KnowledgePythonBridge.preview(context, workspace,
                            firstPath, firstText, firstFragment).getString("source_hash"))
                    || !secondPreview.getString("source_hash").equals(
                            KnowledgePythonBridge.preview(context, workspace,
                                    secondPath, secondText, secondFragment)
                                    .getString("source_hash"))) {
                throw new SyntheticMismatch("verdict=MERGE_REPLAY_OR_SOURCE_MISMATCH");
            }
            return "syntheticMerges=1, activeAfterMerge=1, oldObsoleted=2, "
                    + "atomicJournalEntry=true, staleHeadRejected=true, replayRejected=true, "
                    + "sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    /** Two independently read synthetic sources, one bounded, human-only batch event. */
    private String checkSyntheticClaimBatch() throws Exception {
        final File sandbox = new File(context.getCacheDir(),
                "dpks-device-qa-" + UUID.randomUUID());
        if (!sandbox.mkdir()) throw new IOException("Could not create batch sandbox");
        try {
            ensureRunning();
            final String workspace = new File(sandbox, "workspace").getAbsolutePath();
            final String[] paths = {"synthetic-batch-a.md", "synthetic-batch-b.md"};
            final String[] sources = {"# Alpha\nСтресс приводит к бессоннице.\n",
                    "# Beta\nКофе вызывает усталость.\n"};
            final JSONArray selections = new JSONArray();
            for (int i = 0; i < paths.length; i++) {
                final String fragment = KnowledgePythonBridge.inspect(context, paths[i],
                        sources[i]).getJSONArray("fragments").getJSONObject(1).getString("id");
                final JSONObject preview = KnowledgePythonBridge.preview(context, workspace,
                        paths[i], sources[i], fragment);
                final String reading = preview.getJSONObject("preview").getJSONArray("options")
                        .getJSONObject(0).getString("reading_id");
                final JSONObject entry = new JSONObject();
                entry.put("path", paths[i]);
                entry.put("markdown", sources[i]);
                entry.put("fragment_id", fragment);
                entry.put("reading_id", reading);
                selections.put(entry);
            }
            final JSONObject preview = KnowledgePythonBridge.previewClaimBatch(context,
                    workspace, selections.toString());
            if (!preview.getBoolean("read_only")
                    || !preview.getBoolean("requires_human_confirmation")
                    || preview.getJSONArray("items").length() != 2
                    || !sources[0].contains(preview.getJSONArray("items").getJSONObject(0)
                            .getString("source_excerpt"))
                    || preview.getJSONArray("items").getJSONObject(0)
                            .getBoolean("source_truncated")) {
                throw new SyntheticMismatch("verdict=BATCH_PREVIEW_MISMATCH");
            }
            // Fresh opposing claims must not bypass individual review merely
            // because neither assertion appears in the current journal.
            final String opposingSource = "# Opposing\nСтресс не приводит к бессоннице.\n";
            final String opposingPath = "synthetic-batch-opposing.md";
            final String opposingFragment = KnowledgePythonBridge.inspect(context,
                    opposingPath, opposingSource).getJSONArray("fragments")
                    .getJSONObject(1).getString("id");
            final String opposingReading = KnowledgePythonBridge.preview(context, workspace,
                    opposingPath, opposingSource, opposingFragment)
                    .getJSONObject("preview").getJSONArray("options")
                    .getJSONObject(0).getString("reading_id");
            final JSONObject opposingEntry = new JSONObject();
            opposingEntry.put("path", opposingPath);
            opposingEntry.put("markdown", opposingSource);
            opposingEntry.put("fragment_id", opposingFragment);
            opposingEntry.put("reading_id", opposingReading);
            final JSONArray opposingBatch = new JSONArray();
            opposingBatch.put(selections.getJSONObject(0));
            opposingBatch.put(opposingEntry);
            boolean opposingRejected = false;
            try {
                KnowledgePythonBridge.previewClaimBatch(context, workspace,
                        opposingBatch.toString());
            } catch (Exception expected) {
                opposingRejected = true;
            }
            if (!opposingRejected) {
                throw new SyntheticMismatch("verdict=BATCH_OPPOSING_READINGS_ALLOWED");
            }
            boolean staleRejected = false;
            try {
                KnowledgePythonBridge.acceptClaimBatch(context, workspace,
                        selections.toString(), preview.getString("batch_hash"), "J:stale-head");
            } catch (Exception expected) {
                staleRejected = true;
            }
            final JSONObject changed = new JSONObject(selections.getJSONObject(1).toString());
            changed.put("markdown", sources[1] + "\nchanged");
            final JSONArray altered = new JSONArray();
            altered.put(selections.getJSONObject(0));
            altered.put(changed);
            boolean sourceRejected = false;
            try {
                KnowledgePythonBridge.acceptClaimBatch(context, workspace,
                        altered.toString(), preview.getString("batch_hash"), null);
            } catch (Exception expected) {
                sourceRejected = true;
            }
            if (!staleRejected || !sourceRejected
                    || KnowledgePythonBridge.activeDecisions(context, workspace, 0)
                            .getInt("total") != 0) {
                throw new SyntheticMismatch("verdict=BATCH_GUARDS_MISMATCH");
            }
            ensureRunning();
            final JSONObject accepted = KnowledgePythonBridge.acceptClaimBatch(context,
                    workspace, selections.toString(), preview.getString("batch_hash"), null);
            final JSONObject active = KnowledgePythonBridge.activeDecisions(context,
                    workspace, 0);
            boolean unchanged = true;
            for (int i = 0; i < paths.length; i++) {
                final JSONObject original = preview.getJSONArray("items").getJSONObject(i);
                final JSONObject after = KnowledgePythonBridge.preview(context, workspace,
                        paths[i], sources[i], selections.getJSONObject(i).getString("fragment_id"));
                unchanged &= original.getString("source_hash")
                        .equals(after.getString("source_hash"));
            }
            if (!"batch_accept".equals(accepted.getString("decision"))
                    || accepted.getInt("count") != 2
                    || accepted.getJSONArray("journal_ids").length() != 1
                    || active.getInt("total") != 2 || !unchanged) {
                throw new SyntheticMismatch("verdict=BATCH_COMMIT_MISMATCH");
            }
            boolean replayRejected = false;
            try {
                KnowledgePythonBridge.acceptClaimBatch(context, workspace,
                        selections.toString(), preview.getString("batch_hash"), null);
            } catch (Exception expected) {
                replayRejected = true;
            }
            if (!replayRejected) throw new SyntheticMismatch("verdict=BATCH_REPLAY_ALLOWED");
            return "syntheticClaims=2, activeAfterBatch=2, atomicJournalEntry=true, "
                    + "sourceExcerptVerified=true, opposingBundleRejected=true, "
                    + "staleHeadRejected=true, changedSourceRejected=true, replayRejected=true, "
                    + "sourceHashUnchanged=true; synthetic cache only";
        } finally {
            removeSandbox(sandbox);
        }
    }

    private static String quickStatus(final String value) {
        return "ok".equals(value) ? "ok" : "not-ok";
    }

    private static String scopedQuickStatus(final String value) {
        return "unavailable".equals(value) ? "unavailable"
                : "unknown".equals(value) ? "unknown" : quickStatus(value);
    }

    /** Best-effort PSS sample for our own process only, in KiB; never a peak. */
    private static long sampledProcessPssKiB() {
        try {
            final long sample = Debug.getPss();
            return sample > 0 ? sample : -1L;
        } catch (RuntimeException | LinkageError unavailable) {
            return -1L;
        }
    }

    private static String safeMetric(final long value) {
        return value >= 0 ? Long.toString(value) : "unavailable";
    }

    /** Fixed status labels only: never print device-specific diagnostic text. */
    private String sampledThermalStatus() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return "unavailable";
        }
        try {
            final PowerManager manager = (PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            if (manager == null) {
                return "unavailable";
            }
            switch (manager.getCurrentThermalStatus()) {
                case PowerManager.THERMAL_STATUS_NONE: return "none";
                case PowerManager.THERMAL_STATUS_LIGHT: return "light";
                case PowerManager.THERMAL_STATUS_MODERATE: return "moderate";
                case PowerManager.THERMAL_STATUS_SEVERE: return "severe";
                case PowerManager.THERMAL_STATUS_CRITICAL: return "critical";
                case PowerManager.THERMAL_STATUS_EMERGENCY: return "emergency";
                case PowerManager.THERMAL_STATUS_SHUTDOWN: return "shutdown";
                default: return "unavailable";
            }
        } catch (RuntimeException | LinkageError unavailable) {
            return "unavailable";
        }
    }

    /** Power saving mode is environment context, not a battery measurement. */
    private String sampledPowerSaveMode() {
        try {
            final PowerManager manager = (PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            return manager == null ? "unavailable" : manager.isPowerSaveMode() ? "on" : "off";
        } catch (RuntimeException | LinkageError unavailable) {
            return "unavailable";
        }
    }

    /** SQLite version is not user data, but still bound its characters and length. */
    private static String safeVersion(final String version) {
        return version != null && version.matches("[0-9]{1,3}(\\.[0-9]{1,3}){1,3}")
                ? version : "unknown";
    }

    private static void writeFixture(final File destination, final String content) throws IOException {
        try (FileOutputStream out = new FileOutputStream(destination)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] readFixtureBytes(final File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            final byte[] buffer = new byte[1024];
            int count;
            while ((count = in.read(buffer)) >= 0) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    private static byte[] sha256(final File input) throws Exception {
        final MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(input)) {
            final byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, count);
            }
        }
        return digest.digest();
    }

    /** Delete only our freshly created, uniquely named private fixture tree. */
    private static void removeSandbox(final File folder) {
        if (!folder.getName().startsWith("dpks-device-qa-")) {
            return;
        }
        deleteTree(folder);
    }

    private static void deleteTree(final File path) {
        if (path.isDirectory()) {
            final File[] children = path.listFiles();
            if (children != null) {
                for (final File child : children) {
                    deleteTree(child);
                }
            }
        }
        // Ignore cleanup failures; the cache can be cleared by Android later.
        path.delete();
    }

    private void ensureRunning() throws InterruptedIOException {
        if (isCancelled()) {
            throw new InterruptedIOException("Device QA cancelled");
        }
    }

    private boolean isCancelled() {
        return Thread.currentThread().isInterrupted()
                || (cancellation != null && cancellation.isCancelled());
    }

    private void notifyProgress(final String phase, final int done, final int total) {
        if (progress != null) {
            progress.onProgress(phase, done, total);
        }
    }

    private static String safeErrorClass(final Exception failure) {
        // Exception messages/stack traces may contain private absolute paths.
        return failure.getClass().getSimpleName();
    }

    private static String packageVersion(final Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0)
                    .versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            return "unavailable";
        }
    }

    private int batteryPercent() {
        final Intent battery = context.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) {
            return -1;
        }
        final int charge = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        final int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        return charge < 0 || scale <= 0 ? -1 : (int) ((long) charge * 100 / scale);
    }
}
