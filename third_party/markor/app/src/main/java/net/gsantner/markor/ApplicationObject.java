/*#######################################################
 *
 *   Maintained 2017-2025 by Gregor Santner <gsantner AT mailbox DOT org>
 *   License of this file: Apache 2.0
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
#########################################################*/
package net.gsantner.markor;

import android.app.Application;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import net.gsantner.markor.activity.AppLockManager;
import net.gsantner.markor.activity.AppLockActivity;
import net.gsantner.markor.model.AppSettings;
import net.gsantner.markor.knowledge.KnowledgeOnnxProcessIdentity;

public class ApplicationObject extends Application {
    // Make resources not marked as unused
    @SuppressWarnings("unused")
    private static final Object[] unused_ignore = new Object[]
            {R.color.colorPrimary, R.plurals.item_selected, R.string.project_page, R.style.AppTheme_Unified, R.raw.readme};

    private static final int[] unused_ignores = new int[]{
            R.string.appearance, R.string.info, R.string.append_to_witharg, R.string.about, R.string.error_cannot_create_notebook_dir__appspecific, R.string.show_license_of_the_app, R.string.show_third_party_licenses, R.string.open_with, R.string.todo_list, R.string.task, R.string.list, R.string.history, R.string.sync, R.string.update, R.string.clear, R.string.due_date, R.string.current_date, R.string.add_task, R.string.add_x_witharg, R.string.create_note, R.string.back_to_previous_folder, R.string.app_settings, R.string.editor_settings, R.string.remember_last_folder_location_on_startup, R.string.number_of_files_witharg, R.string.main_view, R.string.contexts, R.string.projects, R.string.resources, R.string.vertical_alignment, R.string.horizontal_alignment, R.string.default_, R.string.left, R.string.right, R.string.top, R.string.bottom, R.string.center, R.string.directory, R.string.error_picture_selection, R.string.enable_undo_and_redo_be_patient, R.string.tags,
    };

    private volatile static ApplicationObject _app;
    private volatile static AppSettings _appSettings;

    public static ApplicationObject get() {
        return _app;
    }

    @Deprecated
    public static AppSettings settings() {
        return _appSettings;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // The DPKS-only ONNX service has a different isolated UID. It must not
        // initialize editor settings or WebView in that disposable worker.
        if (KnowledgeOnnxProcessIdentity.isWorker()) {
            return;
        }
        _app = this;
        _appSettings = new AppSettings(getApplicationContext());

        if (AppLockManager.isDpks(this)) {
            final Handler main = new Handler(Looper.getMainLooper());
            registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                private int started;
                private final Runnable lockAfterBackground = () -> {
                    if (started == 0) AppLockManager.onAppBackgrounded();
                };

                @Override public void onActivityCreated(Activity activity, Bundle state) { }
                @Override public void onActivityStarted(Activity activity) {
                    main.removeCallbacks(lockAfterBackground);
                    started++;
                    if (!(activity instanceof AppLockActivity)
                            && AppLockManager.needsAuthentication(activity)
                            && !AppLockManager.isCredentialFlowInProgress()
                            && !activity.isFinishing()) {
                        // This full-window activity covers even retained
                        // AlertDialogs that could sit above a content shield.
                        activity.startActivity(new Intent(activity, AppLockActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION
                                        | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                    }
                }
                @Override public void onActivityResumed(Activity activity) { }
                @Override public void onActivityPaused(Activity activity) { }
                @Override public void onActivityStopped(Activity activity) {
                    started = Math.max(0, started - 1);
                    if (started == 0) main.postDelayed(lockAfterBackground, 300);
                }
                @Override public void onActivitySaveInstanceState(Activity activity,
                                                                   Bundle state) { }
                @Override public void onActivityDestroyed(Activity activity) { }
            });
        }

        // Per https://stackoverflow.com/a/54191884/4717438
        try {
            new WebView(getApplicationContext());
        } catch (Exception ignored) {
        }
    }
}
