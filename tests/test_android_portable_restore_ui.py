"""V2 UI routes use explicit separate confirmation and foreground guards."""
import unittest
from pathlib import Path
JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


class PortableRestoreUiTests(unittest.TestCase):
    def test_saf_pending_route_and_lifecycle_guard(self):
        code = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        self.assertIn("if (!ownerForeground || pendingPortableRestoreUri == null || busy) return;", code)
        self.assertIn("route.status == KnowledgeWorkspaceRoute.Status.RESTORE_PENDING", code)
        self.assertIn("KnowledgePortableRestoreResume.inspect(this, stage, destination, rootKey, expectedEpoch)", code)
        self.assertIn("verified == stage && portableRestoreSession && ownerCurrent(request, epoch)", code)
        pause = code.split("protected void onPause()", 1)[1].split("private boolean ownerCurrent", 1)[0]
        self.assertLess(pause.index("ownerRequest.incrementAndGet()"), pause.index("releaseStage()"))
        self.assertIn("if (portableRestoreSession && !portableRestorePickerActive) releaseStage();", pause)

    def test_confirmation_and_activation_are_separate(self):
        code = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        install = code.split("private void installPortable(", 1)[1].split("private void showPortableFinish(", 1)[0]
        self.assertIn("if (busy || !portableCurrent(stage, request, epoch)) return;", install)
        self.assertIn("() -> ownerCurrent(request, epoch)", install)
        self.assertIn("KnowledgePortableRestorePrepare.prepare(", install)
        self.assertIn("KnowledgePortableRestoreResume.resume(", install)
        self.assertNotIn("KnowledgePortableRestoreFinish.finish(", install)
        self.assertIn("showPortableFinish(stage, destination, completed, request)", install)
        confirm = code.split("private void showPortableFinish(", 1)[1].split("private void finishPortable(", 1)[0]
        self.assertIn("KnowledgePortableRestoreFinish.requireComplete(", confirm)
        self.assertIn("R.string.knowledge_portable_finish_action", confirm)
        self.assertIn("(d, w) -> finishPortable(", confirm)
        self.assertIn("completed.privateData.settingsEntries", confirm)
        self.assertIn("R.string.knowledge_portable_finish_later", confirm)
        self.assertIn("completed.packageSha, true, true, () -> ownerCurrent(request, epoch)", code)

    def test_pre_picker_stage_is_invalidated_and_only_explicit_picker_retains_it(self):
        code = (JAVA / "KnowledgeMigrationActivity.java").read_text()
        auth = code.split("private void inspectImport(", 1)[1].split("private void preparePortablePreview(", 1)[0]
        self.assertIn("if (!ownerCurrent(request, epoch))", auth)
        prepare = code.split("private void preparePortablePreview(", 1)[1].split("private void startPortableRestoreIfReady(", 1)[0]
        self.assertLess(prepare.index("portableRestoreSession = true;"), prepare.index("execute("))
        self.assertIn("if (!portableCurrent(stage, request, expectedEpoch))", prepare)
        self.assertLess(prepare.index("portableRestorePickerActive = true;"), prepare.index("startActivityForResult(intent, DESTINATION_TREE)"))
        self.assertIn("catch (RuntimeException unavailable)", prepare)
        result = code.split("protected void onActivityResult(", 1)[1].split("private interface KeyAction", 1)[0]
        self.assertIn("final boolean expected = portableRestorePickerActive;", result)
        self.assertIn("portableRestorePickerActive = false;", result)
        self.assertIn("!KnowledgeWorkspaceOperations.isSelectionCurrent(portableRootEpoch)", result)
        self.assertLess(result.index("releaseStage();"), result.index("pendingPortableRestoreUri = data.getData();"))
        cleanup = code.split("private void releaseStage()", 1)[1].split("private void clearExportKey()", 1)[0]
        self.assertIn("portableRestorePickerActive = false;", cleanup)
