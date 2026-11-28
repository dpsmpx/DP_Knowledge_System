package net.gsantner.markor.activity;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.widget.Toolbar;

import net.gsantner.markor.R;
import net.gsantner.markor.activity.openeditor.OpenEditorActivity;
import net.gsantner.markor.knowledge.KnowledgeHubActivity;
import net.gsantner.markor.model.AppSettings;
import net.gsantner.markor.util.MarkorContextUtils;
import net.gsantner.opoc.frontend.base.GsActivityBase;
import net.gsantner.opoc.frontend.base.GsFragmentBase;

import java.util.IdentityHashMap;
import java.util.Map;

public abstract class MarkorBaseActivity extends GsActivityBase<AppSettings, MarkorContextUtils> {
    private static final String STATE_CREDENTIAL_WAITING = "dpks_device_credential_waiting";
    private FrameLayout appLockShield;
    private final Map<View, Integer> obscuredAccessibility = new IdentityHashMap<>();
    private int lastAutomaticChallengeEpoch = -1;
    private Runnable credentialSuccess;
    private Runnable credentialFailure;
    private boolean awaitingRestoredCredential;
    private final ActivityResultLauncher<Intent> credentialLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                final Runnable success = credentialSuccess;
                final Runnable failure = credentialFailure;
                credentialSuccess = null;
                credentialFailure = null;
                awaitingRestoredCredential = false;
                AppLockManager.endCredentialFlow();
                if (result.getResultCode() != Activity.RESULT_OK) {
                    // The system credential activity itself may have sent our
                    // task to background. Do not immediately re-prompt after
                    // Cancel; the explicit Unlock button remains available.
                    lastAutomaticChallengeEpoch = AppLockManager.challengeEpoch();
                }
                if (success != null && result.getResultCode() == Activity.RESULT_OK
                        && AppLockManager.isDeviceSecure(this)) {
                    success.run();
                } else if (success == null && result.getResultCode() == Activity.RESULT_OK
                        && AppLockManager.isDeviceSecure(this) && isAppAccessLocked()) {
                    // After activity recreation, only a genuine OS credential
                    // RESULT_OK may restore access. A settings toggle is never
                    // applied without its original verified callback.
                    AppLockManager.authenticate();
                    onAppUnlocked();
                } else if (failure != null) {
                    failure.run();
                }
                refreshAppLockShield();
                if (isAppAccessLocked() && !(this instanceof AppLockActivity)
                        && !isFinishing() && !isDestroyed()) {
                    startActivity(new Intent(this, AppLockActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION
                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                }
            });

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (savedInstanceState != null && savedInstanceState.getBoolean(
                STATE_CREDENTIAL_WAITING, false)) {
            awaitingRestoredCredential = true;
            lastAutomaticChallengeEpoch = AppLockManager.challengeEpoch();
        }

        _appSettings.applyAppTheme();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setEnterTransition(null);
            getWindow().setExitTransition(null);
        }
        _cu.setAppLanguage(this, _appSettings.getLanguage());
        if (_appSettings.isHideSystemStatusbar()) {
            getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
    }

    @Override
    protected void onSaveInstanceState(final Bundle outState) {
        outState.putBoolean(STATE_CREDENTIAL_WAITING,
                credentialSuccess != null || awaitingRestoredCredential);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        if (isFinishing() && credentialSuccess != null) {
            AppLockManager.endCredentialFlow();
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyActivityBarBackgroundColors();
        refreshAppLockShield();
        if (AppLockManager.needsAuthentication(this)) {
            getWindow().getDecorView().post(this::promptForAppUnlock);
        }
    }

    @Override
    public void onContentChanged() {
        super.onContentChanged();
        refreshAppLockShield();
    }

    @Override
    public void onWindowFocusChanged(final boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) getWindow().getDecorView().post(() -> {
            promptForAppUnlock();
            maybeShowFirstRunSetup();
        });
    }

    protected boolean isAppAccessLocked() {
        return AppLockManager.needsAuthentication(this);
    }

    /** Activities with deferred work can continue only after the UI has been unlocked. */
    protected void onAppUnlocked() { }

    /** The same modular setup dialog is reachable from the main Settings screen. */
    private void maybeShowFirstRunSetup() {
        if (!AppLockManager.isDpks(this) || isFinishing() || isDestroyed()
                || !hasWindowFocus() || isAppAccessLocked()
                || AppLockManager.isSetupOffered(this)) return;
        if (!(this instanceof MainActivity) && !(this instanceof DocumentActivity)
                && !(this instanceof KnowledgeHubActivity)
                && !(this instanceof OpenEditorActivity)) return;
        // The launcher still runs the inherited Intro slides first. A note
        // opened directly from a file manager/share target must not have to
        // visit the launcher before receiving the initial privacy offer.
        if (this instanceof MainActivity && IntroActivity.isFirstStart(this)) return;
        AppSetupDialog.show(this, true);
    }

    /**
     * Use Android's credential activity: no password, pattern or PIN is ever
     * collected, stored or compared by DPKS. RESULT_CANCELED is fail-closed.
     */
    public final boolean confirmDeviceCredential(final Runnable onSuccess,
                                                 final Runnable onFailure) {
        if (credentialSuccess != null) return false;
        final KeyguardManager manager = (KeyguardManager) getSystemService(
                Context.KEYGUARD_SERVICE);
        if (manager == null || !AppLockManager.isDeviceSecure(this)) {
            if (onFailure != null) onFailure.run();
            return false;
        }
        final Intent intent = manager.createConfirmDeviceCredentialIntent(
                getString(R.string.app_lock_auth_title),
                getString(R.string.app_lock_auth_message));
        if (intent == null) {
            if (onFailure != null) onFailure.run();
            return false;
        }
        if (!AppLockManager.beginCredentialFlow()) return false;
        credentialSuccess = onSuccess;
        credentialFailure = onFailure;
        try {
            credentialLauncher.launch(intent);
            return true;
        } catch (RuntimeException unavailable) {
            credentialSuccess = null;
            credentialFailure = null;
            AppLockManager.endCredentialFlow();
            if (onFailure != null) onFailure.run();
            return false;
        }
    }

    private void promptForAppUnlock() {
        if (!(this instanceof AppLockActivity) || !isAppAccessLocked()
                || isFinishing() || isDestroyed() || !hasWindowFocus()
                || credentialSuccess != null || awaitingRestoredCredential) return;
        final int epoch = AppLockManager.challengeEpoch();
        if (lastAutomaticChallengeEpoch == epoch) return;
        lastAutomaticChallengeEpoch = epoch;
        confirmDeviceCredential(() -> {
            AppLockManager.authenticate();
            refreshAppLockShield();
            onAppUnlocked();
            maybeShowFirstRunSetup();
        }, this::refreshAppLockShield);
    }

    /** Opaque, touch-blocking view is installed before the activity's first draw. */
    public final void refreshAppLockShield() {
        if (!AppLockManager.isDpks(this)) return;
        if (_appSettings != null) {
            if (AppLockManager.isEnabled(this) || _appSettings.isDisallowScreenshots()) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }
        }
        final ViewGroup content = findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) return;
        if (appLockShield == null) {
            appLockShield = createAppLockShield();
        }
        if (appLockShield.getParent() != content) {
            if (appLockShield.getParent() instanceof ViewGroup) {
                ((ViewGroup) appLockShield.getParent()).removeView(appLockShield);
            }
            content.addView(appLockShield, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        final boolean locked = isAppAccessLocked();
        appLockShield.setVisibility(locked ? View.VISIBLE : View.GONE);
        appLockShield.bringToFront();
        if (locked) {
            // Do not let TalkBack or keyboard focus traverse private note text
            // underneath the shield.
            for (int i = 0; i < content.getChildCount(); i++) {
                final View child = content.getChildAt(i);
                if (child == appLockShield) continue;
                if (!obscuredAccessibility.containsKey(child)) {
                    obscuredAccessibility.put(child, child.getImportantForAccessibility());
                }
                child.setImportantForAccessibility(
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
            appLockShield.requestFocus();
        } else {
            for (final Map.Entry<View, Integer> entry : obscuredAccessibility.entrySet()) {
                entry.getKey().setImportantForAccessibility(entry.getValue());
            }
            obscuredAccessibility.clear();
        }
    }

    private FrameLayout createAppLockShield() {
        final FrameLayout shield = new FrameLayout(this);
        shield.setBackgroundColor(Color.rgb(18, 23, 32));
        shield.setClickable(true);
        shield.setFocusable(true);
        shield.setContentDescription(getString(R.string.app_lock_locked_title));

        final LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        final int spacing = (int) (20 * getResources().getDisplayMetrics().density);
        panel.setPadding(spacing, spacing, spacing, spacing);
        final TextView title = new TextView(this);
        title.setText(R.string.app_lock_locked_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setGravity(Gravity.CENTER);
        panel.addView(title);
        final TextView description = new TextView(this);
        description.setText(R.string.app_lock_locked_message);
        description.setTextColor(Color.LTGRAY);
        description.setGravity(Gravity.CENTER);
        description.setPadding(0, spacing / 2, 0, spacing);
        panel.addView(description);
        final Button retry = new Button(this);
        retry.setText(R.string.app_lock_unlock);
        retry.setOnClickListener(view -> confirmDeviceCredential(() -> {
            AppLockManager.authenticate();
            refreshAppLockShield();
            onAppUnlocked();
            maybeShowFirstRunSetup();
        }, this::refreshAppLockShield));
        panel.addView(retry);
        final Button deviceSecurity = new Button(this);
        deviceSecurity.setText(R.string.app_lock_device_settings);
        deviceSecurity.setOnClickListener(view -> startActivity(
                new Intent(Settings.ACTION_SECURITY_SETTINGS)));
        panel.addView(deviceSecurity);
        final Button exit = new Button(this);
        exit.setText(R.string.app_lock_exit);
        exit.setOnClickListener(view -> finishAffinity());
        panel.addView(exit);
        shield.addView(panel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        return shield;
    }

    protected boolean onReceiveKeyPress(GsFragmentBase fragment, int keyCode, KeyEvent event) {
        return fragment.onReceiveKeyPress(keyCode, event);
    }

    @Override
    public Integer getNewNavigationBarColor() {
        return Color.BLACK;
    }

    @Override
    public Integer getNewActivityBackgroundColor() {
        return _appSettings.getAppThemeName().contains("black") ? Color.BLACK : null;
    }

    public void applyActivityBarBackgroundColors() {
        final int backgroundColor = _appSettings.getConfiguredBarBackgroundColor();

        final Toolbar toolbar = findViewById(R.id.toolbar);
        if (toolbar != null) {
            toolbar.setBackgroundColor(backgroundColor);
        }

        _cu.setStatusbarColor(this, backgroundColor);
    }

    @Override
    protected AppSettings createAppSettingsInstance() {
        return new AppSettings(this);
    }

    @Override
    protected MarkorContextUtils createContextUtilsInstance() {
        return new MarkorContextUtils(this);
    }

    @Override
    public Boolean isFlagSecure() {
        return AppLockManager.isEnabled(this) || _appSettings.isDisallowScreenshots();
    }
}
