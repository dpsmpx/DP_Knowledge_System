"""Redesign V1: count actual primary controls and verify menu routing and color roles."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
A = "{http://schemas.android.com/apk/res/android}"


def xml(path):
    return ET.parse(ROOT / path).getroot()


def ids(root):
    return [element.get(A + "id", "").removeprefix("@+id/") for element in root.iter()]


def luminance(value):
    rgb = [int(value[i:i+2], 16) / 255 for i in (1, 3, 5)]
    linear = [v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4 for v in rgb]
    return sum(a * b for a, b in zip(linear, (.2126, .7152, .0722)))


class RedesignTests(unittest.TestCase):
    def test_primary_action_budgets_and_single_menu_ownership(self):
        hub = xml("res/layout/knowledge__activity.xml")
        editor = xml("res/layout/knowledge__document_activity.xml")
        count = lambda root: sum(e.tag.endswith(".MaterialButton") for e in root.iter())
        self.assertEqual(24, count(hub))
        self.assertEqual(7, count(editor))
        java = ROOT / "java/net/gsantner/markor/knowledge"
        for root, name, file, routes in (
            (hub, "knowledge_decision_tools", "KnowledgeHubActivity.java", {
                "knowledge_entity_matching": "new KnowledgeEntityReviewDialog",
                "knowledge_source_lineage": "new KnowledgeSourceReviewDialog",
                "knowledge_source_assessment": "new KnowledgeSourceAssessmentDialog",
                "knowledge_version_reviews": "new KnowledgeVersionReviewDialog",
                "knowledge_policy_registry": "new KnowledgePolicyRegistryDialog",
            }),
            (hub, "knowledge_library_query", "KnowledgeHubActivity.java", {
                "knowledge_ask": "promptKnowledgeQuery()",
                "knowledge_llm_ask": "promptLlmQuestion()",
                "knowledge_semantic_search": "promptSemanticQuestion()",
                "knowledge_personalization": "new KnowledgePersonalizationDialog(this, notebook, worker).show()",
            }),
            (hub, "knowledge_journal_tools", "KnowledgeHubActivity.java", {
                "knowledge_daily_backup": "showDailyBackup()",
                "knowledge_backup_export": "requestJournalExport()",
                "knowledge_backup_import": "requestJournalImport()",
                "knowledge_backup_recovery": "requestJournalRecovery()",
                "knowledge_data_settings_transfer": "new Intent(this, KnowledgeSettingsTransferActivity.class)",
                "knowledge_data_full_migration": "new Intent(this, KnowledgeMigrationActivity.class)",
                "knowledge_data_updates": "new Intent(this, KnowledgeAppUpdateActivity.class)",
            }),
            (editor, "knowledge_editor_tools", "KnowledgeDocumentActivity.java", {
                "knowledge_editor_inspect": "inspectDocument()",
                "knowledge_editor_review_selection": "reviewSelection()",
                "knowledge_editor_source_inspector": "inspectSourceKnowledge()",
                "knowledge_editor_highlights": "toggleEditorHighlights()",
                "knowledge_editor_backlinks": "showBacklinks()",
            }),
        ):
            anchor = [e for e in root.iter() if e.get(A + "id") == "@+id/" + name]
            self.assertEqual(1, len(anchor))
            self.assertEqual("48dp", anchor[0].get(A + "minHeight"))
            self.assertEqual(set(routes), set(ids(xml("res/menu/" + name + ".xml"))) - {""})
            source = (java / file).read_text()
            self.assertIn("inflate(R.menu." + name, source)
            for action, handler in routes.items():
                self.assertNotIn(action, ids(root))
                self.assertNotIn("findViewById(R.id." + action + ")", source)
                self.assertRegex(source, r"if \(id == R\.id\." + action + r"\)[\s\S]{0,180}"
                                 + re.escape(handler))
        self.assertNotIn("knowledge_editor_context", ids(editor))
        self.assertIn("knowledge_editor_context_expand", ids(editor))
        self.assertIn("knowledge_library_relations", ids(hub))
        self.assertIn("knowledge_process_jump_qa", ids(hub))
        fragment = (java.parent / "activity/DocumentEditAndViewFragment.java").read_text()
        self.assertIn("!dpksEditor && isText", fragment)
        self.assertIn("_saveMenuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)", fragment)
        self.assertIn("saveDocument(true)", fragment)
        self.assertIn("saveDocument(false)", (java / "KnowledgeDocumentActivity.java").read_text())

    def test_process_actions_and_automation_have_distinct_owners(self):
        hub = xml("res/layout/knowledge__activity.xml")
        pages = {name: next(e for e in hub.iter() if e.get(A + "id") == "@+id/knowledge_page_" + name)
                 for name in ("decisions", "processes", "manage")}
        for name in ("knowledge_bulk_auto", "knowledge_background_auto",
                     "knowledge_background_notifications", "knowledge_journal_tools"):
            self.assertIn(name, ids(pages["manage"]))
            self.assertNotIn(name, ids(pages["processes"]))
        for name in ("knowledge_full_audit", "knowledge_diagnostics", "knowledge_background_now",
                     "knowledge_background_status", "knowledge_bulk_status",
                     "knowledge_embedding_build", "knowledge_qa_run_all"):
            self.assertIn(name, ids(pages["processes"]))
            self.assertNotIn(name, ids(pages["manage"]))
        self.assertNotIn("knowledge_active_decisions", ids(hub))
        source = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        self.assertIn('"pending", "active", "facts"', source)
        self.assertIn("R.string.knowledge_decisions_active", source)
        self.assertIn("decisionCategory = category;", source)
        self.assertIn("semantic_analysis_on_refresh", source)
        self.assertIn("KnowledgeBackgroundScheduler.setEnabled(this, true)", source)
        self.assertIn("requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}", source)

    def test_color_pairs_and_theme_roles(self):
        pairs = [("primary", "on_primary"), ("primary_container", "on_primary_container"),
                 ("secondary", "on_secondary"), ("secondary_container", "on_secondary_container"),
                 ("tertiary", "on_tertiary"), ("tertiary_container", "on_tertiary_container"),
                 ("surface", "on_surface"), ("surface", "on_surface_variant"),
                 ("surface_container", "on_surface"), ("surface_container_high", "on_surface"),
                 ("surface_variant", "on_surface_variant"),
                 ("error", "on_error"), ("error_container", "on_error_container")]
        theme = xml("res/values/knowledge_styles.xml").find("style")
        values = {e.text for e in theme}
        palettes = []
        for folder in ("values", "values-night"):
            colors = {e.get("name").removeprefix("dpks_"): e.text
                      for e in xml("res/" + folder + "/dpks_colors.xml")}
            palettes.append(set(colors))
            for bg, fg in pairs:
                a, b = sorted([luminance(colors[bg]), luminance(colors[fg])])
                self.assertGreaterEqual((b + .05) / (a + .05), 4.5, (folder, bg, fg))
            for role in colors:
                self.assertIn("@color/dpks_" + role, values)
        self.assertEqual(palettes[0], palettes[1])
        nav = xml("res/menu/knowledge_navigation.xml")
        nav_icons = [item.get(A + "icon") for item in nav]
        self.assertEqual(4, len(set(nav_icons)))
        for icon in nav_icons:
            self.assertTrue(icon.startswith("@drawable/ic_dpks_nav_"))
            xml("res/drawable/" + icon.removeprefix("@drawable/") + ".xml")


    def test_book_reader_controls_consolidated_without_losing_routes(self):
        source = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeBooksActivity.java").read_text()
        reader = source.split("        reader = column();", 1)[1].split(
            "        collectionResults = column();", 1)[0]
        self.assertIn("this::resumeReading", reader)
        self.assertIn("this::showReaderTools", reader)
        self.assertIn("showSearchModes(anchor, false)", reader)
        self.assertIn("showSearchModes(anchor, true)", source)
        self.assertIn("reader.addView(resultList, new LinearLayout.LayoutParams(-1, 0, 1))", reader)
        tools = source.split("    private void showReaderTools(", 1)[1].split(
            "    private void showReaderStatus(", 1)[0]
        for handler in ("showSections", "showEpubToc", "showEpubPages", "showBookmarks",
                        "showReadThroughActions", "showReaderStatus", "showBibliography",
                        "showRelatedNotes", "showStudyOutline"):
            self.assertIn("this::" + handler, tools)
            self.assertNotIn("this::" + handler, reader)
        self.assertIn("!extracted.toc.isEmpty()", tools)
        self.assertIn("!extracted.publisherPages.isEmpty()", tools)
        status = source.split("    private void showReaderStatus(", 1)[1].split(
            "    private PopupMenu readerMenu(", 1)[0]
        for label in ("readingPosition", "readThroughPosition", "epubTocCoverageLabel",
                      "epubPageCoverageLabel"):
            self.assertIn(label, status)
        modes = source.split("    private void showSearchModes(", 1)[1].split(
            "    private void showReaderTools(", 1)[0]
        for handler in ("searchCollection", "searchCollectionQuestion", "search",
                        "searchQuestionEvidence"):
            self.assertIn("this::" + handler, modes)
        self.assertIn("!busy && !isAppAccessLocked()", source)
        for lifecycle in ("onStop()", "onDestroy()"):
            block = source.split(lifecycle + " {", 1)[1].split("\n    }", 1)[0]
            self.assertIn("dismissReaderChrome();", block)
            self.assertLess(block.index("readerForeground = false;"),
                            block.index("dismissReaderChrome();"))
            self.assertLess(block.index("readerSession++;"),
                            block.index("dismissReaderChrome();"))


    def test_collection_actions_follow_current_results_and_mode(self):
        source = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeBooksActivity.java").read_text()
        screen = source.split("        collectionResults = column();", 1)[1].split(
            "        outer.addView(shelf", 1)[0]
        self.assertIn("this::showCollectionTools", screen)
        self.assertEqual(1, screen.count("collectionResults.addView(collectionTools)"))
        menu = source.split("    private void showCollectionTools(", 1)[1].split(
            "    private void showCollectionComparison(", 1)[0]
        question, literal = menu.split("        } else {", 1)
        self.assertIn("if (!canBuildCollectionWorksheet()) return;", question)
        self.assertIn("this::chooseLibraryQuestionWorksheet", question)
        self.assertNotIn("this::chooseComparisonBooks", question)
        self.assertIn("this::showCollectionComparison", literal)
        self.assertIn("if (canCompareCollectionBooks())", literal)
        self.assertIn("this::chooseComparisonBooks", literal)
        self.assertNotIn("this::chooseLibraryQuestionWorksheet", literal)
        gates = source.split("    private boolean canBuildCollectionWorksheet()", 1)[1].split(
            "    private void showCollectionTools(", 1)[0]
        self.assertIn("activeLibraryEvidenceQuestion.contentEquals(collectionQuery.getText())", gates)
        self.assertIn("count.matches > 0 && count.firstHit != null", gates)
        self.assertIn("matching >= KnowledgeBookComparisonDraft.MIN_BOOKS", gates)
        self.assertIn("collectionQuestionHits.addAll(summary.hits);\n                    refreshCollectionTools();", source)
        self.assertIn("collectionBookCounts.addAll(summary.bookCounts);\n                    refreshCollectionTools();", source)
        self.assertIn("collectionBookCounts.clear();\n        refreshCollectionTools();", source)
        self.assertIn('if (collectionQuery != null) collectionQuery.setText("");\n            refreshCollectionTools();', source)


    def test_private_notebook_has_two_primary_controls_and_session_bound_routes(self):
        source = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePrivateNotesActivity.java").read_text()
        screen = source.split("    protected void onCreate(", 1)[1].split(
            "    private int dp(", 1)[0]
        self.assertEqual(2, screen.count("new MaterialButton("))
        self.assertEqual(2, screen.count("setMinHeight(dp(48))"))
        self.assertIn("newNoteButton.setOnClickListener", screen)
        self.assertIn("if (canUseNotebook()) editNote(null);", screen)
        self.assertIn("notebookTools.setOnClickListener(this::showNotebookTools)", screen)
        self.assertIn("canUseNotebook() && position >= 0", screen)
        self.assertIn("0, 1));", screen)
        guard = source.split("    private boolean canUseNotebook()", 1)[1].split(
            "    private void refreshNotebookActions()", 1)[0]
        for invariant in ("foreground", "!busy", "sessionPassword != null",
                          "!isAppAccessLocked()", "!isFinishing()", "!isDestroyed()"):
            self.assertIn(invariant, guard)
        menu = source.split("    private void showNotebookTools(", 1)[1].split(
            "    private void showNotebookInfo()", 1)[0]
        for handler in ("this::chooseImport", "this::pickExport",
                        "AppSetupDialog.show(this, false)", "this::showNotebookInfo",
                        "this::offerSharedMode"):
            self.assertIn(handler, menu)
            self.assertNotIn(handler, screen)
        self.assertIn("epoch == sessionEpoch && canUseNotebook()", menu)
        self.assertIn("if (epoch != sessionEpoch || !canUseNotebook()) return;", source)
        self.assertIn('.setNegativeButton("Общая папка", (d, w) -> offerSharedMode())', source)
        self.assertIn("KnowledgeNotesMode.setPrivate(this, false)", source)
        self.assertIn("intent.putExtra(Intent.EXTRA_TITLE, \"dpks-notes.dpksn\")", source)
        stopped = source.split("    protected void onStop()", 1)[1].split(
            "    protected void onDestroy()", 1)[0]
        self.assertIn("sessionEpoch++;\n        dismissNotebookChrome();", stopped)
        self.assertIn("clearNotes();", stopped)
        self.assertIn("sessionPassword = null;", stopped)
        self.assertIn("pendingPassword = null;", stopped)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("heading", "closed", "new_note", "tools", "import", "export",
                         "settings", "info", "shared", "info_body"):
                self.assertTrue(strings["dpks_private_" + name])
            self.assertIn(".dpksn", strings["dpks_private_info_body"])


    def test_model_manager_single_workspace_preserves_roles_actions_and_hub_guards(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        source = (java / "KnowledgeModelSettingsDialog.java").read_text()
        hub = (java / "KnowledgeHubActivity.java").read_text()
        page = source.split("    void showRole(", 1)[1].split(
            "    private int dp(", 1)[0]
        self.assertIn("new Dialog(context, R.style.Theme_Dpks_Knowledge)", page)
        self.assertIn("KnowledgeModelPolicy.Role.values()", page)
        self.assertIn("new Spinner(context)", page)
        self.assertIn("loadRole(roles[position])", page)
        self.assertIn("new ListView(context)", page)
        self.assertIn("list.addHeaderView(header, null, false)", page)
        self.assertIn("position - list.getHeaderViewsCount()", page)
        self.assertIn("preferences.edit().remove(currentRole.name()).apply()", page)
        self.assertIn("showDetails(entry)", page)
        self.assertIn("WindowManager.LayoutParams.FLAG_SECURE", page)
        self.assertLess(page.index("window.addFlags("), page.index("page.show();"))
        self.assertIn("ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT", page)
        for action in ("importer.pick(currentRole)", "showCatalog(currentRole)",
                       "showDownloadPrompt(currentRole)", "confirmSyntheticBenchmark(currentRole)",
                       "this::showOnnxDiagnostics", "this::showManagerInfo"):
            self.assertIn(action, page)
        load = source.split("    private void loadRole(", 1)[1].split(
            "    private void showManagerInfo()", 1)[0]
        for invariant in ("files.installed()", "model.role == role",
                          "preferences.getString(role.name()", "formatSize(model.bytes)",
                          "selected.equals(model.sha256)", "knowledge_models_store_failed",
                          "action.setEnabled(false)"):
            self.assertIn(invariant, load)
        actions = source.split("    private void addManagerAction(", 1)[1].split(
            "    private void loadRole(", 1)[0]
        self.assertIn("!accessGuard.allowed() || manager == null", actions)
        self.assertLess(actions.index("close();"), actions.index("action.run();"))
        self.assertIn("modelManager.setAccessGuard(() -> modelManagerForeground && !modelImportActive", hub)
        self.assertIn("&& !isAppAccessLocked() && !isFinishing() && !isDestroyed()", hub)
        for lifecycle in ("onPause()", "onDestroy()"):
            block = hub.split(lifecycle + " {", 1)[1].split("\n    }", 1)[0]
            self.assertLess(block.index("modelManagerForeground = false;"),
                            block.index("if (modelManager != null) modelManager.close();"))
            if lifecycle == "onDestroy()":
                self.assertLess(block.index("workspaceSessionClosed = true;"),
                                block.index("modelManagerForeground = false;"))
        for handler in ("pickModelFile", "pickModelPackage", "downloadModel", "auditModelPackage",
                        "prepareOnnxFiles", "runOnnxCpuSmoke", "runOnnxFdSmoke",
                        "runSyntheticModelBenchmark", "inspectOnnxCpuSession",
                        "runE5TokenizerGoldenQa", "runE5OnnxMetadataCheck",
                        "pickOfficialE5Companions", "verifyE5FdOnly", "runLocalE5Smoke"):
            self.assertIn("this::" + handler, hub)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("role_label", "shelf_count", "manager_info"):
                self.assertTrue(strings["knowledge_models_" + name])


    def test_model_details_workspace_preserves_package_and_native_diagnostic_routes(self):
        source = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeModelSettingsDialog.java").read_text()
        details = source.split("private void showDetails(final KnowledgeModelFiles.Entry entry, final boolean expanded)", 1)[1].split(
            "private void addDetailSection(", 1)[0]
        for invariant in ("if (!accessGuard.allowed()) return;", "if (!stillInstalled(entry))",
                          "KnowledgeModelPackageContract.inspect(entry)", "packages.installed(entry)",
                          "resourceReport(entry, installed)", "new ScrollView(context)",
                          "new Dialog(context, R.style.Theme_Dpks_Knowledge)",
                          "preferences.edit().putString(entry.role.name(), entry.sha256).apply()",
                          "actions.setVisibility(expanded ? View.VISIBLE : View.GONE)",
                          "addPackageActions(actions, page, entry)", "showRole(entry.role)",
                          "knowledge_models_imported_not_runnable"):
            self.assertIn(invariant, details)
        self.assertLess(details.index("window.addFlags("), details.index("page.show();"))
        actions = source.split("private void addPackageActions(", 1)[1].split(
            "/** Exact real weights only", 1)[0]
        for handler in ("packageImporter.pick(entry)", "auditor.verify(entry)",
                        "confirmPrepareOnnx(entry)", "confirmOnnxSession(entry)",
                        "confirmE5Qa(entry)", "confirmE5Graph(entry)",
                        "showE5Companions(entry)", "confirmE5Build(entry)",
                        "confirmE5FdVerify(entry)", "confirmLocalE5Run(entry)",
                        "confirmRemovePackage(entry)", "confirmDelete(entry)",
                        "knowledge_models_package_import_help"):
            self.assertIn(handler, actions)
        self.assertIn("if (knownE5)", actions)
        self.assertIn("if (cpuSession)", actions)
        self.assertIn("KnowledgeE5LocalClient.available()", actions)
        self.assertIn("!KnowledgeModelCatalog.e5Companions(entry.role, entry.sha256).isEmpty()", actions)
        action = source.split("private void addDetailAction(", 1)[1].split(
            "private void addPackageActions(", 1)[0]
        self.assertIn("manager != page || !accessGuard.allowed() || !stillInstalled(entry)", action)
        self.assertLess(action.index("close();"), action.index("action.run();"))
        for method in ("confirmRemovePackage", "confirmDelete"):
            block = source.split("private void " + method + "(", 1)[1].split(
                "\n    private ", 1)[0]
            self.assertIn("if (!stillInstalled(entry)) return;", block)
            self.assertIn("managedBuilder()", block)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("details_section", "preferred_now", "resource_section", "actions_show", "actions_hide"):
                self.assertTrue(strings["knowledge_models_" + name])

    def test_model_confirmation_dialogs_are_epoch_bound_and_closed_on_pause(self):
        source = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeModelSettingsDialog.java").read_text()
        close = source.split("void close() {", 1)[1].split("private AlertDialog.Builder managedBuilder()", 1)[0]
        self.assertIn("dialogEpoch++;", close)
        self.assertIn("manager = null;", close)
        self.assertIn("modelRows = null;", close)
        self.assertIn("new ArrayList<>(childDialogs)) child.dismiss()", close)
        self.assertIn("childDialogs.clear()", close)
        builder = source.split("private AlertDialog.Builder managedBuilder()", 1)[1].split("void show()", 1)[0]
        self.assertIn("epoch == dialogEpoch && accessGuard.allowed()", builder)
        self.assertIn("epoch != dialogEpoch || !accessGuard.allowed()", builder)
        self.assertIn("childDialogs.add(dialog)", builder)
        self.assertIn("childDialogs.remove(dialog)", builder)
        self.assertLess(builder.index("window.addFlags("), builder.index("dialog.show();"))
        for callback in ("setPositiveButton", "setNegativeButton", "setNeutralButton", "setItems"):
            self.assertIn("super." + callback, builder)
        legacy = source.split("private void showOnnxDiagnostics()", 1)[1]
        self.assertNotIn("new AlertDialog.Builder(context)", legacy)


    def test_real_model_measurements_are_local_identity_bound_and_not_synthetic(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        store = (java / "KnowledgeModelMeasurementStore.java").read_text()
        hub = (java / "KnowledgeHubActivity.java").read_text()
        ui = (java / "KnowledgeModelSettingsDialog.java").read_text()
        for invariant in ("context.getNoBackupFilesDir()", "new AtomicFile(", "MAX_BYTES = 8192",
                          "KnowledgeModelPolicy.Role.EMBEDDING", "KnowledgeModelCatalog.e5Companions",
                          "out.writeUTF(entry.sha256)", "out.writeUTF(manifestSha)",
                          "out.writeUTF(runtime)", "currentManifestSha.equals(in.readUTF())",
                          "runtimeIdentity(context).equals(in.readUTF())",
                          "Build.FINGERPRINT", "info.lastUpdateTime", "sha256Hex(material.getBytes",
                          "file.finishWrite(stream)", "file.failWrite(stream)",
                          "result.valid() && in.read() == -1"):
            self.assertIn(invariant, store)
        real = hub.split("private void runLocalE5Smoke(", 1)[1].split(
            "private void runE5TokenizerGoldenQa(", 1)[0]
        self.assertIn("modelGeneration.get() != operation", real)
        self.assertIn("evidence.manifestSha256.equals(modelPackages.installedManifestSha256(entry))", real)
        self.assertIn("KnowledgeModelMeasurementStore.save(this, entry, evidence.manifestSha256, measurement)", real)
        self.assertIn("modelManager.openMeasuredModel(entry)", real)
        synthetic = hub.split("private void runSyntheticModelBenchmark(", 1)[1].split(
            "private String formatWorkerMemory(", 1)[0]
        self.assertNotIn("KnowledgeModelMeasurementStore.save", synthetic)
        self.assertIn("packages.installedManifestSha256(entry)", ui)
        self.assertIn("measurementReport(entry)", ui)
        self.assertEqual(2, ui.count("KnowledgeModelMeasurementStore.forget(context, entry)"))
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("title", "unsupported", "missing", "when", "saved", "not_saved", "open"):
                self.assertTrue(strings["knowledge_models_measurement_" + name])


    def test_model_operation_progress_uses_existing_generation_and_cancel(self):
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        block = hub.split("private boolean canShowModelProgress()", 1)[1].split(
            "private void restoreModelButton()", 1)[0]
        self.assertIn("modelImportActive && modelManagerForeground && !isAppAccessLocked()", block)
        self.assertIn("modelProgressOfferedGeneration != modelGeneration.get()", block)
        self.assertIn("modelProgressOfferedGeneration = operation;", block)
        self.assertIn("modelProgressText.setText(modelStatus.getText())", block)
        self.assertIn("operation == modelGeneration.get()) cancelModelImport()", block)
        self.assertIn("knowledge_models_progress_hide, null", block)
        self.assertIn("setIndeterminate(true)", block)
        self.assertLess(block.index("FLAG_SECURE"), block.index("progress.show();"))
        self.assertIn("modelStatus.addTextChangedListener(new TextWatcher()", hub)
        self.assertIn("if (modelImportActive) {\n                showModelOperationProgress();", hub)
        self.assertIn("private void restoreModelButton() {\n        dismissModelOperationProgress();", hub)
        for lifecycle in ("onPause()", "onDestroy()"):
            block = hub.split(lifecycle + " {", 1)[1].split("\n    }", 1)[0]
            self.assertLess(block.index("modelManagerForeground = false;"),
                            block.index("if (modelManager != null) modelManager.close();"))
            self.assertLess(block.index("if (modelManager != null) modelManager.close();"),
                            block.index("dismissModelOperationProgress();"))

    def test_external_model_api_configuration_is_metadata_only_and_reuses_preferences(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        ui = (java / "KnowledgeModelSettingsDialog.java").read_text()
        hub = (java / "KnowledgeHubActivity.java").read_text()
        config = ui.split("private void showExternalApiSettings()", 1)[1].split(
            "private void showManagerInfo()", 1)[0]
        for invariant in ("managedBuilder()", "knowledge_models_embeddings",
                          "knowledge_models_generation", "knowledge_embedding_",
                          "knowledge_llm_", 'prefix + "endpoint"', 'prefix + "model"',
                          "KnowledgeEmbeddingClient.endpoint(", "KnowledgeLlmClient.endpoint(",
                          "KnowledgeEmbeddingClient.modelKey(validated, name)",
                          "externalPreferences.edit().remove(endpointKey).remove(modelKey).apply()",
                          "externalPreferences.edit().putString(endpointKey, validated.toString())",
                          ".putString(modelKey, name).apply()"):
            self.assertIn(invariant, config)
        for forbidden in ("openConnection(", "apiKey", "KnowledgeNetworkApproval", ".embed(",
                          ".chat(", "startActivity("):
            self.assertNotIn(forbidden, config)
        self.assertIn("modelManager.setExternalPreferences(getPreferences(MODE_PRIVATE))", hub)
        for key in ("knowledge_embedding_endpoint", "knowledge_embedding_model",
                    "knowledge_llm_endpoint", "knowledge_llm_model"):
            self.assertIn('"' + key + '"', hub)
        self.assertIn("returnEntry != null && stillInstalled(returnEntry)", ui)
        self.assertIn("showDetails(returnEntry)", ui)
        self.assertIn("returnEntry = entry;", ui)
        self.assertIn("returnEntry = null;", ui)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("progress_open", "progress_title", "progress_hide", "progress_cancel",
                         "external_api", "external_info", "external_clear", "external_clear_confirm",
                         "external_save", "external_saved", "external_invalid"):
                self.assertTrue(strings["knowledge_models_" + name])


    def test_decision_review_essential_evidence_stays_visible_and_actions_are_anchored(self):
        layout = xml("res/layout/knowledge__decision_detail.xml")
        views = {e.get(A + "id", "").removeprefix("@+id/"): e
                 for e in layout.iter() if e.get(A + "id")}
        def contains(parent, child):
            return views[child] in list(views[parent].iter())
        scroll = views["knowledge_decision_detail_scroll"]
        self.assertEqual("0dp", scroll.get(A + "layout_height"))
        self.assertEqual("1", scroll.get(A + "layout_weight"))
        for name in ("source", "interpretation", "conflicts"):
            node = "knowledge_decision_detail_" + name
            self.assertTrue(contains("knowledge_decision_detail_scroll", node))
            self.assertFalse(contains("knowledge_decision_evidence_panel", node))
            self.assertFalse(contains("knowledge_decision_history_panel", node))
        for name in ("formal", "provenance"):
            self.assertTrue(contains("knowledge_decision_evidence_panel",
                                     "knowledge_decision_detail_" + name))
        self.assertTrue(contains("knowledge_decision_history_panel",
                                 "knowledge_decision_detail_history"))
        for name in ("evidence", "history"):
            self.assertEqual("gone", views["knowledge_decision_" + name + "_panel"].get(
                A + "visibility"))
            self.assertEqual("false", views["knowledge_decision_" + name + "_toggle"].get(
                A + "enabled"))
        for action in ("review_action", "manage_action"):
            node = "knowledge_decision_" + action
            self.assertTrue(contains("knowledge_decision_action_bar", node))
            self.assertFalse(contains("knowledge_decision_detail_scroll", node))
            self.assertEqual("48dp", views[node].get(A + "minHeight"))
        self.assertFalse(contains("knowledge_decision_detail_scroll", "knowledge_decision_action_bar"))

    def test_decision_detail_clears_old_content_and_checks_generation_before_actions(self):
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        reset = hub.split("private void resetDecisionDetail()", 1)[1].split(
            "private void bindDecisionDisclosure(", 1)[0]
        for name in ("source", "interpretation", "formal", "provenance", "conflicts", "history"):
            self.assertIn("R.id.knowledge_decision_detail_" + name, reset)
        self.assertIn('.setText("");', reset)
        self.assertIn(".setOnClickListener(null)", reset)
        self.assertIn("R.id.knowledge_decision_action_bar).setVisibility(View.GONE)", reset)
        guard = hub.split("private boolean canActOnDecisionDetail(", 1)[1].split(
            "private void renderDecisionDetail(", 1)[0]
        for marker in ("!isAppAccessLocked()", "workspaceNavigation.detailOpen()",
                       "decisionGeneration.get() == generation"):
            self.assertIn(marker, guard)
        render = hub.split("private void renderDecisionDetail(", 1)[1].split(
            "private void closeDecisionDetail()", 1)[0]
        self.assertEqual(3, render.count("canActOnDecisionDetail(generation)"))
        for marker in ("openIndexedNote(path)", 'previewFragment(path, item.optString("fragment_id"))',
                       'chooseKnowledgeAction(item.optString("id"), role)',
                       'item.optBoolean("conflicts_available")', "knowledge_decision_not_audited",
                       "knowledge_decision_zero_conflicts"):
            self.assertIn(marker, render)
        self.assertIn("resetDecisionDetail();", hub.split("private void closeDecisionDetail()", 1)[1])
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("evidence_show", "evidence_hide", "history_show", "history_hide"):
                self.assertTrue(strings["knowledge_decision_" + name])

    def test_specialized_reviews_share_selectable_scrollable_evidence(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        shared = (java / "KnowledgeDecisionReviewDialog.java").read_text()
        body = shared.split("static ScrollView textPreview(", 1)[1].split(
            "private static int[] changedRanges(", 1)[0]
        for marker in ("new ScrollView(context)", "setTextSize(16)",
                       "colorOnSurface", "setTextIsSelectable(true)",
                       "content.setText(text)", "scroll.addView(content"):
            self.assertIn(marker, body)
        for forbidden in ("setMaxLines", "setEllipsize", "substring(", "KnowledgePythonBridge"):
            self.assertNotIn(forbidden, body)
        for name, operation in (
                ("KnowledgeEntityReviewDialog", "confirmEntityAlias"),
                ("KnowledgeSourceReviewDialog", "confirmSourceLink"),
                ("KnowledgeSourceAssessmentDialog", "confirmSourceAssessment"),
                ("KnowledgeVersionReviewDialog", "confirmVersionReview"),
                ("KnowledgePolicyRegistryDialog", "confirmPolicyGrant")):
            source = (java / (name + ".java")).read_text()
            self.assertIn("KnowledgeDecisionReviewDialog.structuredPreview(activity,", source)
            self.assertIn("KnowledgePythonBridge." + operation, source)
            self.assertIn("setNegativeButton(android.R.string.cancel, null)", source)
            self.assertIn("setPositiveButton(", source)

    def test_specialized_confirmation_previews_keep_warnings_and_evidence_visible(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        shared = (java / "KnowledgeDecisionReviewDialog.java").read_text()
        body = shared.split("static ScrollView structuredPreview(", 1)[1].split(
            "private static int[] changedRanges(", 1)[0]
        for marker in ("for (final Evidence section : sections)", "setAccessibilityHeading",
                       "content.setText(section.text)", "setTextIsSelectable(true)",
                       "column.addView(content)"):
            self.assertIn(marker, body)
        for marker in ("setVisibility", "setMaxLines", "setEllipsize", "substring("):
            self.assertNotIn(marker, body)
        for name, warning, operation in (
                ("KnowledgeEntityReviewDialog", "knowledge_entity_confirm_warning", "confirmEntityAlias"),
                ("KnowledgeSourceReviewDialog", "knowledge_source_lineage_confirm_warning", "confirmSourceLink"),
                ("KnowledgeSourceAssessmentDialog", "knowledge_source_assessment_preview_warning", "confirmSourceAssessment"),
                ("KnowledgeVersionReviewDialog", "knowledge_version_warning", "confirmVersionReview"),
                ("KnowledgePolicyRegistryDialog", "knowledge_policy_warning", "confirmPolicyGrant")):
            source = (java / (name + ".java")).read_text()
            self.assertIn("KnowledgeDecisionReviewDialog.structuredPreview(activity,", source)
            self.assertIn("R.string." + warning, source)
            self.assertIn("KnowledgePythonBridge." + operation, source)

    def test_specialized_revocation_previews_identify_exact_event_and_warn(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        for name, method, warning, operation, identity in (
                ("KnowledgeEntityReviewDialog", "confirmRevocation", "knowledge_entity_revoke_warning",
                 "confirmEntityUnalias", 'preview.optString("journal_id")'),
                ("KnowledgeSourceReviewDialog", "confirmRevocation", "knowledge_source_lineage_revoke_warning",
                 "confirmSourceUnlink", 'preview.optString("decision_id")'),
                ("KnowledgeSourceAssessmentDialog", "confirmRevocation", "knowledge_source_assessment_revoke_warning",
                 "confirmSourceUnassessment", 'preview.optString("decision_id")'),
                ("KnowledgeVersionReviewDialog", "revoke", "knowledge_version_revoke_warning",
                 "confirmVersionUnreview", "knowledge_review_event_id, decision"),
                ("KnowledgePolicyRegistryDialog", "previewRevoke", "knowledge_policy_revoke_warning",
                 "confirmPolicyRevoke", "knowledge_review_event_id, grant")):
            source = (java / (name + ".java")).read_text()
            block = source.split("private void " + method + "(", 1)[1].split(
                "\n    private ", 1)[0]
            for marker in ("KnowledgeDecisionReviewDialog.structuredPreview(activity,",
                           "R.string.knowledge_review_event_id", "R.string." + warning,
                           identity, "setNegativeButton(android.R.string.cancel,",
                           "setPositiveButton(", "KnowledgePythonBridge." + operation):
                self.assertIn(marker, block)
            self.assertLess(block.index(warning), block.index("knowledge_review_event_id"))
        for name in ("KnowledgeEntityReviewDialog", "KnowledgeSourceReviewDialog",
                     "KnowledgeSourceAssessmentDialog", "KnowledgeVersionReviewDialog"):
            source = (java / (name + ".java")).read_text()
            self.assertIn("R.string.knowledge_review_recorded_at", source)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("knowledge_review_event_id", "knowledge_review_recorded_at"):
                self.assertTrue(strings[name])

    def test_active_specialized_review_cards_keep_recorded_evidence_and_routes(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        for name, method, markers in (
                ("KnowledgeEntityReviewDialog", "showActiveDecision",
                 ("sourceDescription(source)", 'mapping.optString("journal_id")',
                  "knowledge_review_recorded_at", "knowledge_review_recorded_reason",
                  "knowledge_source_lineage_historical_warning", "previewEntityUnalias",
                  "openNote.accept")),
                ("KnowledgeSourceReviewDialog", "showActive",
                 ("detail(source)", 'record.optString("journal_id")',
                  "knowledge_review_recorded_at", "knowledge_review_recorded_reason",
                  "knowledge_source_lineage_historical_warning", "previewSourceUnlink",
                  "chooseSource(sources)")),
                ("KnowledgeSourceAssessmentDialog", "showActive",
                 ("sourceDetail(source)", 'record.optString("journal_id")',
                  "knowledge_review_recorded_at", "knowledge_review_recorded_reason",
                  "knowledge_source_lineage_historical_warning", "previewSourceUnassessment",
                  "openNote.accept")),
                ("KnowledgeVersionReviewDialog", "showActive",
                 ("knowledge_version_offline_warning", 'record.optString("journal_id")',
                  "knowledge_review_recorded_reason", "previewVersionUnreview")),
                ("KnowledgePolicyRegistryDialog", "showRecord",
                 ("knowledge_policy_warning", "details(record)", "edit(record)",
                  "if (!revoked(record))", "previewRevoke(record)"))):
            source = (java / (name + ".java")).read_text()
            block = source.split("private void " + method + "(", 1)[1].split(
                "\n    private ", 1)[0]
            self.assertIn("KnowledgeDecisionReviewDialog.structuredPreview(activity,", block)
            for marker in markers:
                self.assertIn(marker, block)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            self.assertTrue(strings["knowledge_review_recorded_reason"])

    def test_specialized_review_sessions_guard_dialog_callbacks_and_worker_publication(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        session = (java / "KnowledgeSpecializedReviewSession.java").read_text()
        for marker in ("private volatile boolean closed", "access.getAsBoolean()",
                       "current == dialog", "current.isShowing()", "closed = true",
                       "previous.dismiss()", "if (!allowed()) return;",
                       "FLAG_SECURE", "if (current == dialog) current = null",
                       "if (canAct(dialog)) action.onClick(dialog, which)",
                       "super.setPositiveButton", "super.setNegativeButton",
                       "super.setNeutralButton", "super.setItems"):
            self.assertIn(marker, session)
        self.assertLess(session.index("FLAG_SECURE"), session.index("dialog.show();"))
        for name in ("KnowledgeEntityReviewDialog", "KnowledgeSourceReviewDialog",
                     "KnowledgeSourceAssessmentDialog", "KnowledgeVersionReviewDialog",
                     "KnowledgePolicyRegistryDialog"):
            source = (java / (name + ".java")).read_text()
            self.assertIn("KnowledgeSpecializedReviewSession.begin(activity, notebook)", source)
            self.assertIn("session.allowed()", source)
            self.assertIn("session.isOpen()", source)
            self.assertIn("session.canAct(", source)
            self.assertIn("session.show(", source)
            self.assertNotIn("new MaterialAlertDialogBuilder(activity)", source)
        hub = (java / "KnowledgeHubActivity.java").read_text()
        editor = (java / "KnowledgeDocumentActivity.java").read_text()
        for name, source in (("hub", hub), ("editor", editor)):
            for method in ("onPause()", "onDestroy()"):
                block = source.split("protected void " + method + " {", 1)[1].split(
                    "\n    }", 1)[0]
                self.assertIn("closeSpecializedReview();", block, name)
        self.assertIn("modelManagerForeground && policyDialogAvailable(expectedNotebook)", hub)
        self.assertIn("showWorkspacePage(final int requested) {\n        closeSpecializedReview();", hub)
        self.assertIn("specializedReviewForeground && !isAppAccessLocked()", editor)
        self.assertIn("reviewNotebookCurrent(expectedNotebook)", editor)
        self.assertIn("resetDockNavigation() {\n        closeSpecializedReview();", editor)

    def test_hub_semantic_calls_use_pinned_workspace_gate(self):
        import re
        java = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (java / "KnowledgeHubActivity.java").read_text()
        self.assertIn("KnowledgeWorkspaceSession.captureSelected(getNoBackupFilesDir(), boundNotebookRoot, selectionEpoch)", hub)
        gate = hub.split("private JSONObject runWorkspace(", 1)[1].split("\n    }", 1)[0]
        self.assertIn("workspaceSession.withPath(() -> _appSettings.getNotebookDirectory()", gate)
        self.assertLess(gate.index("workspaceSessionClosed || Thread.currentThread().isInterrupted()"),
                        gate.index("operation.run(workspace)"))
        self.assertIn("workspaceSessionClosed = true;", hub)
        methods = ["acceptReviewedBatch","activeDecisions","analyzeVault","auditPage","decide","decideManual","decisionDetail","decisionOverview","diagnostics","fullAudit","mergeDecisions","preview","previewManual","previewMerge","previewRetraction","previewReviewedBatch","previewRevision","previewSplit","query","relationships","retractDecision","reviewQueue","reviseDecision","splitDecision"]
        for method in methods:
            self.assertRegex(hub, r"runWorkspace\(workspace -> KnowledgePythonBridge\."
                             + method + r"\(\s*this,\s*workspace\b")
            self.assertNotRegex(hub, r"KnowledgePythonBridge\." + method
                                + r"\(\s*this,\s*workspacePath\(")
        # Raw workspace path calls remain only in the separate journal transfer slice.
        self.assertTrue(all(name.startswith("journal") for name in re.findall(
            r"KnowledgePythonBridge\.(\w+)\(\s*this,\s*workspacePath\(", hub)))

    def test_hub_journal_transfer_stays_pinned_across_picker_and_confirmation(self):
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        self.assertNotIn("workspacePath()", hub)
        gate = hub.split(" T runJournalTransfer(", 1)[1].split("\n    }", 1)[0]
        self.assertIn("workspaceSession.withPath(", gate)
        self.assertLess(gate.index("!journalTransferCurrent(scan)"), gate.index("operation.run(workspace)"))
        snapshot = hub.split("private void prepareJournalExport(", 1)[1].split(
            "private void requestJournalImport(", 1)[0]
        for marker in ("plaintext = runJournalTransfer(scan", "journalExportInfo(this, workspace)",
                       "journalRecoveryCandidate(", "readLimited(in,", "sha256Hex(snapshotBytes)",
                       "Arrays.fill(snapshotBytes, (byte) 0)", "pendingExportScan = scan"):
            self.assertIn(marker, snapshot)
        self.assertLess(snapshot.index("sha256Hex(snapshotBytes)"),
                        snapshot.index("KnowledgeJournalCrypto.encrypt("))
        for marker in ("pendingImportScan = scan", "final int scan = pendingImportScan;",
                       "final int scan = pendingExportScan;", "confirmJournalImport(journalText, preview, scan)",
                       "runJournalTransfer(scan, workspace -> KnowledgePythonBridge.journalRestoreCommit"):
            self.assertIn(marker, hub)
        self.assertIn("workspace -> KnowledgePythonBridge.journalRestorePreview", hub)
        self.assertIn("workspace -> KnowledgePythonBridge.journalRecoveryInspect", hub)

    def test_editor_journal_reads_use_pinned_workspace_gate(self):
        editor = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        self.assertNotIn('"knowledge_workspace_v1"', editor)
        self.assertIn("KnowledgeWorkspaceSession.captureSelected(getNoBackupFilesDir(), boundNotebookRoot, selectionEpoch)", editor)
        gate = editor.split("private JSONObject runWorkspace(", 1)[1].split("\n    }", 1)[0]
        self.assertIn("workspaceSession.withPath(() -> _appSettings.getNotebookDirectory()", gate)
        self.assertLess(gate.index("requireWorkspaceCurrent(counter, generation)"),
                        gate.index("operation.run(workspace)"))
        guard = editor.split("private void requireWorkspaceCurrent(", 1)[1].split("\n    }", 1)[0]
        for invariant in ("!workspaceCurrent()", "counter.get() != generation",
                          "Thread.currentThread().isInterrupted()"):
            self.assertIn(invariant, guard)
        for counter, method in (("operationGeneration", "editorSourceRecords"),
                                ("highlightGeneration", "editorHighlights"),
                                ("dockGeneration", "editorContext")):
            self.assertRegex(editor, r"runWorkspace\(" + counter
                             + r", generation,\s*workspace -> KnowledgePythonBridge\." + method)
        evidence = editor.split("private void inspectRecordEvidence(", 1)[1].split(
            "private void renderRecordEvidence(", 1)[0]
        self.assertEqual(2, evidence.count("KnowledgePythonBridge.editorRecordEvidence(this, workspace,"))
        self.assertLess(evidence.index("runWorkspace(operationGeneration, generation, workspace ->"),
                        evidence.index("KnowledgePythonBridge.editorRecordEvidence("))
        self.assertLess(evidence.index("requireWorkspaceCurrent(operationGeneration, generation)"),
                        evidence.index("KnowledgePythonBridge.editorRecordEvidence("))
        self.assertIn("if (!current(generation)) return;", evidence)
        self.assertIn("workspaceSessionClosed = true;", editor)

    def test_specialized_workers_use_typed_workspace_gate(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        shared = (java / "KnowledgeSpecializedReviewSession.java").read_text()
        gate = shared.split(" T runWorkspace(", 1)[1].split("\n    }", 1)[0]
        self.assertIn("workspace.withPath(", gate)
        self.assertLess(gate.index("if (!isOpen())"), gate.index("operation.run(path)"))
        self.assertIn("AppSettings.get(activity).getNotebookDirectory()", gate)
        for name in ("KnowledgeEntityReviewDialog", "KnowledgeSourceReviewDialog",
                     "KnowledgeSourceAssessmentDialog", "KnowledgeVersionReviewDialog",
                     "KnowledgePolicyRegistryDialog"):
            source = (java / (name + ".java")).read_text()
            self.assertIn("session.workspace()", source)
            self.assertIn("session.runWorkspace(workspaceSession, task::run)", source)
            self.assertNotIn("private final String workspace;", source)
            self.assertNotIn("async(() ->", source)
        session = (java / "KnowledgeWorkspaceSession.java").read_text()
        self.assertIn("KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(base)", session)

    def test_specialized_history_rows_keep_exact_record_identity_and_return_routes(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        session = (java / "KnowledgeSpecializedReviewSession.java").read_text()
        block = session.split("void historyList(", 1)[1].split(
            "AlertDialog.Builder builder()", 1)[0]
        for marker in ("if (!allowed()) return;", "knowledge_decisions_active",
                       "knowledge_decisions_history", "if (record == null) continue;",
                       "label.apply(record)", "actions.add(() -> open.accept(record))",
                       "index >= 0 && index < actions.size()", "actions.get(index).run()",
                       "if (labels.isEmpty()) list.setMessage(emptyMessage)"):
            self.assertIn(marker, block)
        for name, reload in (("KnowledgeEntityReviewDialog", "activeDecisions"),
                             ("KnowledgeSourceReviewDialog", "history"),
                             ("KnowledgeSourceAssessmentDialog", "history"),
                             ("KnowledgeVersionReviewDialog", "history")):
            source = (java / (name + ".java")).read_text()
            self.assertIn("session.historyList(", source)
            self.assertIn('optJSONArray("active")', source)
            self.assertIn('optJSONArray("recent")', source)
            self.assertIn("this::showHistoryEvent", source)
            self.assertIn("knowledge_editor_dock_back, (d, w) -> " + reload + "()", source)
        for name in ("KnowledgeSourceAssessmentDialog", "KnowledgeVersionReviewDialog"):
            source = (java / (name + ".java")).read_text()
            self.assertIn("record -> showActive(record, this::history)", source)
            self.assertIn("showActive(record, null)", source)
            self.assertIn("back == null ? android.R.string.cancel", source)
        policy = (java / "KnowledgePolicyRegistryDialog.java").read_text()
        self.assertIn("knowledge_editor_dock_back, (d, w) -> show()", policy)

    def test_lineage_pair_formatter_is_retained_and_revocation_cancel_reloads(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        lineage = (java / "KnowledgeSourceReviewDialog.java").read_text()
        self.assertIn("private String pair(final JSONArray paths)", lineage)
        self.assertIn('paths.optString(0) + " ↔ " + paths.optString(1)', lineage)
        for name, method, route in (
                ("KnowledgeEntityReviewDialog", "confirmRevocation", "activeDecisions"),
                ("KnowledgeSourceReviewDialog", "confirmRevocation", "history"),
                ("KnowledgeSourceAssessmentDialog", "confirmRevocation", "history"),
                ("KnowledgePolicyRegistryDialog", "previewRevoke", "show")):
            source = (java / (name + ".java")).read_text()
            block = source.split("private void " + method + "(", 1)[1].split(
                "\n    private ", 1)[0]
            self.assertIn("setNegativeButton(android.R.string.cancel, (d, w) -> "
                          + route + "())", block)
        version = (java / "KnowledgeVersionReviewDialog.java").read_text()
        self.assertIn("preview -> revoke(preview, decision, back)", version)
        self.assertIn("setNegativeButton(android.R.string.cancel, "
                      "back == null ? null : (d, w) -> back.run())", version)

    def test_specialized_return_and_error_recovery_never_replay_writes(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        session = (java / "KnowledgeSpecializedReviewSession.java").read_text()
        cancel = session.split("AlertDialog.Builder builder(final Runnable back)", 1)[1].split(
            "void error(", 1)[0]
        self.assertIn("setOnCancelListener", cancel)
        self.assertIn("if (allowed() && current == dialog) back.run()", cancel)
        error = session.split("void error(", 1)[1].split("AlertDialog.Builder builder()", 1)[0]
        for marker in ("if (!allowed()) return;", "knowledge_review_error_check_journal",
                       "knowledge_review_reload_journal", "(d, w) -> recovery.run()"):
            self.assertIn(marker, error)
        self.assertNotIn("KnowledgePythonBridge", error)
        self.assertNotIn("setOnCancelListener", error)
        for name, route in (("KnowledgeEntityReviewDialog", "this::activeDecisions"),
                            ("KnowledgeSourceReviewDialog", "this::history"),
                            ("KnowledgeSourceAssessmentDialog", "this::history"),
                            ("KnowledgeVersionReviewDialog", "back"),
                            ("KnowledgePolicyRegistryDialog", "this::show")):
            source = (java / (name + ".java")).read_text()
            self.assertIn("session.builder(" + route + ")", source)
            self.assertIn("session.error(", source)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("knowledge_review_reload_journal", "knowledge_review_error_check_journal",
                         "knowledge_review_error_unknown"):
                self.assertTrue(strings[name])

    def test_legacy_internal_markdown_launcher_routes_only_shared_dpks_vault(self):
        java = ROOT / "java/net/gsantner/markor"
        document = (java / "activity/DocumentActivity.java").read_text()
        launch = document.split("private static void launch(", 1)[1].split(
            "public static void askUserIfWantsToOpenFileInThisApp", 1)[0]
        for marker in ("activity instanceof KnowledgeDocumentActivity",
                       "AppLockManager.isDpks(activity)", "!KnowledgeNotesMode.isPrivate(activity)",
                       "KnowledgeEditorRoute.isSharedVaultMarkdown(as.getNotebookDirectory(), file)",
                       "KnowledgeDocumentActivity.class : DocumentActivity.class",
                       "new Intent(activity, MainActivity.class)", "FormatRegistry.isFileSupported(file)",
                       "Document.EXTRA_FILE_LINE_NUMBER", "Document.EXTRA_DO_PREVIEW",
                       "intent.putExtra(Document.EXTRA_FILE, file)", "activity.startActivity(intent)"):
            self.assertIn(marker, launch)
        route = (java / "knowledge/KnowledgeEditorRoute.java").read_text()
        for marker in ("notebook.getCanonicalFile()", "candidate.getCanonicalFile()",
                       "!root.isDirectory() || !target.isFile()", "path.startsWith(prefix)",
                       'lower.endsWith(".md")', 'lower.endsWith(".markdown")'):
            self.assertIn(marker, route)
        manifest = xml("AndroidManifest.xml")
        activities = {e.get(A + "name"): e for e in manifest.iter("activity")}
        self.assertEqual("true", activities[".activity.DocumentActivity"].get(A + "exported"))
        self.assertEqual("false", activities[".knowledge.KnowledgeDocumentActivity"].get(A + "exported"))
        self.assertEqual("true", activities[".activity.MainActivity"].get(A + "exported"))

    def test_dpks_editor_compacts_document_tools_without_removing_engine_actions(self):
        java = ROOT / "java/net/gsantner/markor/activity"
        fragment = (java / "DocumentEditAndViewFragment.java").read_text()
        create = fragment.split("public void onCreateOptionsMenu(", 1)[1].split(
            "private static void compactKnowledgeEditorMenu(", 1)[0]
        self.assertIn("if (dpksEditor && isText) {", create)
        self.assertIn("compactKnowledgeEditorMenu(menu);", create)
        self.assertLess(create.index("compactKnowledgeEditorMenu(menu)"),
                        create.index("_cu.tintMenuItems"))
        for marker in ("_undoMenuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)",
                       "_redoMenuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)",
                       "_saveMenuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)",
                       "setupSearchView((SearchView) menu.findItem(R.id.action_search_view).getActionView())"):
            self.assertIn(marker, create)
        compact = fragment.split("private static void compactKnowledgeEditorMenu(", 1)[1].split(
            "public void showMoreOptionsMenu()", 1)[0]
        for marker in ("R.id.submenu_tools", "parent.hasSubMenu()", "menu.removeItem(id)",
                       "tools.add(group, id, order++, title)", ".setIcon(icon)",
                       ".setVisible(visible).setEnabled(enabled)",
                       "R.string.knowledge_editor_document_tools"):
            self.assertIn(marker, compact)
        actions = ("action_show_file_browser", "action_info", "action_reload")
        engine = xml("res/menu/document__edit__menu.xml")
        for action in actions:
            self.assertIn("R.id." + action, compact)
            self.assertIn("case R.id." + action + ":", fragment)
            self.assertEqual(1, ids(engine).count(action))
        self.assertIn("action_preview_edit_toggle", ids(engine))
        document = (java / "DocumentActivity.java").read_text()
        self.assertIn("performIdentifierAction(R.id.action_preview_edit_toggle, 0)", document)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            self.assertTrue(strings["knowledge_editor_document_tools"])

    def test_dpks_export_menu_groups_existing_actions_without_extra_levels(self):
        fragment = (ROOT / "java/net/gsantner/markor/activity/DocumentEditAndViewFragment.java").read_text()
        create = fragment.split("public void onCreateOptionsMenu(", 1)[1].split(
            "private static void compactKnowledgeEditorMenu(", 1)[0]
        self.assertIn("organizeKnowledgeEditorExport(menu);", create)
        self.assertLess(create.index("organizeKnowledgeEditorExport(menu)"), create.index("_cu.tintMenuItems"))
        block = fragment.split("private static void organizeKnowledgeEditorExport(", 1)[1].split(
            "public void showMoreOptionsMenu()", 1)[0]
        menu = xml("res/menu/document__edit__menu.xml")
        share = next(e for e in menu.iter("item") if e.get(A + "id") == "@+id/submenu_share")
        expected = {e.get(A + "id").removeprefix("@+id/") for e in share.iter("item") if e is not share}
        groups = block.split("final int[][] groups = {", 1)[1].split("};", 1)[0]
        actual = re.findall(r"R.id.(action_share_\w+)", groups)
        self.assertEqual(expected, set(actual))
        self.assertEqual(len(expected), len(actual))
        self.assertLess(block.index("if (share.findItem(id) == null) return;"),
                        block.index("share.removeItem(id)"))
        self.assertIn("share.add(group + 1, id, order++, title)", block)
        self.assertIn("MenuCompat.setGroupDividerEnabled(share, true)", block)
        self.assertNotIn("addSubMenu(", block)
        for action in actual:
            self.assertIn("case R.id." + action + ":", fragment)
        self.assertIn("getBitmapFromWebView(_webView, itemId == R.id.action_share_image)", fragment)
        self.assertIn("isExperimentalFeaturesEnabled", create)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for name in ("appearance_format", "document_format", "import_epub_text", "speed_read",
                         "share_export", "export_full_image", "export_viewport", "export_html",
                         "export_html_source"):
                self.assertTrue(strings["knowledge_editor_" + name])

    def test_scoped_editor_preferences_reuse_engine_tree_and_keep_legacy_access(self):
        hub = xml("res/layout/knowledge__activity.xml")
        manage = next(e for e in hub.iter() if e.get(A + "id") == "@+id/knowledge_page_manage")
        self.assertIn("knowledge_open_editor_preferences", ids(manage))
        self.assertIn("knowledge_open_privacy_setup", ids(manage))
        button = next(e for e in manage.iter()
                      if e.get(A + "id") == "@+id/knowledge_open_editor_preferences")
        self.assertEqual("48dp", button.get(A + "minHeight"))
        java = ROOT / "java/net/gsantner/markor"
        source = (java / "knowledge/KnowledgeHubActivity.java").read_text()
        self.assertIn("if (!isAppAccessLocked()) SettingsActivity.openEditorSettings(this);", source)
        settings = (java / "activity/SettingsActivity.java").read_text()
        self.assertIn("return R.xml.preferences_master;", settings)
        self.assertIn("getIntent().getBooleanExtra(EXTRA_EDITOR_SETTINGS, false)", settings)
        self.assertIn("AppLockManager.isDpks(this) && getIntent() != null", settings)
        scope = settings.split("private void applyEditorSettingsScope()", 1)[1].split(
            '@SuppressLint("ApplySharedPref")', 1)[0]
        self.assertIn("isEditorSettingsEntry()) return;", scope)
        self.assertIn("group.setVisible(false)", scope)
        self.assertNotIn("removePreference", scope)
        self.assertNotIn("setNotebookDirectory", scope)
        prefs = xml("res/xml/preferences_master.xml")
        groups = {e.get(A + "key"): e for e in prefs.iter() if
                  (e.get(A + "key") or "").startswith("dpks_section_")}
        self.assertEqual({"dpks_section_general", "dpks_section_other",
                          "dpks_section_legacy_main", "dpks_section_legacy_browser",
                          "dpks_section_essential", "dpks_section_storage_paths",
                          "dpks_section_legacy_general", "dpks_section_legacy_search"}, set(groups))
        for key, group in groups.items():
            self.assertIn('"' + key + '"', scope)
            self.assertEqual("false", group.get(A + "persistent"))
            self.assertIsNone(group.get(A + "visible"))
        keys = [e.get(A + "key") for e in prefs.iter() if
                (e.get(A + "key") or "").startswith("@string/pref_key__")]
        self.assertEqual(len(keys), len(set(keys)))
        for key in ("notebook_directory", "font_family", "editor_font_size",
                    "view_font_size", "app_theme", "language", "backup_settings",
                    "restore_settings", "set_encryption_password"):
            self.assertIn("@string/pref_key__" + key, keys)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            self.assertTrue(strings["knowledge_app_editor_settings"])
            self.assertTrue(strings["knowledge_editor_preferences"])

    def test_scoped_editor_preferences_keep_language_and_experimental_dependency(self):
        prefs = xml("res/xml/preferences_master.xml")
        general = next(e for e in prefs.iter("PreferenceScreen")
                       if e.get(A + "key") == "dpks_section_general")
        groups = {e.get(A + "key"): e for e in general.iter("PreferenceCategory")}
        hidden = {"dpks_section_storage_paths", "dpks_section_legacy_general",
                  "dpks_section_legacy_search"}
        self.assertTrue(hidden.issubset(groups))
        features = next(e for e in general.iter("PreferenceCategory")
                        if e.get(A + "title") == "@string/features")
        self.assertEqual({"@string/pref_key__is_launcher_for_special_files_enabled",
                          "@string/pref_key__is_multi_window_enabled",
                          "@string/pref_key__is_enable_experimental_features"},
                         {e.get(A + "key") for e in features})
        language = next(e for e in prefs.iter() if e.get(A + "key") == "@string/pref_key__language")
        self.assertTrue(language.tag.endswith("GsLanguagePreferenceCompat"))
        settings = (ROOT / "java/net/gsantner/markor/activity/SettingsActivity.java").read_text()
        scope = settings.split("private void applyEditorSettingsScope()", 1)[1].split(
            '@SuppressLint("ApplySharedPref")', 1)[0]
        hidden_groups = scope.split("new String[]{", 1)[1].split("}", 1)[0]
        for key in hidden:
            self.assertIn('"' + key + '"', hidden_groups)
        for key in ("dpks_section_general", "dpks_section_essential"):
            self.assertNotIn('"' + key + '"', hidden_groups)
        self.assertIn("essential.setVisible(true)", scope)
        self.assertIn("setPreferenceVisible(R.string.pref_key__is_launcher_for_special_files_enabled, false)", scope)
        change = settings.split("if (eq(key, R.string.pref_key__language))", 1)[1].split(
            "} else if", 1)[0]
        self.assertIn("activityRetVal = RESULT.RESTART_REQ", change)
        self.assertIn("_appSettings.setRecreateMainRequired(true)", change)
        self.assertIn("R.string.knowledge_editor_language_restart", change)
        self.assertNotIn("recreate()", change)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for key in ("advanced_behavior", "advanced_behavior_summary", "language_restart"):
                self.assertTrue(strings["knowledge_editor_" + key])

    def test_existing_vault_screen_and_background_jobs_check_captured_root(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (java / "KnowledgeHubActivity.java").read_text()
        self.assertIn("boundNotebookRoot = KnowledgeVaultBinding.capture(notebook);", hub)
        self.assertIn("KnowledgeVaultBinding.matches(boundNotebookRoot, _appSettings.getNotebookDirectory())", hub)
        close = hub.split("private boolean closeIfNotebookChanged()", 1)[1].split(
            "protected void onResume()", 1)[0]
        for marker in ("closeSpecializedReview()", "activeIndexApproval.revoke()", "finish()"):
            self.assertIn(marker, close)
        for method in ("onResume", "finishInitialKnowledgeSetup", "scanNotebook",
                       "openIndexedNote", "onActivityResult"):
            block = hub.split("void " + method + "(", 1)[1].split("\n    }", 1)[0]
            self.assertIn("if (closeIfNotebookChanged()) return;", block)
        self.assertIn("if (!notebookStillSelected()) throw new IOException", hub)
        background = (java / "KnowledgeBackgroundWorker.java").read_text()
        self.assertIn("KnowledgeVaultBinding.capture(AppSettings.get(context).getNotebookDirectory())", background)
        self.assertIn("|| !notebookStillSelected(context, notebook)", background)
        self.assertIn("if (!notebookStillSelected(context, notebook)) return Result.success();", background)
        self.assertIn("&& notebookStillSelected(context, notebook)", background)
        index = (java / "KnowledgeLocalIndex.java").read_text()
        self.assertIn("checkCancelled(cancellation);\n            db.setTransactionSuccessful();", index)
        self.assertIn("KnowledgeWorkspaceSession.captureSelected(getNoBackupFilesDir(), boundNotebookRoot, selectionEpoch)", hub)
        self.assertNotIn('"knowledge_workspace_v1"', hub)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            self.assertTrue(strings["knowledge_vault_changed_reopen"])

    def test_workspace_namespace_policy_does_not_infer_legacy_owner(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        route = (java / "KnowledgeWorkspaceRoute.java").read_text()
        for marker in ('"knowledge_workspace_v1"', '"knowledge_workspaces_v2"',
                       '"knowledge_workspace_v1.owner"', 'MessageDigest.getInstance("SHA-256")',
                       "KnowledgeVaultBinding.capture(selectedRoot)", "exactChild(namespaces, key)",
                       "Status.LEGACY_UNBOUND, null", "bound.equals(key)",
                       "!legacy.isDirectory() || scoped.exists()", "child.getCanonicalFile()"):
            self.assertIn(marker, route)
        for forbidden in ("mkdir(", "mkdirs(", "FileOutputStream", "renameTo(", ".delete(",
                          "vault_root", "setNotebookDirectory"):
            self.assertNotIn(forbidden, route)
        self.assertIn("marker.length() != 64", route)
        self.assertIn('value.matches("[0-9a-f]{64}")', route)

    def test_namespace_migration_guard_precedes_transfer_writes(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        inventory = (java / "KnowledgeMigrationInventory.java").read_text()
        restore = (java / "KnowledgeMigrationRestore.java").read_text()
        activity = (java / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("KnowledgeWorkspaceMigrationGuard.isOwnerStagingName(original.getName())", inventory)
        self.assertIn("KnowledgeWorkspaceMigrationGuard.requirePortablePath(path)", inventory)
        self.assertEqual(2, inventory.count("KnowledgeWorkspaceMigrationGuard.requireLegacyLayout("))
        for method in ("Preview inspect(", "Result install("):
            block = restore.split(method, 1)[1]
            self.assertLess(block.index("requireWorkspaceCompatibility(context, verified)"),
                            block.index("DocumentFile.fromTreeUri"))
        install = restore.split("Result install(", 1)[1]
        self.assertLess(install.rindex("requireWorkspaceCompatibility(context, verified)"),
                        install.index("int installed = 0;"))
        self.assertIn("KnowledgeWorkspaceMigrationGuard.requirePortablePath(entry.path)", restore)
        export = activity.split("private void export(", 1)[1].split("private void inspectImport(", 1)[0]
        self.assertLess(export.index("requireLegacyLayout("), export.index("openOutputStream("))
        self.assertLess(export.index("requirePortablePath(source.path)"), export.index("openOutputStream("))
        session = (java / "KnowledgeWorkspaceSession.java").read_text()
        self.assertIn("KnowledgeVaultBinding.matches(root, currentRoot)", session)
        self.assertIn("route.status != status || !workspace.equals(route.workspace)", session)
        self.assertNotIn("mkdir", session)

    def test_portable_restore_preflight_remains_read_only(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        preview = (java / "KnowledgePortableRestorePreview.java").read_text()
        self.assertIn("KnowledgePortableSafRoot.requireSelectedRoot", preview)
        self.assertIn("KnowledgePortableJournalText.read(verified, plan.journalSha256, live)", preview)
        self.assertIn("KnowledgePythonBridge.portableJournalValidate", preview)
        self.assertIn("plan.recheck(verified", preview)
        self.assertNotIn("portableJournalInstall", preview)
        self.assertNotIn("setNotebookDirectory", preview)
        staged = (java / "KnowledgePortableJournalText.java").read_text()
        self.assertIn("onMalformedInput(CodingErrorAction.REPORT)", staged)
        self.assertIn("onUnmappableCharacter(CodingErrorAction.REPORT)", staged)
        inventory = (java / "KnowledgeMigrationInventory.java").read_text()
        self.assertIn("KnowledgeWorkspaceMigrationGuard.isJournalStagingName(original.getName())", inventory)

    def test_dpks_notebook_selection_uses_worker_and_preserves_local_root_on_import(self):
        java = ROOT / "java/net/gsantner/markor"
        operations = (java / "knowledge/KnowledgeWorkspaceOperations.java").read_text()
        settings = (java / "activity/SettingsActivity.java").read_text()
        model = (java / "model/AppSettings.java").read_text()
        backup = (java / "util/BackupUtils.java").read_text()
        upstream = (ROOT / "java/net/gsantner/opoc/util/GsBackupUtils.java").read_text()
        change = operations.split("boolean changeSelectedRoot(", 1)[1]
        self.assertLess(change.index("synchronized (LOCK)"), change.index("writer.write(root)"))
        self.assertEqual(2, change.count("!KnowledgeVaultBinding.matches(expected, selection.current())"))
        self.assertIn("!access.allowed()", change)
        self.assertIn("!root.isDirectory()", change)
        self.assertIn("!KnowledgeWorkspaceOperations.isHeldByCurrentThread()", model)
        worker = settings.split("private void changeNotebook(", 1)[1].split("protected void onStop()", 1)[0]
        self.assertLess(worker.index("rootWorker.submit"), worker.index("changeSelectedRoot"))
        self.assertIn("() -> rootRequestCurrent(generation)", worker)
        self.assertIn("rootWorker.shutdownNow()", settings)
        self.assertIn("rootRequest.incrementAndGet()", settings)
        self.assertIn("loadBackup(context, file, context.getString(R.string.pref_key__notebook_directory))", backup)
        self.assertIn("!key.equals(localOnlyKey) && isPrefKeyAllowBackup(key)", upstream)

    def test_workspace_selection_epoch_blocks_round_trip_revival(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        operations = (java / "KnowledgeWorkspaceOperations.java").read_text()
        session = (java / "KnowledgeWorkspaceSession.java").read_text()
        self.assertIn("private static volatile long selectionEpoch", operations)
        self.assertIn("(expectedEpoch & 1L) == 0", operations)
        self.assertEqual(2, operations.count("selectionEpoch++;"))
        self.assertIn("finally {", operations)
        self.assertIn("!selectionCurrent() || !KnowledgeVaultBinding.matches(root, currentRoot)", session)
        self.assertIn("!KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)", session)
        for name in ("KnowledgeHubActivity.java", "KnowledgeDocumentActivity.java"):
            source = (java / name).read_text()
            self.assertIn("final long selectionEpoch = KnowledgeWorkspaceOperations.selectionEpoch();", source)
            self.assertIn("workspaceSession.selectionCurrent()", source)
            self.assertIn("workspaceSession.selectionEpoch(),", source)
        review = (java / "KnowledgeSpecializedReviewSession.java").read_text()
        self.assertIn("!closed && KnowledgeWorkspaceOperations.isSelectionCurrent(selectionEpoch)", review)
        settings = (ROOT / "java/net/gsantner/markor/activity/SettingsActivity.java").read_text()
        self.assertIn("changeSelectedRoot(expected, expectedEpoch, requested", settings)

    def test_owner_confirmation_rechecks_live_selection_before_publication(self):
        owner = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeWorkspaceOwner.java").read_text()
        self.assertIn("KnowledgeWorkspaceSession.RootSelection selection", owner)
        self.assertIn("AccessGuard access", owner)
        self.assertIn("!access.allowed()", owner)
        self.assertIn("!KnowledgeVaultBinding.matches(root, selection.current())", owner)
        self.assertIn("Thread.currentThread().isInterrupted()", owner)
        guarded = owner.split("final AccessGuard access, final Publisher publisher)", 1)[1]
        self.assertLess(guarded.index("synchronized (KnowledgeWorkspaceOperations.LOCK)"),
                        guarded.index("requireCurrent(root, expectedEpoch, selection, access)"))
        self.assertLess(owner.index("stream.getFD().sync()"),
                        owner.index("recheck.run();\n            publisher.publish(temporary, marker);"))

    def test_production_workspace_routes_and_explicit_owner_ui(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        session = (java / "KnowledgeWorkspaceSession.java").read_text()
        self.assertIn("if (resolved == null) resolved = openSelected(base, root, selectionEpoch, selection)", session)
        self.assertIn("resolved.requirePath(current)", session)
        for name in ("KnowledgeHubActivity", "KnowledgeDocumentActivity", "KnowledgeEntityReviewDialog",
                     "KnowledgeSourceReviewDialog", "KnowledgeSourceAssessmentDialog",
                     "KnowledgeVersionReviewDialog", "KnowledgePolicyRegistryDialog"):
            self.assertNotIn("captureLegacy(", (java / (name + ".java")).read_text())
        migration = (java / "KnowledgeMigrationActivity.java").read_text()
        owner = migration.split("private void inspectOwner()", 1)[1].split("private void inspectPending()", 1)[0]
        self.assertIn("preview.route == KnowledgeWorkspaceRoute.Status.LEGACY_UNBOUND", owner)
        self.assertIn("preview.root.getAbsolutePath()", owner)
        self.assertIn("confirmOwner(preview, request, epoch)", owner)
        self.assertIn("KnowledgeWorkspaceOwner.confirmSelected(", owner)
        self.assertIn("() -> ownerCurrent(request, epoch)", owner)
        self.assertIn("ownerRequest.incrementAndGet()", migration)
        self.assertIn("ownerDialog.dismiss()", migration)
        self.assertNotIn("KnowledgeWorkspaceOwner.confirmSelected(", (java / "KnowledgeHubActivity.java").read_text())

    def test_portable_and_owner_confirmations_keep_original_selection_epoch(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        owner = (java / "KnowledgeWorkspaceOwner.java").read_text()
        plan = (java / "KnowledgePortableWorkspacePlan.java").read_text()
        preview = (java / "KnowledgePortableRestorePreview.java").read_text()
        pending = (java / "KnowledgePendingRestore.java").read_text()
        activity = (java / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("!KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)", owner)
        # Fresh and pending inspection must preserve the captured epoch and mode.
        self.assertIn("inspectMode(verified, privateDirectory, selectedRoot, rootKey, selectionEpoch, pending, access)", plan)
        for mode in ("false", "true"):
            self.assertIn(
                "inspectMode(verified, privateDirectory, selectedRoot, confirmedRootKey, expectedEpoch, " + mode + ", () -> true)",
                plan,
            )
        self.assertIn("this.selectionEpoch = selectionEpoch;", plan)
        self.assertIn("this.pending = pending;", plan)
        self.assertIn("!KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)", plan)
        self.assertEqual(2, plan.count("requireEpoch(expectedEpoch);"))
        self.assertIn("synchronized (KnowledgeWorkspaceOperations.LOCK)", preview)
        self.assertIn("destination, rootKey, selectionEpoch, pending, access)", preview)
        self.assertIn("KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)", preview)
        self.assertIn("root, confirmedRootKey, expectedEpoch, pending, live)", preview)
        self.assertIn("requireSame(current, missingJournal)", preview)
        self.assertIn("KnowledgePortableWorkspacePlan.requireEpoch(expectedEpoch)", pending)
        self.assertIn("inspect(context, confirmedRootKey, expectedEpoch)", pending)
        self.assertIn("portableRootEpoch = expectedEpoch", activity)
        self.assertIn("final long expectedEpoch = portableRootEpoch", activity)
        self.assertIn("portableRootEpoch = -1L", activity)

    def test_workspace_operation_barrier_and_pending_restore(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        for name in ("KnowledgePythonBridge.java", "KnowledgeMigrationActivity.java",
                     "KnowledgeMigrationRestore.java", "KnowledgeWorkspaceOwner.java"):
            self.assertIn("synchronized (KnowledgeWorkspaceOperations.LOCK)",
                          (java / name).read_text())
        route = (java / "KnowledgeWorkspaceRoute.java").read_text()
        self.assertIn('".restore-pending"', route)
        self.assertIn("if (pending.exists()) return new Selection(Status.RESTORE_PENDING, null);",
                      route)

    def test_portable_restore_ui_is_confirmed_and_does_not_fall_through(self):
        java = ROOT / "java/net/gsantner/markor/knowledge"
        activity = (java / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(result.format)", activity)
        self.assertIn("preparePortablePreview(result);\n                return;", activity)
        self.assertIn("pendingPortableRestoreUri = data.getData();", activity)
        self.assertIn("previewPortableRestore(destination);", activity)
        self.assertIn("!KnowledgeMigrationPackage.FORMAT.equals(stage.format)", activity)
        self.assertIn("KnowledgePortableRestorePreview.inspect(this, stage, destination, rootKey, expectedEpoch,", activity)
        self.assertIn("KnowledgePendingRestore.inspect(this, key, expectedEpoch)", activity)
        for forbidden in ("portableJournalInstall(", "KnowledgePendingRestore.finish(",
                          "setNotebookDirectory("):
            self.assertNotIn(forbidden, activity)
        self.assertIn("setActionsEnabled(false);", activity)
        self.assertIn("setActionsEnabled(true);", activity)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text for e in xml("res/" + folder + "/knowledge_strings.xml")}
            for key in ("pending_check", "choose_root", "preview_ready", "pending_ready",
                        "pending_unavailable", "preview_failed"):
                self.assertTrue(strings["knowledge_portable_" + key])
