/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.ActivityManager;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;

import net.gsantner.markor.R;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * MODEL-M1/M2 model shelf and choices. Unknown GGUF/ONNX files are not
 * executed. MODEL-M3 adds a separate opt-in native smoke ONLY for the two
 * known, pinned, fully audited E5 Small bundles in the DPKS preview flavor.
 */
final class KnowledgeModelSettingsDialog {
    interface AccessGuard { boolean allowed(); }
    interface ImportRequest { void pick(KnowledgeModelPolicy.Role role); }
    interface PackageRequest { void pick(KnowledgeModelFiles.Entry entry); }
    interface AuditRequest { void verify(KnowledgeModelFiles.Entry entry); }
    interface PrepareRequest { void prepare(KnowledgeModelFiles.Entry entry); }
    interface SessionRequest { void inspect(KnowledgeModelFiles.Entry entry); }
    interface E5QaRequest { void run(KnowledgeModelFiles.Entry entry); }
    interface E5GraphRequest { void inspect(KnowledgeModelFiles.Entry entry); }
    interface E5BuildRequest { void pick(KnowledgeModelFiles.Entry entry); }
    interface E5FdVerifyRequest { void verify(KnowledgeModelFiles.Entry entry); }
    interface E5LocalSmokeRequest { void run(KnowledgeModelFiles.Entry entry); }
    interface LocalGenerationRequest { void run(KnowledgeModelFiles.Entry entry, int fixture); }
    interface SmokeRequest { void run(); }
    interface FdSmokeRequest { void run(); }
    interface BenchmarkRequest { void run(KnowledgeModelPolicy.Role role); }
    interface DownloadRequest {
        void start(KnowledgeModelPolicy.Role role, String url, String expectedSha256);
    }

    private static final String PREFS = "dpks_local_model_choices_v1";
    private final Context context;
    private final KnowledgeModelFiles files;
    private final KnowledgeModelPackageStore packages;
    private final ImportRequest importer;
    private final PackageRequest packageImporter;
    private final AuditRequest auditor;
    private final PrepareRequest preparer;
    private final SessionRequest sessionInspector;
    private final E5QaRequest e5QaRunner;
    private final E5GraphRequest e5GraphInspector;
    private final E5BuildRequest e5PackageBuilder;
    private final E5FdVerifyRequest e5FdVerifier;
    private final E5LocalSmokeRequest e5LocalSmoke;
    private final E5LocalSmokeRequest e5RetrievalBenchmark;
    private final E5LocalSmokeRequest e5ComparativeBenchmark;
    private final LocalGenerationRequest localGeneration;
    private final SmokeRequest smokeTester;
    private final FdSmokeRequest fdSmokeTester;
    private final BenchmarkRequest benchmarkRunner;
    private final DownloadRequest downloader;
    private final SharedPreferences preferences;
    private SharedPreferences externalPreferences;
    private KnowledgeModelFiles.Entry returnEntry;
    private AccessGuard accessGuard = () -> false;
    private Dialog manager;
    private AlertDialog managerInfo;
    private final List<AlertDialog> childDialogs = new ArrayList<>();
    private int dialogEpoch;
    private KnowledgeModelPolicy.Role currentRole = KnowledgeModelPolicy.Role.EMBEDDING;
    private final List<KnowledgeModelFiles.Entry> visibleEntries = new ArrayList<>();
    private final List<Button> roleActions = new ArrayList<>();
    private ArrayAdapter<String> modelRows;
    private TextView shelfStatus;

    KnowledgeModelSettingsDialog(final Context activity, final KnowledgeModelFiles modelFiles,
                                 final KnowledgeModelPackageStore modelPackages,
                                 final ImportRequest request, final PackageRequest packageRequest,
                                 final DownloadRequest download, final AuditRequest audit,
                                 final PrepareRequest prepare, final SmokeRequest smoke,
                                 final FdSmokeRequest fdSmoke,
                                 final BenchmarkRequest benchmark,
                                 final SessionRequest sessionInspect,
                                 final E5QaRequest e5Qa,
                                 final E5GraphRequest e5Graph,
                                 final E5BuildRequest e5Build,
                                 final E5FdVerifyRequest e5FdVerify,
                                 final E5LocalSmokeRequest localSmoke,
                                 final E5LocalSmokeRequest retrievalBenchmark,
                                 final LocalGenerationRequest generationRequest,
                                 final E5LocalSmokeRequest comparativeBenchmark) {
        context = activity;
        files = modelFiles;
        packages = modelPackages;
        importer = request;
        packageImporter = packageRequest;
        auditor = audit;
        preparer = prepare;
        sessionInspector = sessionInspect;
        e5QaRunner = e5Qa;
        e5GraphInspector = e5Graph;
        e5PackageBuilder = e5Build;
        e5FdVerifier = e5FdVerify;
        e5LocalSmoke = localSmoke;
        e5RetrievalBenchmark = retrievalBenchmark;
        localGeneration = generationRequest;
        e5ComparativeBenchmark = comparativeBenchmark;
        smokeTester = smoke;
        fdSmokeTester = fdSmoke;
        benchmarkRunner = benchmark;
        downloader = download;
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private String roleName(final KnowledgeModelPolicy.Role role) {
        switch (role) {
            case EMBEDDING: return context.getString(R.string.knowledge_models_embeddings);
            case GENERATION: return context.getString(R.string.knowledge_models_generation);
            case RERANKING: return context.getString(R.string.knowledge_models_reranking);
            case PERSONALIZATION: return context.getString(R.string.knowledge_models_personalization);
            default: throw new IllegalArgumentException("Unknown model category");
        }
    }

    void setAccessGuard(final AccessGuard guard) {
        accessGuard = guard;
    }

    /** Same metadata preferences used by the existing per-request API consent flows. */
    void setExternalPreferences(final SharedPreferences values) {
        externalPreferences = values;
    }

    void close() {
        dialogEpoch++;
        final Dialog previous = manager;
        manager = null;
        visibleEntries.clear();
        roleActions.clear();
        modelRows = null;
        shelfStatus = null;
        if (previous != null) previous.dismiss();
        if (managerInfo != null) managerInfo.dismiss();
        for (final AlertDialog child : new ArrayList<>(childDialogs)) child.dismiss();
        childDialogs.clear();
    }

    /** All legacy confirmations are session-bound and closed with the workspace. */
    private AlertDialog.Builder managedBuilder() {
        final int epoch = dialogEpoch;
        return new AlertDialog.Builder(context) {
            private DialogInterface.OnClickListener guarded(final DialogInterface.OnClickListener action) {
                if (action == null) return null;
                return (dialog, which) -> {
                    if (epoch == dialogEpoch && accessGuard.allowed()) action.onClick(dialog, which);
                };
            }

            @Override public AlertDialog.Builder setPositiveButton(final int textId,
                    final DialogInterface.OnClickListener listener) {
                return super.setPositiveButton(textId, guarded(listener));
            }

            @Override public AlertDialog.Builder setNegativeButton(final int textId,
                    final DialogInterface.OnClickListener listener) {
                return super.setNegativeButton(textId, guarded(listener));
            }

            @Override public AlertDialog.Builder setNeutralButton(final int textId,
                    final DialogInterface.OnClickListener listener) {
                return super.setNeutralButton(textId, guarded(listener));
            }

            @Override public AlertDialog.Builder setItems(final CharSequence[] items,
                    final DialogInterface.OnClickListener listener) {
                return super.setItems(items, guarded(listener));
            }

            @Override public AlertDialog show() {
                final AlertDialog dialog = create();
                if (epoch != dialogEpoch || !accessGuard.allowed()) return dialog;
                final Window window = dialog.getWindow();
                if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                childDialogs.add(dialog);
                dialog.setOnDismissListener(dismissed -> childDialogs.remove(dialog));
                dialog.show();
                return dialog;
            }
        };
    }

    void show() {
        if (!accessGuard.allowed()) return;
        if (returnEntry != null && stillInstalled(returnEntry)) {
            showDetails(returnEntry);
        } else {
            showRole(currentRole);
        }
    }

    /** The shelf and all four role choices live in one full-screen workspace.
     * Operations and detail/consent dialogs keep their original handlers. */
    void showRole(final KnowledgeModelPolicy.Role role) {
        if (!accessGuard.allowed()) return;
        close();
        returnEntry = null;
        currentRole = role;
        final Dialog page = new Dialog(context, R.style.Theme_Dpks_Knowledge);
        page.requestWindowFeature(Window.FEATURE_NO_TITLE);
        manager = page;
        final LinearLayout outer = new LinearLayout(context);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(16), dp(8), dp(16), dp(8));
        final LinearLayout titleRow = new LinearLayout(context);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView title = new TextView(context);
        title.setText(R.string.knowledge_models_title);
        title.setTextSize(22);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final Button back = new MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        back.setText(R.string.knowledge_models_back);
        back.setMinHeight(dp(48));
        back.setOnClickListener(view -> close());
        titleRow.addView(back);
        outer.addView(titleRow);

        final ListView list = new ListView(context);
        final LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.VERTICAL);
        final TextView roleLabel = new TextView(context);
        roleLabel.setText(R.string.knowledge_models_role_label);
        header.addView(roleLabel);
        final KnowledgeModelPolicy.Role[] roles = KnowledgeModelPolicy.Role.values();
        final String[] titles = new String[roles.length];
        for (int i = 0; i < roles.length; i++) titles[i] = roleName(roles[i]);
        final Spinner picker = new Spinner(context);
        final ArrayAdapter<String> roleAdapter = new ArrayAdapter<>(context,
                android.R.layout.simple_spinner_item, titles);
        roleAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(roleAdapter);
        picker.setContentDescription(context.getString(R.string.knowledge_models_role_label));
        picker.setMinimumHeight(dp(48));
        picker.setSelection(role.ordinal());
        header.addView(picker, new LinearLayout.LayoutParams(-1, -2));
        final TextView intro = new TextView(context);
        intro.setText(R.string.knowledge_models_four_optional);
        intro.setPadding(0, dp(8), 0, dp(8));
        header.addView(intro);

        roleActions.clear();
        final LinearLayout acquire = new LinearLayout(context);
        acquire.setOrientation(LinearLayout.HORIZONTAL);
        addManagerAction(acquire, R.string.knowledge_models_import,
                () -> importer.pick(currentRole), true);
        addManagerAction(acquire, R.string.knowledge_models_catalog,
                () -> showCatalog(currentRole), true);
        header.addView(acquire);
        final LinearLayout tests = new LinearLayout(context);
        tests.setOrientation(LinearLayout.HORIZONTAL);
        addManagerAction(tests, R.string.knowledge_models_download_url,
                () -> showDownloadPrompt(currentRole), true);
        addManagerAction(tests, R.string.knowledge_models_synthetic_start,
                () -> confirmSyntheticBenchmark(currentRole), true);
        header.addView(tests);
        final LinearLayout advanced = new LinearLayout(context);
        advanced.setOrientation(LinearLayout.HORIZONTAL);
        if (KnowledgeOnnxCpuBackend.available()) {
            addManagerAction(advanced, R.string.knowledge_models_onnx_diagnostics,
                    this::showOnnxDiagnostics, false);
        }
        addManagerAction(advanced, R.string.knowledge_models_manager_info,
                this::showManagerInfo, false);
        header.addView(advanced);
        if (externalPreferences != null) {
            final LinearLayout external = new LinearLayout(context);
            external.setOrientation(LinearLayout.HORIZONTAL);
            addManagerAction(external, R.string.knowledge_models_external_api,
                    this::showExternalApiSettings, false);
            header.addView(external);
        }
        shelfStatus = new TextView(context);
        shelfStatus.setTextSize(14);
        shelfStatus.setPadding(0, dp(8), 0, dp(8));
        shelfStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(shelfStatus);
        list.addHeaderView(header, null, false);
        modelRows = new ArrayAdapter<>(context, android.R.layout.simple_list_item_1,
                new ArrayList<>());
        list.setAdapter(modelRows);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (manager != page || !accessGuard.allowed()) return;
            final int item = position - list.getHeaderViewsCount();
            if (item == 0 && modelRows.getCount() > 0) {
                preferences.edit().remove(currentRole.name()).apply();
                loadRole(currentRole);
            } else if (item > 0 && item <= visibleEntries.size()) {
                final KnowledgeModelFiles.Entry entry = visibleEntries.get(item - 1);
                close();
                showDetails(entry);
            }
        });
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(final AdapterView<?> parent, final View view,
                                                  final int position, final long id) {
                if (manager == page && accessGuard.allowed()
                        && position >= 0 && position < roles.length) loadRole(roles[position]);
            }

            @Override public void onNothingSelected(final AdapterView<?> parent) { }
        });
        outer.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        page.setContentView(outer);
        page.setOnDismissListener(dialog -> {
            if (manager == page) {
                manager = null;
                visibleEntries.clear();
                roleActions.clear();
                modelRows = null;
                shelfStatus = null;
            }
        });
        loadRole(role);
        final Window window = page.getWindow();
        if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        page.show();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private int dp(final int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private void addManagerAction(final LinearLayout row, final int label,
                                  final Runnable action, final boolean requiresShelf) {
        final Button button = new MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(label);
        button.setMinHeight(dp(48));
        button.setOnClickListener(view -> {
            if (!accessGuard.allowed() || manager == null) return;
            close(); // Hub owns progress/cancel and the existing explicit consent dialogs.
            action.run();
        });
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) params.setMarginStart(dp(8));
        row.addView(button, params);
        if (requiresShelf) roleActions.add(button);
    }

    private void loadRole(final KnowledgeModelPolicy.Role role) {
        if (!accessGuard.allowed() || modelRows == null) return;
        currentRole = role;
        visibleEntries.clear();
        modelRows.clear();
        try {
            for (final KnowledgeModelFiles.Entry model : files.installed()) {
                if (model.role == role) visibleEntries.add(model);
            }
        } catch (IOException unavailable) {
            shelfStatus.setText(R.string.knowledge_models_store_failed);
            for (final Button action : roleActions) action.setEnabled(false);
            return;
        }
        for (final Button action : roleActions) action.setEnabled(true);
        final String selected = preferences.getString(role.name(), "");
        modelRows.add((selected.isEmpty() ? "✓ " : "")
                + context.getString(R.string.knowledge_models_disabled));
        for (final KnowledgeModelFiles.Entry model : visibleEntries) {
            modelRows.add((selected.equals(model.sha256) ? "✓ " : "")
                    + model.name + " · " + formatSize(model.bytes));
        }
        shelfStatus.setText(context.getString(R.string.knowledge_models_shelf_count,
                visibleEntries.size()));
    }

    /** Configuration only: no key entry, no requests, no change to per-action consent. */
    private void showExternalApiSettings() {
        if (!accessGuard.allowed() || externalPreferences == null) return;
        managedBuilder()
                .setTitle(R.string.knowledge_models_external_api)
                .setItems(new String[]{
                        context.getString(R.string.knowledge_models_embeddings),
                        context.getString(R.string.knowledge_models_generation)},
                        (dialog, which) -> editExternalApi(which == 0))
                .setNegativeButton(R.string.knowledge_models_back, (dialog, which) -> showRole(currentRole))
                .show();
    }

    private void editExternalApi(final boolean embedding) {
        if (!accessGuard.allowed() || externalPreferences == null) return;
        final String prefix = embedding ? "knowledge_embedding_" : "knowledge_llm_";
        final String endpointKey = prefix + "endpoint";
        final String modelKey = prefix + "model";
        final LinearLayout fields = new LinearLayout(context);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(24), dp(8), dp(24), dp(8));
        final EditText endpoint = new EditText(context);
        endpoint.setSingleLine(true);
        endpoint.setHint(R.string.knowledge_llm_endpoint_hint);
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setText(externalPreferences.getString(endpointKey, ""));
        fields.addView(endpoint);
        final EditText model = new EditText(context);
        model.setSingleLine(true);
        model.setHint(embedding ? R.string.knowledge_embedding_model_hint : R.string.knowledge_llm_model_hint);
        model.setText(externalPreferences.getString(modelKey, ""));
        fields.addView(model);
        managedBuilder()
                .setTitle(embedding ? R.string.knowledge_embedding_settings : R.string.knowledge_llm_settings)
                .setMessage(R.string.knowledge_models_external_info)
                .setView(fields)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> showExternalApiSettings())
                .setNeutralButton(R.string.knowledge_models_external_clear, (dialog, which) ->
                        managedBuilder().setMessage(R.string.knowledge_models_external_clear_confirm)
                                .setPositiveButton(R.string.knowledge_models_external_clear, (confirm, action) -> {
                                    externalPreferences.edit().remove(endpointKey).remove(modelKey).apply();
                                    showExternalApiSettings();
                                })
                                .setNegativeButton(android.R.string.cancel, (confirm, action) -> editExternalApi(embedding))
                                .show())
                .setPositiveButton(R.string.knowledge_models_external_save, (dialog, which) -> {
                    try {
                        final java.net.URL validated = embedding
                                ? KnowledgeEmbeddingClient.endpoint(endpoint.getText().toString())
                                : KnowledgeLlmClient.endpoint(endpoint.getText().toString());
                        final String name = model.getText().toString().trim();
                        if (embedding) KnowledgeEmbeddingClient.modelKey(validated, name);
                        else if (name.isEmpty() || name.length() > 128
                                || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) {
                            throw new IllegalArgumentException("Invalid model");
                        }
                        externalPreferences.edit().putString(endpointKey, validated.toString())
                                .putString(modelKey, name).apply();
                        Toast.makeText(context, R.string.knowledge_models_external_saved, Toast.LENGTH_SHORT).show();
                        showExternalApiSettings();
                    } catch (IllegalArgumentException invalid) {
                        Toast.makeText(context, R.string.knowledge_models_external_invalid, Toast.LENGTH_LONG).show();
                        editExternalApi(embedding);
                    }
                }).show();
    }

    private void showManagerInfo() {
        if (!accessGuard.allowed()) return;
        final AlertDialog info = new AlertDialog.Builder(context)
                .setTitle(R.string.knowledge_models_title)
                .setMessage(R.string.knowledge_models_imported_not_runnable)
                .setPositiveButton(R.string.knowledge_models_back, (dialog, which) -> show())
                .create();
        managerInfo = info;
        info.setOnDismissListener(dialog -> {
            if (managerInfo == info) managerInfo = null;
        });
        info.show();
    }

    private void showOnnxDiagnostics() {
        managedBuilder()
                .setTitle(R.string.knowledge_models_onnx_diagnostics)
                .setItems(new String[]{
                        context.getString(R.string.knowledge_models_onnx_smoke),
                        context.getString(R.string.knowledge_models_onnx_fd_smoke)
                }, (dialog, which) -> {
                    if (which == 0) confirmOnnxSmoke();
                    else if (which == 1) confirmOnnxFdSmoke();
                })
                .setNegativeButton(R.string.knowledge_models_back, (dialog, which) -> show())
                .show();
    }

    private void confirmOnnxFdSmoke() {
        managedBuilder()
                .setTitle(R.string.knowledge_models_onnx_fd_smoke)
                .setMessage(R.string.knowledge_models_onnx_fd_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_onnx_fd_smoke,
                        (dialog, which) -> fdSmokeTester.run())
                .show();
    }

    private void confirmSyntheticBenchmark(final KnowledgeModelPolicy.Role role) {
        managedBuilder()
                .setTitle(roleName(role))
                .setMessage(R.string.knowledge_models_synthetic_warning)
                .setPositiveButton(R.string.knowledge_models_synthetic_confirm,
                        (choice, which) -> benchmarkRunner.run(role))
                .setNegativeButton(R.string.knowledge_models_back,
                        (choice, which) -> showRole(role))
                .show();
    }

    private void showDownloadPrompt(final KnowledgeModelPolicy.Role role) {
        final LinearLayout fields = new LinearLayout(context);
        fields.setOrientation(LinearLayout.VERTICAL);
        final int pad = (int) (20 * context.getResources().getDisplayMetrics().density);
        fields.setPadding(pad, 0, pad, 0);
        final EditText link = new EditText(context);
        link.setSingleLine(true);
        link.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        link.setHint(R.string.knowledge_models_download_url_hint);
        fields.addView(link);
        final EditText hash = new EditText(context);
        hash.setSingleLine(true);
        hash.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hash.setHint(R.string.knowledge_models_download_sha_hint);
        fields.addView(hash);
        managedBuilder()
                .setTitle(R.string.knowledge_models_download_url)
                .setMessage(R.string.knowledge_models_download_url_info)
                .setView(fields)
                .setPositiveButton(R.string.knowledge_models_download_review, (dialog, which) -> {
                    final String url = link.getText().toString().trim();
                    final String digest = hash.getText().toString().trim().toLowerCase(Locale.ROOT);
                    try {
                        final KnowledgeModelDownload.Source source = KnowledgeModelDownload.parseSource(url);
                        if (!digest.isEmpty() && !digest.matches("[0-9a-f]{64}")) {
                            throw new IOException("Invalid checksum");
                        }
                        managedBuilder()
                                .setTitle(R.string.knowledge_models_download_review)
                                .setMessage(context.getString(R.string.knowledge_models_download_confirm,
                                        source.uri.getHost(), source.filename,
                                        digest.isEmpty()
                                                ? context.getString(R.string.knowledge_models_sha_not_provided)
                                                : digest))
                                .setPositiveButton(R.string.knowledge_models_download_confirm_action,
                                        (confirm, button) -> beginTrustedDownload(
                                                role, url, digest, source.filename))
                                .setNegativeButton(android.R.string.cancel, (confirm, button) ->
                                        showRole(role))
                                .show();
                    } catch (IOException invalid) {
                        managedBuilder()
                                .setMessage(R.string.knowledge_models_download_bad_url)
                                .setPositiveButton(android.R.string.ok, (error, button) ->
                                        showDownloadPrompt(role))
                                .show();
                    }
                })
                .setNegativeButton(R.string.knowledge_models_back, (dialog, which) -> showRole(role))
                .show();
    }

    /** A stored partial is only reused by a new explicit user action. */
    private void beginTrustedDownload(final KnowledgeModelPolicy.Role role, final String url,
                                      final String expectedSha, final String filename) {
        if (expectedSha == null || expectedSha.isEmpty()) {
            downloader.start(role, url, ""); // No digest means no resume checkpoint.
            return;
        }
        try {
            final long saved = files.resumeBytes(expectedSha, filename);
            if (saved == 0) {
                downloader.start(role, url, expectedSha);
                return;
            }
            managedBuilder()
                    .setTitle(R.string.knowledge_models_resume_title)
                    .setMessage(context.getString(R.string.knowledge_models_resume_message,
                            filename, formatSize(saved)))
                    .setPositiveButton(R.string.knowledge_models_resume_continue,
                            (dialog, which) -> downloader.start(role, url, expectedSha))
                    .setNeutralButton(R.string.knowledge_models_resume_restart,
                            (dialog, which) -> {
                                try {
                                    files.discardResume(expectedSha, filename);
                                    downloader.start(role, url, expectedSha);
                                } catch (IOException invalid) {
                                    managedBuilder()
                                            .setMessage(R.string.knowledge_models_resume_failed)
                                            .setPositiveButton(android.R.string.ok, null)
                                            .show();
                                }
                            })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } catch (IOException invalid) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_resume_failed)
                    .setPositiveButton(android.R.string.ok, null).show();
        }
    }

    void openMeasuredModel(final KnowledgeModelFiles.Entry entry) {
        if (accessGuard.allowed()) showDetails(entry);
    }

    private String measurementReport(final KnowledgeModelFiles.Entry entry) {
        if (!KnowledgeE5LocalClient.available()
                || KnowledgeModelCatalog.e5Companions(entry.role, entry.sha256).isEmpty()) {
            return context.getString(R.string.knowledge_models_measurement_unsupported);
        }
        try {
            final KnowledgeModelMeasurementStore.Result result = KnowledgeModelMeasurementStore.load(
                    context, entry, packages.installedManifestSha256(entry));
            if (result != null) {
                return context.getString(R.string.knowledge_models_measurement_when,
                        java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(result.measuredAt)))
                        + "\n\n" + context.getString(R.string.knowledge_models_e5_local_smoke_report,
                        result.dimensions, result.loadMs, result.runMs, result.similarity,
                        result.timings, result.pss, result.vmHwm);
            }
        } catch (IOException | RuntimeException unavailable) {
            // Missing or changed package cannot inherit a previous result.
        }
        return context.getString(R.string.knowledge_models_measurement_missing);
    }

    private void showDetails(final KnowledgeModelFiles.Entry entry) {
        showDetails(entry, false);
    }

    private boolean stillInstalled(final KnowledgeModelFiles.Entry entry) {
        try {
            for (final KnowledgeModelFiles.Entry current : files.installed()) {
                if (current.role == entry.role && current.sha256.equals(entry.sha256)
                        && current.bytes == entry.bytes && current.format == entry.format) return true;
            }
        } catch (IOException unavailable) {
            // Fail closed; do not act on stale metadata.
        }
        return false;
    }

    private void showDetails(final KnowledgeModelFiles.Entry entry, final boolean expanded) {
        if (!accessGuard.allowed()) return;
        close();
        currentRole = entry.role;
        if (!stillInstalled(entry)) {
            showRole(entry.role);
            managedBuilder().setMessage(R.string.knowledge_models_store_failed)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        returnEntry = entry;
        final String summary = context.getString(R.string.knowledge_models_details,
                entry.name, formatSize(entry.bytes), entry.bytes, entry.format.name(),
                entry.sha256);
        final KnowledgeModelCatalog.Artifact known =
                KnowledgeModelCatalog.findInstalled(entry.role, entry.sha256);
        final String provenance = known == null ? "" : "\n\n"
                + context.getString(R.string.knowledge_models_catalog_provenance,
                        known.id, known.license, known.sourcePage);
        KnowledgeModelPackageContract.Report packageReport =
                KnowledgeModelPackageContract.inspect(entry);
        KnowledgeModelPackageManifest installed = null;
        boolean packageCorrupt = false;
        try {
            installed = packages.installed(entry);
            if (installed != null) {
                packageReport = KnowledgeModelPackageContract.inspect(entry, installed);
            }
        } catch (IOException invalid) {
            packageCorrupt = true;
        }
        final String packageFiles = packageCorrupt
                ? context.getString(R.string.knowledge_models_package_invalid)
                : installed == null ? context.getString(R.string.knowledge_models_package_none)
                : context.getString(R.string.knowledge_models_package_present,
                        packageReport.companionFileCount, packageReport.assertedRevision,
                        installed.assertedLicense);
        final StringBuilder missing = new StringBuilder();
        for (final KnowledgeModelPackageContract.Requirement requirement : packageReport.missing) {
            missing.append("\n• ").append(packageRequirementName(requirement));
        }
        final String packageSummary = context.getString(R.string.knowledge_models_package_report,
                packageReport.schemaVersion, packageReport.sourceId,
                packageReport.license, packageReport.engineCandidate, missing.toString());
        final String resources = resourceReport(entry, installed);
        final Dialog page = new Dialog(context, R.style.Theme_Dpks_Knowledge);
        page.requestWindowFeature(Window.FEATURE_NO_TITLE);
        manager = page;
        final LinearLayout outer = new LinearLayout(context);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(16), dp(8), dp(16), dp(8));
        final LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        final TextView title = new TextView(context);
        title.setText(entry.name);
        title.setTextSize(20);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        final Button back = new MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        back.setText(R.string.knowledge_models_back);
        back.setMinHeight(dp(48));
        back.setOnClickListener(view -> {
            if (manager == page && accessGuard.allowed()) showRole(entry.role);
        });
        top.addView(back);
        outer.addView(top);
        final ScrollView scroll = new ScrollView(context);
        final LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        addDetailSection(body, R.string.knowledge_models_details_section, summary + provenance);
        final boolean preferred = entry.sha256.equals(preferences.getString(entry.role.name(), ""));
        final Button select = new MaterialButton(context);
        select.setMinHeight(dp(48));
        select.setText(preferred ? R.string.knowledge_models_preferred_now : R.string.knowledge_models_select);
        select.setEnabled(!preferred);
        select.setOnClickListener(view -> {
            if (manager != page || !accessGuard.allowed() || !stillInstalled(entry)) return;
            preferences.edit().putString(entry.role.name(), entry.sha256).apply();
            showDetails(entry, expanded);
        });
        body.addView(select, new LinearLayout.LayoutParams(-1, -2));
        addDetailSection(body, R.string.knowledge_models_package_manage,
                packageFiles + "\n\n" + packageSummary);
        addDetailSection(body, R.string.knowledge_models_resource_section, resources);
        addDetailSection(body, R.string.knowledge_models_measurement_title, measurementReport(entry));
        addDetailSection(body, R.string.knowledge_models_manager_info,
                context.getString(R.string.knowledge_models_imported_not_runnable));
        final LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.VERTICAL);
        final Button disclosure = new MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        disclosure.setMinHeight(dp(48));
        disclosure.setText(expanded ? R.string.knowledge_models_actions_hide : R.string.knowledge_models_actions_show);
        actions.setVisibility(expanded ? View.VISIBLE : View.GONE);
        disclosure.setOnClickListener(view -> {
            if (manager != page || !accessGuard.allowed()) return;
            final boolean open = actions.getVisibility() != View.VISIBLE;
            actions.setVisibility(open ? View.VISIBLE : View.GONE);
            disclosure.setText(open ? R.string.knowledge_models_actions_hide : R.string.knowledge_models_actions_show);
        });
        body.addView(disclosure, new LinearLayout.LayoutParams(-1, -2));
        addPackageActions(actions, page, entry);
        body.addView(actions);
        scroll.addView(body);
        outer.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        page.setContentView(outer);
        page.setOnDismissListener(dialog -> {
            if (manager == page) manager = null;
        });
        page.setOnKeyListener((dialog, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                    && event.getAction() == android.view.KeyEvent.ACTION_UP
                    && manager == page && accessGuard.allowed()) {
                showRole(entry.role);
                return true;
            }
            return false;
        });
        final Window window = page.getWindow();
        if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        page.show();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private void addDetailSection(final LinearLayout body, final int heading, final String content) {
        final TextView label = new TextView(context);
        label.setText(heading);
        label.setTextSize(16);
        label.setTypeface(null, android.graphics.Typeface.BOLD);
        label.setPadding(0, dp(16), 0, dp(4));
        body.addView(label);
        final TextView text = new TextView(context);
        text.setText(content);
        text.setTextIsSelectable(true);
        body.addView(text);
    }

    /** No file scan, inference or model download occurs when opening details. */
    private String resourceReport(final KnowledgeModelFiles.Entry entry,
                                  final KnowledgeModelPackageManifest manifest) {
        try {
            final ActivityManager.MemoryInfo memory = memorySnapshot();
            final long osAvailableRam = memory == null ? 0 : Math.max(0, memory.availMem);
            final KnowledgeModelResourcePlan.Report report = KnowledgeModelResourcePlan.plan(
                    entry, manifest, osAvailableRam, context.getFilesDir().getUsableSpace());
            final String general = context.getString(R.string.knowledge_models_resource_report,
                    formatSize(report.weightBytes), formatSize(report.externalBytes),
                    report.externalFiles, formatSize(report.otherCompanionBytes),
                    formatSize(report.totalDeclaredBytes),
                    report.availableRamBytes == 0
                            ? context.getString(R.string.knowledge_models_container_unknown)
                            : formatSize(report.availableRamBytes),
                    report.freeStorageBytes == 0
                            ? context.getString(R.string.knowledge_models_container_unknown)
                            : formatSize(report.freeStorageBytes),
                    context.getString(resourceGateLabel(report.gate)));
            if (manifest == null || entry.role != KnowledgeModelPolicy.Role.EMBEDDING
                    || entry.format != KnowledgeModelFiles.Format.ONNX_UNVERIFIED
                    || KnowledgeModelCatalog.e5Companions(entry.role, entry.sha256).isEmpty()) {
                return general;
            }
            final KnowledgeE5ResourceEstimate.Plan e5 = KnowledgeE5ResourceEstimate.assess(
                    entry.bytes, report.externalBytes,
                    KnowledgeEmbeddingTensorContract.MAX_SEQUENCE_LENGTH, true,
                    osAvailableRam, memory == null || memory.lowMemory);
            final int status = memory == null || osAvailableRam == 0
                    ? R.string.knowledge_models_e5_resource_unknown
                    : e5.memoryDenied ? R.string.knowledge_models_e5_resource_denied
                    : e5.memoryWarning ? R.string.knowledge_models_e5_resource_warning
                    : R.string.knowledge_models_e5_resource_prefilter;
            return general + "\n\n" + context.getString(
                    R.string.knowledge_models_e5_resource_report,
                    formatSize(e5.estimatedWorkingSetBytes),
                    osAvailableRam == 0
                            ? context.getString(R.string.knowledge_models_container_unknown)
                            : formatSize(osAvailableRam),
                    formatSize(e5.inputTensorBytes), formatSize(e5.hiddenTensorBytes),
                    context.getString(status));
        } catch (IOException | RuntimeException invalid) {
            return context.getString(R.string.knowledge_models_resource_unavailable);
        }
    }

    private static int resourceGateLabel(final KnowledgeModelResourcePlan.Gate gate) {
        switch (gate) {
            case GGUF_BACKEND_PENDING: return R.string.knowledge_models_resource_gguf;
            case MISSING_PACKAGE: return R.string.knowledge_models_resource_no_package;
            case EXTERNAL_DATA_PENDING: return R.string.knowledge_models_resource_external;
            case MODEL_TOO_LARGE: return R.string.knowledge_models_resource_weight_limit;
            case PACKAGE_TOO_LARGE: return R.string.knowledge_models_resource_package_limit;
            case RAM_UNKNOWN: return R.string.knowledge_models_resource_ram_unknown;
            case RAM_TOO_LOW: return R.string.knowledge_models_resource_ram_low;
            case RESOURCES_ONLY_PASSED: return R.string.knowledge_models_resource_prefilter;
            default: throw new IllegalArgumentException("Unknown resource gate");
        }
    }

    private void showPackageActions(final KnowledgeModelFiles.Entry entry) {
        showDetails(entry, true);
    }

    private void addDetailAction(final LinearLayout body, final Dialog page,
                                 final KnowledgeModelFiles.Entry entry, final int label,
                                 final Runnable action) {
        final Button button = new MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(label);
        button.setMinHeight(dp(48));
        button.setOnClickListener(view -> {
            if (manager != page || !accessGuard.allowed() || !stillInstalled(entry)) return;
            close(); // Existing Hub progress/cancellation and explicit consent remain reachable.
            action.run();
        });
        body.addView(button, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addPackageActions(final LinearLayout body, final Dialog page,
                                   final KnowledgeModelFiles.Entry entry) {
        final boolean onnx = entry.format == KnowledgeModelFiles.Format.ONNX_UNVERIFIED;
        final boolean cpuSession = onnx && KnowledgeOnnxCpuBackend.available();
        final boolean e5Qa = cpuSession && entry.role == KnowledgeModelPolicy.Role.EMBEDDING;
        final boolean e5Graph = onnx && entry.role == KnowledgeModelPolicy.Role.EMBEDDING;
        addDetailAction(body, page, entry, R.string.knowledge_models_package_import,
                () -> packageImporter.pick(entry));
        addDetailAction(body, page, entry, R.string.knowledge_models_package_audit,
                () -> auditor.verify(entry));
        if (onnx) addDetailAction(body, page, entry, R.string.knowledge_models_onnx_prepare,
                () -> confirmPrepareOnnx(entry));
        if (cpuSession) addDetailAction(body, page, entry, R.string.knowledge_models_onnx_session,
                () -> confirmOnnxSession(entry));
        if (e5Qa) addDetailAction(body, page, entry, R.string.knowledge_models_e5_qa,
                () -> confirmE5Qa(entry));
        if (e5Graph) addDetailAction(body, page, entry, R.string.knowledge_models_e5_graph,
                () -> confirmE5Graph(entry));
        final boolean knownE5 = !KnowledgeModelCatalog.e5Companions(entry.role, entry.sha256).isEmpty();
        if (knownE5) {
            addDetailAction(body, page, entry, R.string.knowledge_models_e5_companions,
                    () -> showE5Companions(entry));
            addDetailAction(body, page, entry, R.string.knowledge_models_e5_build_package,
                    () -> confirmE5Build(entry));
            if (cpuSession) addDetailAction(body, page, entry, R.string.knowledge_models_e5_fd_verify,
                    () -> confirmE5FdVerify(entry));
            if (KnowledgeE5LocalClient.available()) {
                addDetailAction(body, page, entry, R.string.knowledge_models_e5_local_smoke,
                        () -> confirmLocalE5Run(entry));
                addDetailAction(body, page, entry, R.string.knowledge_models_e5_retrieval,
                        () -> confirmE5RetrievalBenchmark(entry));
                addDetailAction(body, page, entry, R.string.knowledge_models_comparative,
                        () -> confirmComparativeBenchmark(entry));
            }
        }
        if (KnowledgeLocalGenerationClient.available() && KnowledgeLocalGenerationContract.approved(entry)) {
            addDetailAction(body, page, entry, R.string.knowledge_models_generation_experimental,
                    () -> confirmLocalGeneration(entry));
        }
        if (KnowledgeLocalGenerationClient.available() && KnowledgeLocalRerankBenchmark.approved(entry)) {
            addDetailAction(body, page, entry, R.string.knowledge_models_rerank_experimental,
                    () -> confirmLocalRerank(entry));
            addDetailAction(body,page,entry,R.string.knowledge_models_comparative_neural,
                    () -> confirmComparativeNeural(entry));
        }
        addDetailAction(body, page, entry, R.string.knowledge_models_package_help,
                () -> managedBuilder().setMessage(R.string.knowledge_models_package_import_help)
                        .setPositiveButton(android.R.string.ok, (help, which) ->
                                showPackageActions(entry)).show());
        addDetailAction(body, page, entry, R.string.knowledge_models_package_remove,
                () -> confirmRemovePackage(entry));
        addDetailAction(body, page, entry, R.string.knowledge_models_delete,
                () -> confirmDelete(entry));
    }

    private void confirmLocalGeneration(final KnowledgeModelFiles.Entry entry) {
        managedBuilder().setTitle(R.string.knowledge_models_generation_experimental)
                .setMessage(R.string.knowledge_models_generation_experimental_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_generation_choose, (d, w) -> {
                    if (!stillInstalled(entry)) return;
                    managedBuilder().setTitle(R.string.knowledge_models_generation_choose)
                            .setItems(new String[]{
                                    context.getString(R.string.knowledge_models_generation_case_en),
                                    context.getString(R.string.knowledge_models_generation_case_ru),
                                    context.getString(R.string.knowledge_models_generation_case_unknown),
                                    context.getString(R.string.knowledge_models_generation_case_injection)},
                                    (choice, index) -> localGeneration.run(entry, index))
                            .setNegativeButton(android.R.string.cancel, null).show();
                }).show();
    }

    private void confirmComparativeNeural(final KnowledgeModelFiles.Entry entry) {
        managedBuilder().setTitle(R.string.knowledge_models_comparative_neural)
                .setMessage(R.string.knowledge_models_comparative_neural_warning)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.knowledge_models_comparative_neural,(d,w)->{
                    if(stillInstalled(entry))localGeneration.run(entry,KnowledgeComparativeNeural.REQUEST_FIXTURE);
                }).show();
    }

    private void confirmLocalRerank(final KnowledgeModelFiles.Entry entry) {
        managedBuilder().setTitle(R.string.knowledge_models_rerank_experimental)
                .setMessage(R.string.knowledge_models_rerank_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_rerank_experimental, (d, w) -> {
                    if (stillInstalled(entry))
                        localGeneration.run(entry, KnowledgeLocalRerankBenchmark.REQUEST_FIXTURE);
                }).show();
    }

    /** Exact real weights only, opt-in synthetic text, no vault or indexing. */
    private void confirmLocalE5Run(final KnowledgeModelFiles.Entry entry) {
        try {
            if (packages.installed(entry) == null) throw new IOException("Missing package");
        } catch (IOException unavailable) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_onnx_session_requires_package)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        managedBuilder()
                .setTitle(R.string.knowledge_models_e5_local_smoke)
                .setMessage(R.string.knowledge_models_e5_local_smoke_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_e5_local_smoke,
                        (dialog, which) -> e5LocalSmoke.run(entry))
                .show();
    }

    private void confirmComparativeBenchmark(final KnowledgeModelFiles.Entry entry) {
        try {
            if (packages.installed(entry) == null) throw new IOException("Missing package");
        } catch (IOException unavailable) {
            managedBuilder().setMessage(R.string.knowledge_models_onnx_session_requires_package)
                    .setPositiveButton(android.R.string.ok,null).show();
            return;
        }
        managedBuilder().setTitle(R.string.knowledge_models_comparative)
                .setMessage(R.string.knowledge_models_comparative_warning)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.knowledge_models_comparative,
                        (dialog,which)->e5ComparativeBenchmark.run(entry)).show();
    }

    private void confirmE5RetrievalBenchmark(final KnowledgeModelFiles.Entry entry) {
        try {
            if (packages.installed(entry) == null) throw new IOException("Missing package");
        } catch (IOException unavailable) {
            managedBuilder().setMessage(R.string.knowledge_models_onnx_session_requires_package)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        managedBuilder().setTitle(R.string.knowledge_models_e5_retrieval)
                .setMessage(R.string.knowledge_models_e5_retrieval_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_e5_retrieval,
                        (dialog, which) -> e5RetrievalBenchmark.run(entry)).show();
    }

    /** The verify-only FD route requires its own consent before any weight IO. */
    private void confirmE5FdVerify(final KnowledgeModelFiles.Entry entry) {
        try {
            // A manifest lookup is cheap. The full byte-level audit runs only
            // after the user confirms, in the sender thread.
            if (packages.installed(entry) == null) throw new IOException("No E5 package");
        } catch (IOException invalid) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_onnx_session_requires_package)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        managedBuilder()
                .setTitle(R.string.knowledge_models_e5_fd_verify)
                .setMessage(R.string.knowledge_models_e5_fd_verify_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_e5_fd_verify,
                        (dialog, which) -> e5FdVerifier.verify(entry))
                .show();
    }

    /** Three explicit SAF documents; no implicit download or model execution. */
    private void confirmE5Build(final KnowledgeModelFiles.Entry entry) {
        try {
            if (packages.installed(entry) != null) {
                managedBuilder()
                        .setMessage(R.string.knowledge_models_e5_package_exists)
                        .setPositiveButton(android.R.string.ok, null).show();
                return;
            }
        } catch (IOException damaged) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_package_invalid)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        managedBuilder()
                .setTitle(R.string.knowledge_models_e5_build_package)
                .setMessage(R.string.knowledge_models_e5_build_warning)
                .setPositiveButton(R.string.knowledge_models_e5_build_package,
                        (dialog, which) -> e5PackageBuilder.pick(entry))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Purely manual browser guidance; no HTTP request or background job here. */
    private void showE5Companions(final KnowledgeModelFiles.Entry entry) {
        final List<KnowledgeModelCatalog.Companion> companions =
                KnowledgeModelCatalog.e5Companions(entry.role, entry.sha256);
        if (companions.isEmpty()) return;
        final String[] names = new String[companions.size()];
        for (int i = 0; i < names.length; i++) names[i] = companions.get(i).filename;
        managedBuilder()
                .setTitle(R.string.knowledge_models_e5_companions)
                .setMessage(R.string.knowledge_models_e5_companions_help)
                .setItems(names, (dialog, which) ->
                        showE5CompanionDetails(entry, companions.get(which)))
                .setNegativeButton(R.string.knowledge_models_back,
                        (dialog, which) -> showPackageActions(entry))
                .show();
    }

    private void showE5CompanionDetails(final KnowledgeModelFiles.Entry entry,
                                        final KnowledgeModelCatalog.Companion companion) {
        managedBuilder()
                .setTitle(companion.filename)
                .setMessage(context.getString(R.string.knowledge_models_e5_companion_details,
                        companion.sourcePage, companion.expectedSha256))
                .setPositiveButton(R.string.knowledge_models_catalog_open_source,
                        (dialog, which) -> {
                            try {
                                context.startActivity(new Intent(Intent.ACTION_VIEW,
                                        Uri.parse(companion.sourcePage)));
                            } catch (RuntimeException unavailable) {
                                managedBuilder()
                                        .setMessage(R.string.knowledge_models_no_browser)
                                        .setPositiveButton(android.R.string.ok, null).show();
                            }
                        })
                .setNeutralButton(R.string.knowledge_models_e5_copy_sha,
                        (dialog, which) -> {
                            final ClipboardManager clipboard = (ClipboardManager)
                                    context.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(ClipData.newPlainText(
                                        "E5 SHA-256", companion.expectedSha256));
                                Toast.makeText(context, R.string.knowledge_models_e5_sha_copied,
                                        Toast.LENGTH_SHORT).show();
                            }
                        })
                .setNegativeButton(R.string.knowledge_models_back,
                        (dialog, which) -> showE5Companions(entry))
                .show();
    }

    private void confirmE5Qa(final KnowledgeModelFiles.Entry entry) {
        try {
            // Lightweight manifest lookup only. Hashing and native loading are
            // deferred to the user-approved background task.
            packages.e5Tokenizer(entry);
        } catch (IOException invalid) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_e5_qa_missing)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        managedBuilder()
                .setTitle(R.string.knowledge_models_e5_qa)
                .setMessage(R.string.knowledge_models_e5_qa_warning)
                .setPositiveButton(R.string.knowledge_models_e5_qa,
                        (dialog, which) -> e5QaRunner.run(entry))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmE5Graph(final KnowledgeModelFiles.Entry entry) {
        try {
            // The synchronous UI path only checks the installed package identity.
            // The user-approved background action rehashes every byte.
            packages.e5Tokenizer(entry);
        } catch (IOException invalid) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_e5_qa_missing)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        managedBuilder()
                .setTitle(R.string.knowledge_models_e5_graph)
                .setMessage(R.string.knowledge_models_e5_graph_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_e5_graph,
                        (dialog, which) -> e5GraphInspector.inspect(entry))
                .show();
    }

    private void confirmOnnxSmoke() {
        managedBuilder()
                .setTitle(R.string.knowledge_models_onnx_smoke)
                .setMessage(R.string.knowledge_models_onnx_smoke_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_onnx_smoke,
                        (dialog, which) -> smokeTester.run())
                .show();
    }

    private void confirmOnnxSession(final KnowledgeModelFiles.Entry entry) {
        try {
            if (packages.installed(entry) == null) {
                managedBuilder()
                        .setMessage(R.string.knowledge_models_onnx_session_requires_package)
                        .setPositiveButton(android.R.string.ok, null).show();
                return;
            }
        } catch (IOException invalid) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_onnx_session_requires_package)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        managedBuilder()
                .setTitle(R.string.knowledge_models_onnx_session)
                .setMessage(context.getString(R.string.knowledge_models_onnx_session_warning,
                        entry.name, formatSize(entry.bytes)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.knowledge_models_onnx_session,
                        (dialog, which) -> sessionInspector.inspect(entry))
                .show();
    }

    private void confirmPrepareOnnx(final KnowledgeModelFiles.Entry entry) {
        try {
            final KnowledgeModelPackageManifest manifest = packages.installed(entry);
            if (manifest == null) throw new IOException("No installed package");
            long bytes = entry.bytes;
            for (final KnowledgeModelPackageManifest.Component part : manifest.components) {
                if (part.kind == KnowledgeModelPackageManifest.Kind.WEIGHTS) continue;
                bytes = Math.addExact(bytes, part.bytes);
            }
            final String required = formatSize(bytes);
            final String available = formatSize(context.getCacheDir().getUsableSpace());
            managedBuilder()
                    .setTitle(R.string.knowledge_models_onnx_prepare)
                    .setMessage(context.getString(R.string.knowledge_models_onnx_prepare_warning,
                            required, available))
                    .setNegativeButton(android.R.string.cancel, (dialog, which) ->
                            showPackageActions(entry))
                    .setPositiveButton(R.string.knowledge_models_onnx_prepare,
                            (dialog, which) -> preparer.prepare(entry))
                    .show();
        } catch (IOException | ArithmeticException invalid) {
            managedBuilder()
                    .setMessage(R.string.knowledge_models_package_invalid)
                    .setPositiveButton(android.R.string.ok, null).show();
        }
    }

    private void confirmRemovePackage(final KnowledgeModelFiles.Entry entry) {
        managedBuilder()
                .setTitle(R.string.knowledge_models_package_remove)
                .setMessage(R.string.knowledge_models_package_remove_warning)
                .setNegativeButton(android.R.string.cancel, (dialog, which) ->
                        showPackageActions(entry))
                .setPositiveButton(R.string.knowledge_models_package_remove, (dialog, which) -> {
                    if (!stillInstalled(entry)) return;
                    try {
                        packages.forget(entry);
                        KnowledgeModelMeasurementStore.forget(context, entry);
                        showDetails(entry);
                    } catch (IOException invalid) {
                        managedBuilder()
                                .setMessage(R.string.knowledge_models_package_invalid)
                                .setPositiveButton(android.R.string.ok, null).show();
                    }
                }).show();
    }

    private String packageRequirementName(final KnowledgeModelPackageContract.Requirement item) {
        switch (item) {
            case PINNED_REVISION: return context.getString(R.string.knowledge_models_req_revision);
            case LICENSE_REVIEW: return context.getString(R.string.knowledge_models_req_license);
            case TOKENIZER: return context.getString(R.string.knowledge_models_req_tokenizer);
            case MODEL_CONFIG: return context.getString(R.string.knowledge_models_req_config);
            case CHAT_TEMPLATE: return context.getString(R.string.knowledge_models_req_chat);
            case EMBEDDING_POOLING: return context.getString(R.string.knowledge_models_req_pooling);
            case RERANKER_SCORE: return context.getString(R.string.knowledge_models_req_reranker);
            case FEATURE_LABEL_SCHEMA: return context.getString(R.string.knowledge_models_req_features);
            case VALIDATED_ANDROID_BACKEND: return context.getString(R.string.knowledge_models_req_backend);
            case UNSUPPORTED_ROLE_FORMAT: return context.getString(R.string.knowledge_models_req_format);
            default: throw new IllegalArgumentException("Unknown package requirement");
        }
    }

    private void confirmDelete(final KnowledgeModelFiles.Entry entry) {
        managedBuilder()
                .setTitle(R.string.knowledge_models_delete)
                .setMessage(R.string.knowledge_models_delete_warning)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> showDetails(entry))
                .setPositiveButton(R.string.knowledge_models_delete, (dialog, which) -> {
                    if (!stillInstalled(entry)) return;
                    try {
                        if (files.delete(entry)) {
                            KnowledgeModelMeasurementStore.forget(context, entry);
                            if (entry.sha256.equals(preferences.getString(entry.role.name(), ""))) {
                                preferences.edit().remove(entry.role.name()).apply();
                            }
                        }
                        showRole(entry.role);
                    } catch (IOException error) {
                        managedBuilder()
                                .setMessage(R.string.knowledge_models_delete_failed)
                                .setPositiveButton(android.R.string.ok, null).show();
                    }
                })
                .show();
    }

    private void showCatalog(final KnowledgeModelPolicy.Role role) {
        final List<KnowledgeModelComparison.Row> compared;
        final List<KnowledgeModelCatalog.Artifact> curated = KnowledgeModelCatalog.forRole(role);
        final long freeBytes = context.getFilesDir().getUsableSpace();
        final ActivityManager.MemoryInfo memory = memorySnapshot();
        final long availableRam = memory == null ? 0 : Math.max(0, memory.availMem);
        try {
            compared = KnowledgeModelComparison.forRole(role, files.installed(),
                    preferences.getString(role.name(), ""), freeBytes, availableRam);
        } catch (IOException unavailable) {
            managedBuilder().setMessage(R.string.knowledge_models_store_failed)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        final List<KnowledgeModelPolicy.Candidate> candidates =
                KnowledgeModelPolicy.candidates(role);
        final int compareOffset = compared.isEmpty() ? 0 : 1;
        final String[] labels = new String[compareOffset + curated.size() + candidates.size()];
        if (compareOffset == 1) labels[0] = context.getString(R.string.knowledge_models_compare);
        for (int i = 0; i < curated.size(); i++) {
            final KnowledgeModelComparison.Row row = compared.get(i);
            labels[compareOffset + i] = (row.installed
                    ? context.getString(R.string.knowledge_models_catalog_installed_prefix) + " " : "")
                    + context.getString(R.string.knowledge_models_catalog_file_label,
                    row.artifact.title, row.artifact.approximateMegabytes);
        }
        for (int i = 0; i < candidates.size(); i++) {
            final KnowledgeModelPolicy.Candidate candidate = candidates.get(i);
            labels[compareOffset + curated.size() + i] = candidate.label + " · " + candidate.note;
        }
        managedBuilder()
                .setTitle(R.string.knowledge_models_catalog)
                .setMessage(R.string.knowledge_models_catalog_info)
                .setItems(labels, (dialog, which) -> {
                    if (compareOffset == 1 && which == 0) {
                        showComparison(role, compared, freeBytes, availableRam, memory);
                        return;
                    }
                    final int index = which - compareOffset;
                    if (index < curated.size()) {
                        showArtifact(compared.get(index));
                        return;
                    }
                    final String url = candidates.get(index - curated.size()).url;
                    if (!url.isEmpty()) {
                        try {
                            context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                        } catch (RuntimeException unavailable) {
                            managedBuilder()
                                    .setMessage(R.string.knowledge_models_no_browser)
                                    .setPositiveButton(android.R.string.ok, null).show();
                        }
                    } else {
                        managedBuilder()
                                .setMessage(R.string.knowledge_models_personalizer_pending)
                                .setPositiveButton(android.R.string.ok, null).show();
                    }
                })
                .setNegativeButton(R.string.knowledge_models_back, (dialog, which) -> showRole(role))
                .show();
    }

    private ActivityManager.MemoryInfo memorySnapshot() {
        try {
            final ActivityManager manager = (ActivityManager)
                    context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) return null;
            final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
            manager.getMemoryInfo(memory);
            return memory;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private String storageComparison(final KnowledgeModelComparison.Storage status) {
        switch (status) {
            case INSTALLED: return context.getString(R.string.knowledge_models_compare_installed);
            case ESTIMATED_FITS: return context.getString(R.string.knowledge_models_compare_fits);
            case MAY_NOT_FIT: return context.getString(R.string.knowledge_models_compare_low);
            case UNKNOWN: return context.getString(R.string.knowledge_models_compare_unknown);
            default: throw new IllegalArgumentException("Unknown model storage comparison");
        }
    }

    private String ramComparison(final KnowledgeModelComparison.Row row) {
        switch (row.ram) {
            case WEIGHT_ABOVE_SNAPSHOT:
                return context.getString(R.string.knowledge_models_compare_ram_over,
                        row.weightPercentOfAvailableRam);
            case WEIGHT_WITHIN_SNAPSHOT:
                return context.getString(R.string.knowledge_models_compare_ram_within,
                        row.weightPercentOfAvailableRam);
            case UNKNOWN: return context.getString(R.string.knowledge_models_compare_ram_unknown);
            default: throw new IllegalArgumentException("Unknown model RAM comparison");
        }
    }

    private void showComparison(final KnowledgeModelPolicy.Role role,
                                final List<KnowledgeModelComparison.Row> artifacts,
                                final long freeBytes, final long availableRam,
                                final ActivityManager.MemoryInfo memory) {
        final StringBuilder report = new StringBuilder(context.getString(
                R.string.knowledge_models_compare_intro,
                freeBytes <= 0 ? context.getString(R.string.knowledge_models_space_unknown)
                        : formatSize(freeBytes),
                availableRam <= 0 ? context.getString(R.string.knowledge_models_space_unknown)
                        : formatSize(availableRam)));
        for (final KnowledgeModelComparison.Row row : artifacts) {
            report.append("\n\n").append(context.getString(R.string.knowledge_models_compare_row,
                    row.title
                            + (row.preferred ? context.getString(R.string.knowledge_models_compare_preferred) : ""),
                    formatSize(row.weightBytes), storageComparison(row.storage), ramComparison(row)));
            final String e5Estimate = row.installed ? ""
                    : curatedE5ResourceReport(row.artifact, memory);
            if (!e5Estimate.isEmpty()) report.append("\n").append(e5Estimate);
        }
        managedBuilder()
                .setTitle(roleName(role))
                .setMessage(report.toString())
                .setPositiveButton(R.string.knowledge_models_back,
                        (dialog, which) -> showCatalog(role))
                .show();
    }

    private void showArtifact(final KnowledgeModelComparison.Row row) {
        final KnowledgeModelCatalog.Artifact artifact = row.artifact;
        final long freeBytes = context.getFilesDir().getUsableSpace();
        final boolean lowSpace = row.storage == KnowledgeModelComparison.Storage.MAY_NOT_FIT;
        final String e5Estimate = row.installed ? ""
                : curatedE5ResourceReport(artifact, memorySnapshot());
        final String message = context.getString(R.string.knowledge_models_catalog_artifact_details,
                artifact.id, artifact.approximateMegabytes, artifact.license,
                artifact.sourcePage, artifact.expectedSha256,
                freeBytes <= 0 ? context.getString(R.string.knowledge_models_space_unknown)
                        : formatSize(freeBytes))
                + "\n\n" + context.getString(R.string.knowledge_models_compare_row,
                        artifact.title, formatSize(row.weightBytes),
                        storageComparison(row.storage), ramComparison(row))
                + (lowSpace ? "\n\n" + context.getString(R.string.knowledge_models_space_warning) : "")
                + (e5Estimate.isEmpty() ? "" : "\n\n" + e5Estimate)
                + "\n\n" + context.getString(R.string.knowledge_models_imported_not_runnable);
        final AlertDialog.Builder builder = managedBuilder()
                .setTitle(artifact.title)
                .setMessage(message);
        if (row.installedEntry != null) {
            builder.setPositiveButton(R.string.knowledge_models_compare_manage_installed,
                    (choice, which) -> showDetails(row.installedEntry));
        } else {
            builder.setPositiveButton(R.string.knowledge_models_download_confirm_action,
                    (choice, which) -> beginTrustedDownload(artifact.role,
                            artifact.downloadUrl, artifact.expectedSha256, artifact.filename));
        }
        builder
                .setNeutralButton(R.string.knowledge_models_catalog_open_source,
                        (dialog, which) -> {
                            try {
                                context.startActivity(new Intent(Intent.ACTION_VIEW,
                                        Uri.parse(artifact.sourcePage)));
                            } catch (RuntimeException unavailable) {
                                managedBuilder()
                                        .setMessage(R.string.knowledge_models_no_browser)
                                        .setPositiveButton(android.R.string.ok, null).show();
                            }
                        })
                .setNegativeButton(R.string.knowledge_models_back,
                        (dialog, which) -> showCatalog(artifact.role))
                .show();
    }

    static String formatSize(final long bytes) {
        return String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0);
    }

    /** Display-only estimate for known E5 catalog variants, even before import. */
    private String curatedE5ResourceReport(final KnowledgeModelCatalog.Artifact artifact,
                                           final ActivityManager.MemoryInfo memory) {
        final long ram = memory == null ? 0 : Math.max(0, memory.availMem);
        final KnowledgeE5ResourceEstimate.Plan plan =
                KnowledgeE5ResourceEstimate.assessCurated(
                        artifact, ram, memory == null || memory.lowMemory);
        if (plan == null) return "";
        final int status = memory == null || ram == 0
                ? R.string.knowledge_models_e5_resource_unknown
                : plan.memoryDenied ? R.string.knowledge_models_e5_resource_denied
                : plan.memoryWarning ? R.string.knowledge_models_e5_resource_warning
                : R.string.knowledge_models_e5_resource_prefilter;
        return context.getString(R.string.knowledge_models_e5_catalog_resource_report,
                formatSize(plan.estimatedWorkingSetBytes),
                ram == 0 ? context.getString(R.string.knowledge_models_container_unknown)
                        : formatSize(ram), context.getString(status));
    }
}
