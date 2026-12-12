/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import net.gsantner.markor.BuildConfig;
import net.gsantner.markor.knowledge.KnowledgeGitHubUpdates.Available;
import net.gsantner.markor.activity.MarkorBaseActivity;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** User-consented GitHub Releases check, verified download and system installation. */
public final class KnowledgeAppUpdateActivity extends MarkorBaseActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Available available;
    private File downloaded;
    private Button checkButton;
    private Button downloadButton;
    private Button installButton;
    private TextView status;
    private boolean busy;
    private int generation;

    @Override
    protected void onCreate(@Nullable final Bundle state) {
        super.onCreate(state);
        if (!KnowledgeGitHubUpdates.isDpks()) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        final int pad = (int) (20 * getResources().getDisplayMetrics().density);
        final LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(pad, pad, pad, pad);
        final TextView title = new TextView(this);
        title.setText("Обновления DPKS из GitHub Releases");
        title.setTextSize(22);
        page.addView(title);
        final TextView description = new TextView(this);
        description.setText("Текущая версия: " + BuildConfig.VERSION_NAME + " ("
                + BuildConfig.VERSION_CODE + ").\n\n"
                + "Проверка запускается только по вашей кнопке. Устанавливаются только "
                + "новые APK пакета com.dpsmpx.dpks с совпадающим SHA-256 и подписью "
                + "установленного приложения. Выпуски-предпросмотры могут содержать "
                + "незавершённые функции. Перед обновлением сохраните пакет миграции.");
        page.addView(description);

        checkButton = new Button(this);
        checkButton.setText("Проверить GitHub Releases");
        checkButton.setOnClickListener(view -> check());
        page.addView(checkButton);
        downloadButton = new Button(this);
        downloadButton.setText("Скачать и проверить APK");
        downloadButton.setEnabled(false);
        downloadButton.setOnClickListener(view -> download());
        page.addView(downloadButton);
        installButton = new Button(this);
        installButton.setText("Открыть системную установку");
        installButton.setEnabled(false);
        installButton.setOnClickListener(view -> confirmInstall());
        page.addView(installButton);
        status = new TextView(this);
        status.setText("Обновления не проверялись. Приложение ничего не скачивает автоматически.");
        page.addView(status);

        final ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
        worker.submit(this::pruneOldDownloads);
    }

    private void check() {
        if (busy) return;
        available = null;
        downloaded = null;
        execute("Проверяю опубликованные подписанные DPKS Releases…",
                KnowledgeGitHubUpdates::check, result -> {
                    available = result;
                    if (result == null) {
                        status.setText("Более новой совместимой подписанной сборки пока нет. "
                                + "Старые релизы без манифеста обновления не предлагаются.");
                    } else {
                        status.setText("Найдена версия: " + result.versionName
                                + " (" + result.versionCode + "), GitHub tag: "
                                + result.tag + ". Размер: " + mib(result.bytes)
                                + " МиБ. " + (result.prerelease
                                ? "Это предварительная тестовая версия."
                                : "Это обычный релиз."));
                    }
                    refresh();
                }, error -> failure("Не удалось проверить GitHub Releases", error));
    }

    private void download() {
        if (busy || available == null) return;
        final Available selection = available;
        new AlertDialog.Builder(this)
                .setTitle("Скачать обновление?")
                .setMessage("Версия " + selection.versionName + " (" + selection.versionCode
                        + "), размер " + mib(selection.bytes) + " МиБ. "
                        + "Загрузка пойдёт с GitHub; затем APK, SHA-256 и сертификат "
                        + "будут проверены на устройстве. Установка не начнётся автоматически.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Скачать", (dialog, which) ->
                        execute("Загрузка подписанного APK…",
                                () -> KnowledgeGitHubUpdates.downloadAndVerify(this, selection,
                                        (done, total) -> progress("Загружено " + mib(done)
                                                + " / " + mib(total) + " МиБ")), file -> {
                                    downloaded = file;
                                    status.setText("APK проверен: SHA-256, имя пакета, "
                                            + "versionCode и сертификат подписи совпадают. "
                                            + "Нажмите кнопку системной установки.");
                                    refresh();
                                }, error -> failure("Загрузка или проверка APK не удалась", error)))
                .show();
    }

    private void confirmInstall() {
        if (busy || downloaded == null || available == null || !downloaded.isFile()) return;
        if (isAppAccessLocked()) {
            status.setText("Сначала разблокируйте DPKS, затем повторите установку.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Передать проверенный APK Android?")
                .setMessage("Версия " + available.versionName + ". Android попросит "
                        + "отдельное разрешение на установку и подтвердит замену приложения. "
                        + "Данные будут сохранены только при совместимой подписи; "
                        + "никогда не удаляйте установленное приложение ради обновления "
                        + "без резервной копии.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Перейти к установке", (dialog, which) -> install())
                .show();
    }

    private void install() {
        if (downloaded == null || !downloaded.isFile() || isAppAccessLocked()) return;
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this)
                    .setTitle("Разрешение Android")
                    .setMessage("Для обновления требуется разрешить DPKS установку "
                            + "приложений из этого источника. Вернитесь сюда и снова "
                            + "нажмите «Открыть системную установку». Никаких разрешений "
                            + "без вашего участия приложение не включает.")
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton("Открыть настройки Android", (d, w) -> {
                        final Intent permission = new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                        try { startActivity(permission); }
                        catch (ActivityNotFoundException unsupported) {
                            failure("Невозможно открыть системные настройки установки", unsupported);
                        }
                    }).show();
            return;
        }
        try {
            final Uri uri = FileProvider.getUriForFile(this,
                    getPackageName() + ".provider", downloaded);
            final Intent installer = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            installer.setData(uri);
            installer.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(installer);
        } catch (Exception error) {
            failure("Системный установщик недоступен", error);
        }
    }

    private interface Work<T> { T run() throws Exception; }
    private interface Done<T> { void done(T result); }
    private interface Failed { void failed(Exception error); }

    private <T> void execute(final String message, final Work<T> work,
                             final Done<T> done, final Failed failed) {
        if (busy) return;
        busy = true;
        final int attempt = ++generation;
        status.setText(message);
        refresh();
        worker.submit(() -> {
            T result = null;
            Exception error = null;
            try { result = work.run(); }
            catch (Exception exception) { error = exception; }
            final T response = result;
            final Exception problem = error;
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing() || isDestroyed() || attempt != generation) return;
                if (problem == null) done.done(response);
                else failed.failed(problem);
                refresh();
            });
        });
    }

    private void progress(final String message) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) status.setText(message);
        });
    }

    private void refresh() {
        checkButton.setEnabled(!busy);
        downloadButton.setEnabled(!busy && available != null && downloaded == null);
        installButton.setEnabled(!busy && downloaded != null && downloaded.isFile());
    }

    private void failure(final String message, final Exception error) {
        status.setText(message + ". Проверьте сеть, подпись APK или место хранения. "
                + "Тип ошибки: " + error.getClass().getSimpleName() + ".");
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private static String mib(final long bytes) {
        return String.valueOf((bytes + 524288) / 1048576);
    }

    private void pruneOldDownloads() {
        final File root = new File(getCacheDir(), "dpks-updates");
        final File[] entries = root.listFiles();
        if (entries == null) return;
        final long cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000;
        for (final File file : entries) {
            if (file.isFile() && file.getName().startsWith("dpks-update-")
                    && file.getName().endsWith(".apk") && file.lastModified() < cutoff) {
                file.delete(); // Only an obsolete APK in our app-private cache folder.
            }
        }
    }

    @Override
    protected void onDestroy() {
        ++generation;
        worker.shutdownNow();
        // Keep verified APK in private cache while Android's installer may read it.
        // The OS owns eventual cache eviction; no user files are touched.
        super.onDestroy();
    }
}
