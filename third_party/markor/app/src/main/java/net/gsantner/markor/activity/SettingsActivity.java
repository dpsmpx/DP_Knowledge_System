/*#######################################################
 *
 *   Maintained 2017-2025 by Gregor Santner <gsantner AT mailbox DOT org>
 *   License of this file: Apache 2.0
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
#########################################################*/
package net.gsantner.markor.activity;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import net.gsantner.opoc.model.GsPreferenceWriteBarrier;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.annotation.StringRes;
import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import com.rarepebble.colorpicker.ColorPreference;

import net.gsantner.markor.R;
import net.gsantner.markor.frontend.MarkorDialogFactory;
import net.gsantner.markor.frontend.filebrowser.MarkorFileBrowserFactory;
import net.gsantner.markor.model.AppSettings;
import net.gsantner.markor.knowledge.KnowledgeWorkspaceOperations;
import net.gsantner.markor.util.BackupUtils;
import net.gsantner.markor.util.MarkorContextUtils;
import net.gsantner.markor.widget.TodoWidgetProvider;
import net.gsantner.opoc.frontend.base.GsActivityBase;
import net.gsantner.opoc.frontend.base.GsPreferenceFragmentBase;
import net.gsantner.opoc.frontend.filebrowser.GsFileBrowserOptions;
import net.gsantner.opoc.frontend.settings.GsFontPreferenceCompat;
import net.gsantner.opoc.util.GsContextUtils;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.text.SimpleDateFormat;
import java.util.Locale;

import other.writeily.widget.WrMarkorWidgetProvider;

public class SettingsActivity extends MarkorBaseActivity {
    private static final String EXTRA_EDITOR_SETTINGS = "dpks.settings.editor_only";

    /** Reuse the existing preference tree and typed engine callbacks. */
    public static void openEditorSettings(final MarkorBaseActivity activity) {
        if (!AppLockManager.isDpks(activity)) return;
        activity.startActivity(new Intent(activity, SettingsActivity.class)
                .putExtra(EXTRA_EDITOR_SETTINGS, true));
    }

    private boolean isEditorSettingsEntry() {
        return AppLockManager.isDpks(this) && getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_EDITOR_SETTINGS, false);
    }

    @SuppressWarnings("WeakerAccess")
    public static class RESULT {
        public static final int NOCHANGE = -1;
        public static final int CHANGED = 1;
        public static final int RESTART_REQ = 2;
    }

    public static int activityRetVal = RESULT.NOCHANGE;

    protected Toolbar toolbar;
    private final ExecutorService rootWorker = Executors.newSingleThreadExecutor();
    private final AtomicInteger rootRequest = new AtomicInteger();
    private volatile boolean rootForeground;
    private boolean rootPending;

    @Override
    public void onCreate(Bundle b) {
        // Must be applied before setContentView
        super.onCreate(b);

        // Load UI
        setContentView(R.layout.settings__activity);
        toolbar = findViewById(R.id.toolbar);

        // Custom code
        GsFontPreferenceCompat.additionalyCheckedFolder = new File(_appSettings.getNotebookDirectory(), ".app/fonts");
        toolbar.setTitle(isEditorSettingsEntry() ? R.string.knowledge_editor_preferences : R.string.settings);
        setSupportActionBar(findViewById(R.id.toolbar));
        toolbar.setNavigationIcon(getResources().getDrawable(R.drawable.ic_arrow_back_white_24dp));
        toolbar.setNavigationOnClickListener(view -> SettingsActivity.this.onBackPressed());
        showFragment(SettingsFragmentMaster.TAG, false);
    }

    protected void showFragment(String tag, boolean addToBackStack) {
        String toolbarTitle = getString(isEditorSettingsEntry()
                ? R.string.knowledge_editor_preferences : R.string.settings);
        GsPreferenceFragmentBase prefFrag = (GsPreferenceFragmentBase) getSupportFragmentManager().findFragmentByTag(tag);
        if (prefFrag == null) {
            switch (tag) {
                case SettingsFragmentMaster.TAG:
                default: {
                    prefFrag = new SettingsFragmentMaster();
                    toolbarTitle = prefFrag.getTitleOrDefault(toolbarTitle);
                    break;
                }
            }
        }
        toolbar.setTitle(toolbarTitle);
        FragmentTransaction t = getSupportFragmentManager().beginTransaction();
        if (addToBackStack) {
            t.addToBackStack(tag);
        }
        t.replace(R.id.settings__activity__fragment_placeholder, prefFrag, tag).commit();
    }

    @Override
    protected void onResume() {
        super.onResume();
        rootForeground = true;
    }

    @Override
    protected void onPause() {
        rootForeground = false;
        rootRequest.incrementAndGet();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        rootForeground = false;
        rootRequest.incrementAndGet();
        rootWorker.shutdownNow();
        super.onDestroy();
    }

    private boolean rootRequestCurrent(final int generation) {
        return rootForeground && rootRequest.get() == generation
                && !isAppAccessLocked() && !isFinishing() && !isDestroyed();
    }

    /** Do not wait for the journal/SAF monitor on the UI thread. */
    private void changeNotebook(final File expected, final long expectedEpoch, final File requested, final Runnable refresh) {
        if (rootPending) {
            Toast.makeText(this, R.string.knowledge_notebook_change_pending, Toast.LENGTH_SHORT).show();
            return;
        }
        final int generation = rootRequest.incrementAndGet();
        if (!rootRequestCurrent(generation)) return;
        rootPending = true;
        Toast.makeText(this, R.string.knowledge_notebook_change_pending, Toast.LENGTH_SHORT).show();
        rootWorker.submit(() -> {
            boolean changed = false;
            try {
                changed = KnowledgeWorkspaceOperations.changeSelectedRoot(expected, expectedEpoch, requested,
                        _appSettings::getNotebookDirectory, () -> rootRequestCurrent(generation),
                        root -> {
                            _appSettings.setNotebookDirectory(root);
                            _appSettings.setRecreateMainRequired(true);
                        });
            } catch (RuntimeException ignored) {
                // No path or preference contents in diagnostics.
            }
            final boolean success = changed;
            runOnUiThread(() -> {
                rootPending = false;
                if (!rootRequestCurrent(generation)) return;
                if (success) {
                    refresh.run();
                } else {
                    Toast.makeText(this, R.string.knowledge_notebook_change_failed, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    @Override
    protected void onStop() {
        setResult(activityRetVal);
        super.onStop();
    }

    public static abstract class MarkorSettingsFragment extends GsPreferenceFragmentBase<AppSettings> {
        @Override
        protected AppSettings getAppSettings(Context context) {
            return AppSettings.get(context);
        }

        @Override
        protected void onPreferenceChanged(SharedPreferences prefs, String key) {
            activityRetVal = RESULT.CHANGED;
        }

        @Override
        @SuppressWarnings("rawtypes")
        protected void onPreferenceScreenChanged(PreferenceFragmentCompat preferenceFragmentCompat, PreferenceScreen preferenceScreen) {
            super.onPreferenceScreenChanged(preferenceFragmentCompat, preferenceScreen);
            final CharSequence title = preferenceScreen.getTitle();
            final Activity activity = getActivity();
            if (activity instanceof GsActivityBase && !TextUtils.isEmpty(title)) {
                ((GsActivityBase<?, ?>) activity).setToolbarText(title);
            }
        }
    }

    @Override
    public void onBackPressed() {
        GsPreferenceFragmentBase prefFrag = (GsPreferenceFragmentBase) getSupportFragmentManager().findFragmentByTag(SettingsFragmentMaster.TAG);
        if (prefFrag != null && prefFrag.canGoBack()) {
            prefFrag.goBack();
            return;
        }
        super.onBackPressed();
    }

    public static class SettingsFragmentMaster extends MarkorSettingsFragment {
        public static final String TAG = "SettingsFragmentMaster";

        @Override
        public int getPreferenceResourceForInflation() {
            return R.xml.preferences_master;
        }

        @Override
        public String getFragmentTag() {
            return TAG;
        }

        @Override
        public void doUpdatePreferences() {
            String remove = "/storage/emulated/0/";
            updateSummary(R.string.pref_key__notebook_directory,
                    _cu.htmlToSpanned("<small><small>" + _appSettings.getNotebookDirectory().getAbsolutePath().replace(remove, "") + "</small></small>")
            );
            updateSummary(R.string.pref_key__quicknote_filepath,
                    _cu.htmlToSpanned("<small><small>" + _appSettings.getQuickNoteFile().getAbsolutePath().replace(remove, "") + "</small></small>")
            );
            updateSummary(R.string.pref_key__todo_filepath,
                    _cu.htmlToSpanned("<small><small>" + _appSettings.getTodoFile().getAbsolutePath().replace(remove, "") + "</small></small>")
            );
            updatePreference(R.string.pref_key__is_launcher_for_special_files_enabled, null,
                    ("Launcher (" + getString(R.string.special_documents) + ")"),
                    getString(R.string.app_drawer_launcher_special_files_description), true
            );
            updateSummary(R.string.pref_key__exts_to_always_open_in_this_app, _appSettings.getString(R.string.pref_key__exts_to_always_open_in_this_app, ""));

            updateSummary(R.string.pref_key__snippet_directory_path, _appSettings.getSnippetsDirectory().getAbsolutePath());

            final String fileDescFormat = _appSettings.getString(R.string.pref_key__file_description_format, "");
            if (fileDescFormat.equals("")) {
                updateSummary(R.string.pref_key__file_description_format, getString(R.string.default_));
            } else {
                updateSummary(R.string.pref_key__file_description_format, fileDescFormat);
            }

            setPreferenceVisible(R.string.pref_key__is_multi_window_enabled, Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP);
            final Context settingsContext = getContext();
            final boolean dpksSettings = settingsContext != null
                    && AppLockManager.isDpks(settingsContext);
            setPreferenceVisible(R.string.pref_key__dpks_app_setup, dpksSettings);
            if (dpksSettings) {
                updateSummary(R.string.pref_key__dpks_app_setup,
                        getString(AppLockManager.isEnabled(settingsContext)
                                ? R.string.app_setup_enabled_summary
                                : R.string.app_setup_disabled_summary));
            }

            setPreferenceVisible(R.string.pref_key__set_encryption_password, Build.VERSION.SDK_INT >= Build.VERSION_CODES.M);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && _appSettings.isDefaultPasswordSet()) {
                updateSummary(R.string.pref_key__set_encryption_password, getString(R.string.hidden_password));
            }

            final int[] experimentalKeys = new int[]{
                    R.string.pref_key__swipe_to_change_mode,
                    R.string.pref_key__todotxt__hl_delay,
                    R.string.pref_key__markdown__hl_delay_v2,
                    R.string.pref_key__tab_width_v2,
                    R.string.pref_key__editor_line_spacing,
            };
            for (final int keyId : experimentalKeys) {
                setPreferenceVisible(keyId, _appSettings.isExperimentalFeaturesEnabled());
            }

            refreshEditorColorPreferences();
            applyEditorSettingsScope();
        }

        /** Scope only the DPKS entry. Direct legacy settings remain complete.
         * Do not change roots, storage permissions, secrets, or preference
         * values merely by entering the editor settings. */
        private void applyEditorSettingsScope() {
            if (!(getActivity() instanceof SettingsActivity)
                    || !((SettingsActivity) getActivity()).isEditorSettingsEntry()) return;
            final PreferenceScreen screen = getPreferenceScreen();
            if (screen == null) return;
            for (final String section : new String[]{"dpks_section_other",
                    "dpks_section_legacy_main", "dpks_section_legacy_browser",
                    "dpks_section_storage_paths", "dpks_section_legacy_general",
                    "dpks_section_legacy_search"}) {
                final Preference group = screen.findPreference(section);
                if (group != null) group.setVisible(false);
            }
            // Experimental features gate several editor controls. Keep the
            // original preference and its dependency behavior accessible.
            // Special-file launcher management remains in legacy settings.
            setPreferenceVisible(R.string.pref_key__is_launcher_for_special_files_enabled, false);
            final Preference general = screen.findPreference("dpks_section_general");
            if (general != null) {
                general.setTitle(R.string.knowledge_editor_advanced_behavior);
                general.setSummary(R.string.knowledge_editor_advanced_behavior_summary);
            }
            if ("dpks_section_general".equals(screen.getKey())) {
                screen.setTitle(R.string.knowledge_editor_advanced_behavior);
                ((SettingsActivity) getActivity()).toolbar.setTitle(R.string.knowledge_editor_advanced_behavior);
            }
            // Language retains GsLanguagePreferenceCompat and the existing
            // restart-required handler; no Hub recreation interrupts a job.
            final Preference essential = screen.findPreference("dpks_section_essential");
            if (essential != null) essential.setVisible(true);
            // Keep the root toolbar specific without renaming nested screens.
            if (screen.getKey() == null && TextUtils.equals(screen.getTitle(), getString(R.string.settings))) {
                screen.setTitle(R.string.knowledge_editor_preferences);
                ((SettingsActivity) getActivity()).toolbar.setTitle(R.string.knowledge_editor_preferences);
            }
        }

        @SuppressLint("ApplySharedPref")
        @Override
        protected void onPreferenceChanged(final SharedPreferences prefs, final String key) {
            super.onPreferenceChanged(prefs, key);
            final Context context = getContext();
            if (context == null) {
                return;
            }

            if (eq(key, R.string.pref_key__language)) {
                activityRetVal = RESULT.RESTART_REQ;
                _appSettings.setRecreateMainRequired(true);
                if (getActivity() instanceof SettingsActivity
                        && ((SettingsActivity) getActivity()).isEditorSettingsEntry()) {
                    Toast.makeText(context, R.string.knowledge_editor_language_restart,
                            Toast.LENGTH_LONG).show();
                }
            } else if (eq(key, R.string.pref_key__app_theme)) {
                _appSettings.applyAppTheme();
                _appSettings.setRecreateMainRequired(true);
                if (getActivity() != null) {
                    getActivity().recreate();
                }
            } else if (eq(key, R.string.pref_key__theming_hide_system_statusbar)) {
                activityRetVal = RESULT.RESTART_REQ;
                _appSettings.setRecreateMainRequired(true);
            } else if (eq(key, R.string.pref_key__ui_flat_top_bottom_bars)) {
                final Activity activity = getActivity();
                if (activity instanceof MarkorBaseActivity) {
                    ((MarkorBaseActivity) activity).applyActivityBarBackgroundColors();
                }
            } else if (eq(key, R.string.pref_key__file_browser_show_dividers)) {
                _appSettings.setRecreateMainRequired(true);
            } else if (eq(key, R.string.pref_key__is_launcher_for_special_files_enabled)) {
                boolean extraLaunchersEnabled = prefs.getBoolean(key, false);
                new MarkorContextUtils(getActivity()).applySpecialLaunchersVisibility(getActivity(), extraLaunchersEnabled);
            } else if (eq(key, R.string.pref_key__file_description_format)) {
                try {
                    new SimpleDateFormat(prefs.getString(key, ""), Locale.getDefault());
                } catch (IllegalArgumentException e) {
                    Toast.makeText(getContext(), e.getLocalizedMessage() + "\n\n" + getString(R.string.loading_default_value), Toast.LENGTH_SHORT).show();
                    GsPreferenceWriteBarrier.editor(prefs.edit()).putString(key, "").commit();
                }
            } else if (eq(key, R.string.pref_key__share_into_format)) {
                try {
                    Toast.makeText(context, GsContextUtils.instance.formatDateTime(context, prefs.getString(key, ""), System.currentTimeMillis()), Toast.LENGTH_SHORT).show();
                } catch (IllegalArgumentException e) {
                    Toast.makeText(context, e.getLocalizedMessage() + "\n\n" + getString(R.string.loading_default_value), Toast.LENGTH_SHORT).show();
                }
            } else if (eq(key, R.string.pref_key__notebook_directory, R.string.pref_key__quicknote_filepath, R.string.pref_key__todo_filepath)) {
                WrMarkorWidgetProvider.updateLauncherWidgets();
                TodoWidgetProvider.updateTodoWidgets();
            }
        }

        @Override
        @SuppressWarnings({"ConstantConditions", "ConstantIfStatement", "StatementWithEmptyBody"})
        public Boolean onPreferenceClicked(Preference preference, String key, int keyResId) {
            final FragmentManager fragManager = getActivity().getSupportFragmentManager();
            switch (keyResId) {
                case R.string.pref_key__dpks_app_setup: {
                    if (getActivity() instanceof MarkorBaseActivity) {
                        AppSetupDialog.show((MarkorBaseActivity) getActivity(), false,
                                this::doUpdatePreferences);
                    }
                    return true;
                }
                case R.string.pref_key__request_external_storage: {
                    GsContextUtils.instance.requestExternalStoragePermission(getActivity());
                    return true;
                }
                case R.string.pref_key__snippet_directory_path: {
                    MarkorFileBrowserFactory.showFolderDialog(new GsFileBrowserOptions.SelectionListenerAdapter() {
                        @Override
                        public void onFsViewerSelected(String request, File file, final Integer lineNumber) {
                            _appSettings.setSnippetDirectory(file);
                            doUpdatePreferences();
                        }

                        @Override
                        public void onFsViewerConfig(GsFileBrowserOptions.Options dopt) {
                            dopt.titleText = R.string.snippet_directory;
                            dopt.rootFolder = _appSettings.getNotebookDirectory();
                        }
                    }, fragManager, getActivity());
                    return true;
                }

                case R.string.pref_key__notebook_directory: {
                    final Activity host = getActivity();
                    final boolean dpks = host instanceof SettingsActivity && AppLockManager.isDpks(host);
                    final long expectedEpoch = KnowledgeWorkspaceOperations.selectionEpoch();
                    final File expected;
                    try {
                        expected = _appSettings.getNotebookDirectory().getCanonicalFile();
                    } catch (IOException | SecurityException invalid) {
                        Toast.makeText(host, R.string.knowledge_notebook_change_failed, Toast.LENGTH_LONG).show();
                        return true;
                    }
                    MarkorFileBrowserFactory.showFolderDialog(new GsFileBrowserOptions.SelectionListenerAdapter() {
                        @Override
                        public void onFsViewerSelected(String request, File file, final Integer lineNumber) {
                            if (dpks) {
                                if (getActivity() != host) return;
                                ((SettingsActivity) host).changeNotebook(expected, expectedEpoch, file, () -> {
                                    if (getActivity() == host) doUpdatePreferences();
                                });
                            } else {
                                _appSettings.setNotebookDirectory(file);
                                _appSettings.setRecreateMainRequired(true);
                                doUpdatePreferences();
                            }
                        }

                        @Override
                        public void onFsViewerConfig(GsFileBrowserOptions.Options dopt) {
                            dopt.titleText = R.string.select_storage_folder;
                            dopt.rootFolder = _appSettings.getNotebookDirectory();
                        }
                    }, fragManager, getActivity());
                    return true;
                }
                case R.string.pref_key__quicknote_filepath: {
                    MarkorFileBrowserFactory.showFileDialog(new GsFileBrowserOptions.SelectionListenerAdapter() {
                        @Override
                        public void onFsViewerSelected(String request, File file, final Integer lineNumber) {
                            _appSettings.setQuickNoteFile(file);
                            _appSettings.setRecreateMainRequired(true);
                            doUpdatePreferences();
                        }

                        @Override
                        public void onFsViewerConfig(GsFileBrowserOptions.Options dopt) {
                            dopt.titleText = R.string.quicknote;
                            dopt.rootFolder = _appSettings.getNotebookDirectory();
                            dopt.newDirButtonEnable = false;
                        }
                    }, fragManager, getActivity(), MarkorFileBrowserFactory.IsMimeText);
                    return true;
                }
                case R.string.pref_key__todo_filepath: {
                    MarkorFileBrowserFactory.showFileDialog(new GsFileBrowserOptions.SelectionListenerAdapter() {
                        @Override
                        public void onFsViewerSelected(String request, File file, final Integer lineNumber) {
                            _appSettings.setTodoFile(file);
                            _appSettings.setRecreateMainRequired(true);
                            doUpdatePreferences();
                        }

                        @Override
                        public void onFsViewerConfig(GsFileBrowserOptions.Options dopt) {
                            dopt.titleText = R.string.todo;
                            dopt.rootFolder = _appSettings.getNotebookDirectory();
                            dopt.newDirButtonEnable = false;
                        }
                    }, fragManager, getActivity(), MarkorFileBrowserFactory.IsMimeText);
                    return true;
                }
                case R.string.pref_key__basic_color_scheme_markor: {
                    _appSettings.setEditorBasicColor(true, R.color.dark__primary_text, R.color.dark__background);
                    _appSettings.setEditorBasicColor(false, R.color.light__primary_text, R.color.light__background);
                    _appSettings.setRecreateMainRequired(true);
                    break;
                }
                case R.string.pref_key__basic_color_scheme_blackorwhite: {
                    _appSettings.setEditorBasicColor(true, R.color.white, R.color.black);
                    _appSettings.setEditorBasicColor(false, R.color.black, R.color.white);
                    _appSettings.setRecreateMainRequired(true);
                    break;
                }
                case R.string.pref_key__basic_color_scheme_solarized: {
                    _appSettings.setEditorBasicColor(true, R.color.solarized_fg, R.color.solarized_bg_dark);
                    _appSettings.setEditorBasicColor(false, R.color.solarized_fg, R.color.solarized_bg_light);
                    _appSettings.setRecreateMainRequired(true);
                    break;
                }
                case R.string.pref_key__basic_color_scheme_gruvbox: {
                    _appSettings.setEditorBasicColor(true, R.color.gruvbox_fg_dark, R.color.gruvbox_bg_dark);
                    _appSettings.setEditorBasicColor(false, R.color.gruvbox_fg_light, R.color.gruvbox_bg_light);
                    _appSettings.setRecreateMainRequired(true);
                    break;
                }
                case R.string.pref_key__basic_color_scheme_nord: {
                    _appSettings.setEditorBasicColor(true, R.color.nord_fg_dark, R.color.nord_bg_dark);
                    _appSettings.setEditorBasicColor(false, R.color.nord_fg_light, R.color.nord_bg_light);
                    _appSettings.setRecreateMainRequired(true);
                    break;
                }
                case R.string.pref_key__basic_color_scheme_greenscale: {
                    _appSettings.setEditorBasicColor(true, R.color.green_dark, R.color.black);
                    _appSettings.setEditorBasicColor(false, R.color.green_light, R.color.white);
                    _appSettings.setRecreateMainRequired(true);
                    break;
                }
                case R.string.pref_key__basic_color_scheme_sepia: {
                    _appSettings.setEditorBasicColor(true, R.color.sepia_bg_light__fg_dark, R.color.sepia_fg_light__bg_dark);
                    _appSettings.setEditorBasicColor(false, R.color.sepia_fg_light__bg_dark, R.color.sepia_bg_light__fg_dark);
                    _appSettings.setRecreateMainRequired(true);
                    break;
                }
                case R.string.pref_key__plaintext__reorder_actions:
                case R.string.pref_key__asciidoc__reorder_actions:
                case R.string.pref_key__markdown__reorder_actions:
                case R.string.pref_key__wikitext_reorder_actions:
                case R.string.pref_key__orgmode__reorder_actions:
                case R.string.pref_key__todotxt__reorder_actions: {
                    startActivity(new Intent(getActivity(), ActionButtonSettingsActivity.class).putExtra(ActionButtonSettingsActivity.EXTRA_FORMAT_KEY, keyResId));
                    break;
                }
                case R.string.pref_key__set_encryption_password: {
                    MarkorDialogFactory.showSetPasswordDialog(getActivity());
                    break;
                }
                case R.string.pref_key__backup_settings: {
                    BackupUtils.showBackupWriteToDialog(getContext(), getFragmentManager());
                    break;
                }
                case R.string.pref_key__restore_settings: {
                    BackupUtils.showBackupSelectFromDialog(getContext(), getFragmentManager());
                    break;
                }
            }

            if (key.startsWith("pref_key__editor_basic_color_scheme") && !key.contains("_fg_") && !key.contains("_bg_")) {
                _appSettings.setRecreateMainRequired(true);
                doUpdatePreferences();
            }
            return null;
        }

        @Override
        public boolean isDividerVisible() {
            return false;
        }

        private void refreshEditorColorPreferences() {
            updateColorPreference(R.string.pref_key__basic_color_scheme__bg_light, _appSettings.getInt(R.string.pref_key__basic_color_scheme__bg_light, _cu.rcolor(getContext(), R.color.background)));
            updateColorPreference(R.string.pref_key__basic_color_scheme__fg_light, _appSettings.getInt(R.string.pref_key__basic_color_scheme__fg_light, _cu.rcolor(getContext(), R.color.primary_text)));
            updateColorPreference(R.string.pref_key__basic_color_scheme__bg_dark, _appSettings.getInt(R.string.pref_key__basic_color_scheme__bg_dark, _cu.rcolor(getContext(), R.color.background)));
            updateColorPreference(R.string.pref_key__basic_color_scheme__fg_dark, _appSettings.getInt(R.string.pref_key__basic_color_scheme__fg_dark, _cu.rcolor(getContext(), R.color.primary_text)));
        }

        private void updateColorPreference(@StringRes int key, int color) {
            Preference pref = findPreference(key);
            if (pref instanceof ColorPreference) {
                try {
                    ((ColorPreference) pref).setColor(color);
                } catch (Exception ignored) {
                }
            }
        }
    }
}
