/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.activity;

import android.content.Intent;
import android.provider.Settings;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;

import net.gsantner.markor.R;
import net.gsantner.markor.knowledge.KnowledgeNotesMode;
import net.gsantner.markor.knowledge.KnowledgePrivateNotesActivity;
import net.gsantner.markor.knowledge.KnowledgeSettingsTransferActivity;
import net.gsantner.markor.knowledge.KnowledgeMigrationActivity;
import net.gsantner.markor.knowledge.KnowledgeAppUpdateActivity;
import net.gsantner.markor.model.AppSettings;

/**
 * Reusable setup surface. Keep new initial/regular app preferences together;
 * first-run and regular Settings share the privacy controls and save logic.
 */
public final class AppSetupDialog {
    private AppSetupDialog() { }

    public static void show(final MarkorBaseActivity activity, final boolean firstRun) {
        show(activity, firstRun, null);
    }

    public static void show(final MarkorBaseActivity activity, final boolean firstRun,
                            final Runnable onSaved) {
        showInternal(activity, firstRun, onSaved, !firstRun);
    }

    /** The DPKS Hub owns data exchange and update navigation separately. */
    public static void showPrivacyOnly(final MarkorBaseActivity activity) {
        showInternal(activity, false, null, false);
    }

    private static void showInternal(final MarkorBaseActivity activity, final boolean firstRun,
                                     final Runnable onSaved, final boolean includeDataTools) {
        if (!AppLockManager.isDpks(activity) || activity.isFinishing()
                || activity.isDestroyed() || activity.isAppAccessLocked()) return;

        final int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        final LinearLayout contents = new LinearLayout(activity);
        contents.setOrientation(LinearLayout.VERTICAL);
        contents.setPadding(pad, pad / 2, pad, pad / 2);

        final TextView privacy = new TextView(activity);
        privacy.setText(R.string.app_setup_privacy_intro);
        contents.addView(privacy);

        final SwitchCompat deviceLock = new SwitchCompat(activity);
        deviceLock.setText(R.string.app_setup_device_lock);
        deviceLock.setChecked(AppLockManager.isEnabled(activity));
        contents.addView(deviceLock, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView lockExplanation = new TextView(activity);
        lockExplanation.setText(R.string.app_setup_device_lock_detail);
        lockExplanation.setPadding(0, 0, 0, pad);
        contents.addView(lockExplanation);

        final SwitchCompat privateNotes = new SwitchCompat(activity);
        privateNotes.setText(R.string.private_notes_toggle);
        privateNotes.setChecked(KnowledgeNotesMode.isPrivate(activity));
        contents.addView(privateNotes);
        final TextView privateExplanation = new TextView(activity);
        privateExplanation.setText(R.string.private_notes_toggle_detail);
        privateExplanation.setPadding(0, 0, 0, pad);
        contents.addView(privateExplanation);

        final SwitchCompat screenshots = new SwitchCompat(activity);
        screenshots.setText(R.string.app_setup_screenshots);
        screenshots.setChecked(AppSettings.get(activity).isDisallowScreenshots());
        contents.addView(screenshots);
        final TextView screenshotExplanation = new TextView(activity);
        screenshotExplanation.setText(R.string.app_setup_screenshots_detail);
        contents.addView(screenshotExplanation);

        // Legacy settings/private notebook callers retain their data routes.
        if (includeDataTools) {
            final Button transfer = new Button(activity);
            transfer.setText(R.string.private_settings_transfer_title);
            transfer.setOnClickListener(view -> activity.startActivity(new Intent(activity,
                    KnowledgeSettingsTransferActivity.class)));
            contents.addView(transfer);

            final Button migration = new Button(activity);
            migration.setText(R.string.knowledge_migration_title);
            migration.setOnClickListener(view -> activity.startActivity(new Intent(activity,
                    KnowledgeMigrationActivity.class)));
            contents.addView(migration);

            final Button updates = new Button(activity);
            updates.setText(R.string.knowledge_update_title);
            updates.setOnClickListener(view -> activity.startActivity(new Intent(activity,
                    KnowledgeAppUpdateActivity.class)));
            contents.addView(updates);
        }

        final ScrollView scroll = new ScrollView(activity);
        scroll.addView(contents);
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(firstRun ? R.string.app_setup_welcome_title
                        : R.string.app_setup_title)
                .setView(scroll)
                .setNegativeButton(firstRun ? R.string.app_setup_later
                        : android.R.string.cancel, null)
                .setPositiveButton(R.string.app_setup_save, null)
                .create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    final boolean requestedLock = deviceLock.isChecked();
                    final boolean currentlyLocked = AppLockManager.isEnabled(activity);
                    final Runnable save = () -> {
                        if (requestedLock != currentlyLocked
                                && !AppLockManager.applyVerifiedSetting(activity, requestedLock)) {
                            Toast.makeText(activity, R.string.app_setup_save_failed,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        AppSettings.get(activity).setDisallowScreenshots(screenshots.isChecked());
                        final boolean privateBefore = KnowledgeNotesMode.isPrivate(activity);
                        try {
                            KnowledgeNotesMode.setPrivate(activity, privateNotes.isChecked());
                        } catch (IllegalStateException failed) {
                            Toast.makeText(activity, R.string.app_setup_save_failed,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        activity.refreshAppLockShield();
                        if (onSaved != null) onSaved.run();
                        dialog.dismiss();
                        if (privateNotes.isChecked() && !privateBefore) {
                            activity.startActivity(new Intent(activity,
                                    KnowledgePrivateNotesActivity.class).addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                        } else if (!privateNotes.isChecked() && privateBefore) {
                            activity.startActivity(new Intent(activity,
                                    MainActivity.class).addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                        }
                    };
                    if (requestedLock == currentlyLocked) {
                        save.run();
                        return;
                    }
                    if (!AppLockManager.isDeviceSecure(activity)) {
                        new AlertDialog.Builder(activity)
                                .setTitle(R.string.app_setup_no_device_lock_title)
                                .setMessage(R.string.app_setup_no_device_lock_message)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.app_lock_device_settings,
                                        (d, w) -> activity.startActivity(new Intent(
                                                Settings.ACTION_SECURITY_SETTINGS)))
                                .show();
                        return;
                    }
                    activity.confirmDeviceCredential(save, () -> {
                        if (activity.isAppAccessLocked()) dialog.dismiss();
                    });
                }));
        dialog.show();
        if (firstRun) AppLockManager.markSetupOffered(activity);
    }
}
