"""Structural safety checks for the optional DPKS device-credential privacy gate.

These cannot replace real Android device authentication and lifecycle QA.
"""
from pathlib import Path
from xml.etree import ElementTree as ET
import unittest


ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app"
JAVA = ROOT / "src/main/java/net/gsantner/markor"


def source(relative: str) -> str:
    return (JAVA / relative).read_text()


class AppLockWiringTests(unittest.TestCase):
    def test_credential_is_system_owned_and_cancellation_fails_closed(self):
        activity = source("activity/MarkorBaseActivity.java")
        self.assertIn("createConfirmDeviceCredentialIntent(", activity)
        self.assertIn("Activity.RESULT_OK", activity)
        self.assertIn("AppLockManager.isDeviceSecure(this)", activity)
        self.assertIn("credentialLauncher.launch(intent)", activity)
        self.assertIn("lastAutomaticChallengeEpoch", activity)
        self.assertIn("refreshAppLockShield();", activity)
        self.assertNotIn("putString(\"pin\"", activity)

    def test_lock_is_opt_in_process_local_and_relocks_only_after_app_background(self):
        manager = source("activity/AppLockManager.java")
        state = source("activity/AppLockSession.java")
        app = source("ApplicationObject.java")
        self.assertIn('getBoolean(LOCK_ENABLED, false)', manager)
        self.assertIn('getBoolean(SETUP_OFFERED, false)', manager)
        self.assertIn('edit().putBoolean(LOCK_ENABLED, enabled).commit()', manager)
        self.assertIn('SESSION.preferenceChanged()', manager)
        self.assertIn('authenticated = false;', state)
        self.assertIn('epoch++;', state)
        self.assertIn('registerActivityLifecycleCallbacks(', app)
        self.assertIn('if (started == 0 && !activity.isChangingConfigurations())', app)
        self.assertIn('AppLockManager.onAppBackgrounded();', app)
        self.assertNotIn('postDelayed(lockAfterBackground', app)
        self.assertIn('new Intent(activity, AppLockActivity.class)', app)
        self.assertIn('!AppLockManager.isCredentialFlowInProgress()', app)
        self.assertIn('KnowledgeOnnxProcessIdentity.isWorker()', app)
        self.assertNotIn('onAppBackgrounded();\n        _app', app)

    def test_all_sensitive_activities_share_opaque_gate_and_secure_window(self):
        base = source("activity/MarkorBaseActivity.java")
        top = source("activity/AppLockActivity.java")
        manifest = (ROOT / 'src/main/AndroidManifest.xml').read_text()
        self.assertIn('onContentChanged()', base)
        self.assertIn('new FrameLayout(this)', base)
        self.assertIn('shield.setClickable(true)', base)
        self.assertIn('appLockShield.bringToFront()', base)
        self.assertIn('IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS', base)
        self.assertIn('getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE)', base)
        self.assertIn('AppLockManager.isEnabled(this) || _appSettings.isDisallowScreenshots()', base)
        self.assertIn('extends MarkorBaseActivity', top)
        self.assertIn('finishAffinity()', top)
        self.assertIn('android:name=".activity.AppLockActivity"', manifest)
        self.assertIn('android:exported="false"', manifest)
        self.assertIn('class MainActivity extends MarkorBaseActivity',
                      source('activity/MainActivity.java'))
        self.assertIn('class DocumentActivity extends MarkorBaseActivity',
                      source('activity/DocumentActivity.java'))
        self.assertIn('extends MarkorBaseActivity',
                      source('knowledge/KnowledgeHubActivity.java'))
        self.assertIn('extends MarkorBaseActivity',
                      source('knowledge/KnowledgeBooksActivity.java'))
        self.assertIn('FLAG_SECURE', source('knowledge/KnowledgeBooksActivity.java'))
        self.assertIn('extends DocumentActivity',
                      source('knowledge/KnowledgeDocumentActivity.java'))
        self.assertIn('extends MarkorBaseActivity',
                      source('activity/openeditor/OpenEditorActivity.java'))
        hub = source('knowledge/KnowledgeHubActivity.java')
        self.assertIn('if (isAppAccessLocked()) {', hub)
        self.assertIn('deferredInitialKnowledgeSetup = true;', hub)
        self.assertIn('finishInitialKnowledgeSetup(previous)', hub)
        main = source('activity/MainActivity.java')
        self.assertIn('if (isAppAccessLocked()) return;', main)
        self.assertIn('protected void onAppUnlocked()', main)

    def test_first_run_and_settings_use_the_same_modular_setup(self):
        dialog = source('activity/AppSetupDialog.java')
        base = source('activity/MarkorBaseActivity.java')
        settings = source('activity/SettingsActivity.java')
        xml = (ROOT / 'src/main/res/xml/preferences_master.xml').read_text()
        hub = source('knowledge/KnowledgeHubActivity.java')
        hub_layout = (ROOT / 'src/main/res/layout/knowledge__activity.xml').read_text()
        self.assertIn('IntroActivity.isFirstStart(this)', base)
        self.assertIn('this instanceof MainActivity && IntroActivity.isFirstStart(this)', base)
        self.assertIn('AppSetupDialog.show(this, true)', base)
        self.assertIn('AppSetupDialog.show((MarkorBaseActivity) getActivity(), false,', settings)
        self.assertIn('AppLockManager.markSetupOffered(activity)', dialog)
        self.assertIn('confirmDeviceCredential(save,', dialog)
        self.assertIn('setDisallowScreenshots(screenshots.isChecked())', dialog)
        self.assertIn('pref_key__dpks_app_setup', xml)
        self.assertIn('AppSetupDialog.showPrivacyOnly(this)', hub)
        self.assertIn('knowledge_open_privacy_setup', hub_layout)
        ET.parse(ROOT / 'src/main/res/layout/knowledge__activity.xml')

    def test_first_run_and_hub_privacy_exclude_nonprivacy_tools(self):
        dialog = source('activity/AppSetupDialog.java')
        self.assertIn('showInternal(activity, firstRun, onSaved, !firstRun)', dialog)
        self.assertIn('showInternal(activity, false, null, false)', dialog)
        self.assertIn('activity.isAppAccessLocked()', dialog)
        data = dialog.split('if (includeDataTools) {', 1)[1].split(
            'final ScrollView scroll', 1)[0]
        for target in ('KnowledgeSettingsTransferActivity',
                       'KnowledgeMigrationActivity', 'KnowledgeAppUpdateActivity'):
            self.assertIn(target + '.class', data)
            self.assertEqual(1, dialog.count(target + '.class'))
        for control in ('deviceLock', 'privateNotes', 'screenshots'):
            self.assertIn(control + '.isChecked()', dialog)

    def test_lock_masks_both_widget_contents_and_rebuilds_remote_views(self):
        todo = source('widget/TodoWidgetRemoteViewsFactory.java')
        todo_provider = source('widget/TodoWidgetProvider.java')
        folder = (ROOT / 'thirdparty/java/other/writeily/widget/WrFilesWidgetFactory.java').read_text()
        folder_provider = (ROOT / 'thirdparty/java/other/writeily/widget/WrMarkorWidgetProvider.java').read_text()
        for text in (todo, folder):
            self.assertIn('AppLockManager.isEnabled(_context)', text)
            self.assertIn('onDataSetChanged()', text)
        for text in (todo_provider, folder_provider):
            self.assertIn('protectedWidget ? View.GONE : View.VISIBLE', text)
            self.assertIn('protectedWidget ? View.VISIBLE : View.GONE', text)
            self.assertIn('new ', text)
            self.assertIn('new Intent(context, MainActivity.class)', text)
        self.assertIn('if (!protectedWidget) notesListIntent.putExtra(', folder_provider)

    def test_english_and_russian_setup_are_localized(self):
        original = ET.parse(ROOT / 'src/main/res/values/strings.xml').getroot()
        russian = ET.parse(ROOT / 'src/main/res/values-ru/strings.xml').getroot()
        en = {s.attrib.get('name') for s in original.findall('string')}
        ru = {s.attrib.get('name') for s in russian.findall('string')}
        keys = {'app_setup_title', 'app_setup_welcome_title',
                'app_setup_device_lock', 'app_setup_device_lock_detail',
                'app_setup_screenshots', 'app_setup_no_device_lock_message',
                'app_lock_locked_title', 'app_lock_unlock', 'app_lock_exit'}
        self.assertTrue(keys <= en)
        self.assertTrue(keys <= ru)


if __name__ == '__main__':
    unittest.main()
