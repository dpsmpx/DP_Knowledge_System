/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import net.gsantner.markor.activity.MarkorBaseActivity;
import net.gsantner.markor.R;
import net.gsantner.markor.model.AppSettings;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Separate SAF migration flow; not a replacement for note-level transfer. */
public final class KnowledgeMigrationActivity extends MarkorBaseActivity {
    private static final int EXPORT_URI = 7201;
    private static final int IMPORT_URI = 7202;
    private static final int DESTINATION_TREE = 7203;
    private static final int PORTABLE_EXPORT_URI = 7204;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private List<KnowledgeMigrationPackage.Source> inventory;
    private KnowledgeMigrationPackage.Verified verified;
    private char[] pendingExportKey;
    private TextView status;
    private boolean busy;
    private Button exportButton;
    private Button importButton;
    private Button pendingButton;
    private Button ownerButton;
    private volatile boolean ownerForeground;
    private final java.util.concurrent.atomic.AtomicInteger ownerRequest = new java.util.concurrent.atomic.AtomicInteger();
    private AlertDialog ownerDialog;
    private String portableRootKey;
    private long portableRootEpoch = -1L;
    private int generation;
    private KnowledgePortableMigrationExport.Preview pendingPortableExport;
    private char[] pendingPortableExportKey;
    private Uri pendingPortableExportUri;
    private volatile boolean portableExportActive;
    private Uri pendingPortableRestoreUri;
    private boolean portableRestoreSession;
    private boolean portableRestorePickerActive;
    private final java.util.concurrent.atomic.AtomicReference<char[]> portableSettingsKey =
            new java.util.concurrent.atomic.AtomicReference<>();

    @Override
    protected void onCreate(@Nullable final Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        final LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        final int pad = (int) (20 * getResources().getDisplayMetrics().density);
        page.setPadding(pad, pad, pad, pad);
        final TextView title = new TextView(this);
        title.setText("Полная миграция DPKS");
        title.setTextSize(22);
        page.addView(title);
        final TextView notice = new TextView(this);
        notice.setText("Дополнительная функция переноса ВСЕГО пользовательского состояния. "
                + "Открытые заметки и файлы остаются открытыми внутри ZIP! "
                + "Уникальные обученные модели сохраняются, скачанные модели исключаются. "
                + "Пароли и настройки внутри ZIP шифруются отдельным паролем миграции. "
                + "Выбирайте для архива только надёжное место хранения.");
        page.addView(notice);

        exportButton = new Button(this);
        exportButton.setText("Экспортировать пакет миграции");
        exportButton.setOnClickListener(view -> chooseExportFormat());
        page.addView(exportButton);
        importButton = new Button(this);
        importButton.setText(R.string.knowledge_daily_restore_import);
        importButton.setOnClickListener(view -> selectImport());
        page.addView(importButton);
        pendingButton = new Button(this);
        pendingButton.setText(R.string.knowledge_portable_pending_check);
        pendingButton.setOnClickListener(view -> inspectPending());
        page.addView(pendingButton);
        ownerButton = new Button(this);
        ownerButton.setText(R.string.knowledge_workspace_manage);
        ownerButton.setOnClickListener(view -> inspectOwner());
        page.addView(ownerButton);
        status = new TextView(this);
        status.setText("Готово к выбору операции. Прямой импорт/экспорт заметок остаётся доступным отдельно.");
        page.addView(status);
        final ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
        purgeOldStages();
    }

    private void chooseExportFormat() {
        if (busy || isAppAccessLocked() || !ownerForeground) return;
        final int request = ownerRequest.incrementAndGet();
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        ownerDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_portable_export_format)
                .setItems(new String[]{getString(R.string.knowledge_portable_export_mode),
                        getString(R.string.knowledge_portable_export_legacy)}, (dialog, which) -> {
                    if (busy || !ownerCurrent(request, epoch)) return;
                    if (which == 0) preparePortableExport();
                    else prepareExport();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void preparePortableExport() {
        if (busy || isAppAccessLocked() || !ownerForeground) return;
        final int request = ownerRequest.incrementAndGet();
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final File root = KnowledgeVaultBinding.capture(AppSettings.get(this).getNotebookDirectory());
        execute(getString(R.string.knowledge_portable_checking), () ->
                KnowledgePortableMigrationExport.preview(this, root, epoch,
                        () -> ownerCurrent(request, epoch)), preview -> {
                    if (!ownerCurrent(request, epoch)) return;
                    ownerDialog = new AlertDialog.Builder(this)
                            .setTitle(R.string.knowledge_portable_export_mode)
                            .setMessage(getString(R.string.knowledge_portable_export_confirm,
                                    preview.root.getAbsolutePath(), preview.count, preview.fileCount))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.knowledge_portable_export_approve, (dialog, which) -> {
                                if (busy || !ownerCurrent(request, epoch)) return;
                                requestPassword(true, key -> {
                                    if (busy || !ownerCurrent(request, epoch)) {
                                        Arrays.fill(key, '\0');
                                        return;
                                    }
                                    launchPortableExport(preview, key);
                                });
                            }).show();
                }, failure -> noticeFailure(getString(R.string.knowledge_portable_export_failed)));
    }

    private void launchPortableExport(final KnowledgePortableMigrationExport.Preview preview,
            final char[] key) {
        clearPortableExport();
        pendingPortableExport = preview;
        pendingPortableExportKey = key;
        setActionsEnabled(false);
        final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        intent.putExtra(Intent.EXTRA_TITLE, "DPKS-workspace.dpks-migration.zip");
        try {
            startActivityForResult(intent, PORTABLE_EXPORT_URI);
        } catch (RuntimeException unavailable) {
            clearPortableExport();
            setActionsEnabled(true);
            noticeFailure(getString(R.string.knowledge_portable_export_failed));
        }
    }

    private void clearPortableExport() {
        if (pendingPortableExportKey != null) Arrays.fill(pendingPortableExportKey, '\0');
        pendingPortableExportKey = null;
        pendingPortableExport = null;
        pendingPortableExportUri = null;
    }

    /** Activity results can arrive before onResume. Never start the writer
     * while paused; retain the approval only across the explicit SAF picker. */
    private void startPortableExportIfReady() {
        if (!ownerForeground || pendingPortableExportUri == null) return;
        final KnowledgePortableMigrationExport.Preview preview = pendingPortableExport;
        final char[] key = pendingPortableExportKey;
        final Uri destination = pendingPortableExportUri;
        pendingPortableExportKey = null;
        clearPortableExport();
        if (key == null || preview == null || busy || isAppAccessLocked()
                || !KnowledgeWorkspaceOperations.isSelectionCurrent(preview.epoch)) {
            if (key != null) Arrays.fill(key, '\0');
            if (!busy) setActionsEnabled(true);
            noticeFailure(getString(R.string.knowledge_portable_export_failed));
            return;
        }
        portableExportActive = true;
        execute(getString(R.string.knowledge_portable_export_working), () -> {
            try {
                return KnowledgePortableMigrationExport.write(this, preview,
                        () -> portableExportActive && ownerForeground && !isAppAccessLocked()
                                && !isFinishing() && !isDestroyed(),
                        new KnowledgeJournalExportWriter.Destination() {
                            @Override public OutputStream openWrite() throws IOException {
                                return getContentResolver().openOutputStream(destination, "wt");
                            }
                            @Override public InputStream openRead() throws IOException {
                                return getContentResolver().openInputStream(destination);
                            }
                        }, key, (bytes, files) -> progress(getString(
                                R.string.knowledge_portable_export_progress, files)));
            } finally {
                Arrays.fill(key, '\0');
                portableExportActive = false;
            }
        }, count -> status.setText(getString(R.string.knowledge_portable_export_done, count)),
                failure -> noticeFailure(getString(R.string.knowledge_portable_export_failed)));
    }

    private void prepareExport() {
        if (busy || isAppAccessLocked()) return;
        execute("Инвентаризация данных без чтения содержимого…",
                () -> KnowledgeMigrationInventory.collect(this), list -> {
                    inventory = list;
                    long bytes = 0;
                    int trained = 0;
                    for (final KnowledgeMigrationPackage.Source source : list) {
                        bytes += source.file.length();
                        if ("trained".equals(source.kind)) trained++;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("Создать смешанный пакет?")
                            .setMessage("В пакет войдут " + list.size() + " пользовательских файлов ("
                                    + human(bytes) + "), из них файлов обученных моделей: "
                                    + trained + ". Скачанные модели НЕ включаются. "
                                    + "Markdown, вложения и часть внутренних файлов внутри ZIP "
                                    + "открыты для просмотра. Полные настройки и манифест "
                                    + "будут защищены паролем миграции. Продолжить?")
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton("Защитить настройки и выбрать ZIP", (d, w) ->
                                    requestPassword(true, key -> {
                                        pendingExportKey = key;
                                        final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                                        intent.setType("application/zip");
                                        intent.putExtra(Intent.EXTRA_TITLE,
                                                "DPKS.dpks-migration.zip");
                                        startActivityForResult(intent, EXPORT_URI);
                                    })).show();
                }, failure -> noticeFailure("Не удалось собрать полный список данных"));
    }

    private void selectImport() {
        if (busy || isAppAccessLocked()) return;
        portableRootKey = null;
        releaseStage();
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        // Providers may label .dpksb as octet-stream or unknown MIME.
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, IMPORT_URI);
    }

    @Override
    protected void onActivityResult(final int requestCode, final int resultCode,
                                    @Nullable final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PORTABLE_EXPORT_URI) {
            if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null
                    || pendingPortableExport == null || pendingPortableExportKey == null
                    || isAppAccessLocked()) {
                clearPortableExport();
                if (!busy) setActionsEnabled(true);
                return;
            }
            pendingPortableExportUri = data.getData();
            startPortableExportIfReady();
            return;
        }
        if (requestCode == DESTINATION_TREE && verified != null
                && KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(verified.format)) {
            final boolean expected = portableRestorePickerActive;
            portableRestorePickerActive = false;
            if (!expected || resultCode != Activity.RESULT_OK || data == null || data.getData() == null
                    || isAppAccessLocked()
                    || !KnowledgeWorkspaceOperations.isSelectionCurrent(portableRootEpoch)) {
                releaseStage();
                return;
            }
            pendingPortableRestoreUri = data.getData();
            startPortableRestoreIfReady();
            return;
        }
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            if (requestCode == EXPORT_URI) clearExportKey();
            if (requestCode == DESTINATION_TREE && portableRootKey != null) releaseStage();
            return;
        }
        if (isAppAccessLocked()) {
            clearExportKey();
            noticeFailure("Сначала разблокируйте DPKS, затем повторите миграцию");
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == EXPORT_URI) {
            final char[] key = pendingExportKey;
            pendingExportKey = null;
            if (key != null && inventory != null) export(uri, key);
            else {
                if (key != null) Arrays.fill(key, '\0');
                noticeFailure("Подготовка экспорта была прервана. Повторите экспорт.");
            }
        } else if (requestCode == IMPORT_URI) {
            requestPassword(false, key -> inspectImport(uri, key));
        } else if (requestCode == DESTINATION_TREE && verified != null) {
            if (KnowledgeMigrationPackage.FORMAT.equals(verified.format)) {
                previewRestore(uri);
            }
        }
    }

    private interface KeyAction { void run(char[] key); }

    private AlertDialog requestPassword(final boolean confirmation, final KeyAction action) {
        return requestPassword(confirmation, action, null);
    }

    private AlertDialog requestPassword(final boolean confirmation, final KeyAction action,
            final Runnable cancelled) {
        final EditText password = new EditText(this);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint("Пароль миграции (от 5 символов)");
        final LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.addView(password);
        final EditText repeat = new EditText(this);
        if (confirmation) {
            repeat.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            repeat.setHint("Подтвердите пароль");
            fields.addView(repeat);
        }
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(confirmation ? "Защитить настройки пакета" : "Пароль пакета миграции")
                .setMessage("Этот пароль защищает настройки и подтверждает целостность "
                        + "пакета, но не скрывает открытые файлы внутри ZIP. "
                        + "Пароль приватного блокнота остаётся отдельным. "
                        + getString(R.string.knowledge_daily_restore_password_info))
                .setView(fields)
                .setNegativeButton(android.R.string.cancel, (d, w) -> {
                    if (cancelled != null) cancelled.run();
                })
                .setPositiveButton("Продолжить", null).create();
        dialog.setOnCancelListener(d -> {
            if (cancelled != null) cancelled.run();
        });
        dialog.setOnDismissListener(d -> {
            password.getText().clear();
            repeat.getText().clear();
        });
        dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    final char[] key = new char[password.length()];
                    password.getText().getChars(0, password.length(), key, 0);
                    if (Character.codePointCount(key, 0, key.length) < 5) {
                        Arrays.fill(key, '\0');
                        noticeFailure("Пароль должен содержать не менее пяти символов");
                        return;
                    }
                    if (confirmation) {
                        final char[] second = new char[repeat.length()];
                        repeat.getText().getChars(0, repeat.length(), second, 0);
                        final boolean equals = Arrays.equals(key, second);
                        Arrays.fill(second, '\0');
                        if (!equals) {
                            Arrays.fill(key, '\0');
                            noticeFailure("Пароли не совпадают");
                            return;
                        }
                    }
                    dialog.dismiss();
                    action.run(key);
                }));
        dialog.show();
        return dialog;
    }

    private void export(final Uri destination, final char[] key) {
        final List<KnowledgeMigrationPackage.Source> sources = new ArrayList<>(inventory);
        inventory = null;
        execute("Создание ZIP с контрольными суммами…", () -> {
            try {
                synchronized (KnowledgeWorkspaceOperations.LOCK) {
                KnowledgeWorkspaceMigrationGuard.requireLegacyLayout(getNoBackupFilesDir());
                for (final KnowledgeMigrationPackage.Source source : sources) {
                    KnowledgeWorkspaceMigrationGuard.requirePortablePath(source.path);
                }
                final byte[] prefs = KnowledgeMigrationPreferences.snapshot(this);
                try (OutputStream out = getContentResolver().openOutputStream(destination, "w")) {
                    if (out == null) throw new IOException("Cannot open SAF export destination");
                    KnowledgeMigrationPackage.write(out, sources, prefs, key,
                            (bytes, files) -> progress("Экспортировано: " + files
                                    + " файлов, " + human(bytes)));
                } finally {
                    Arrays.fill(prefs, (byte) 0);
                }
                return sources.size();
                }
            } finally {
                Arrays.fill(key, '\0');
            }
        }, count -> status.setText("Пакет миграции экспортирован: " + count
                        + " файлов. Берегите ZIP: часть данных в нём открыта."),
                failure -> noticeFailure("Экспорт не завершён: ZIP может быть неполным"));
    }

    private void inspectImport(final Uri source, final char[] key) {
        final int request = ownerRequest.get();
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final File target = new File(getCacheDir(), "dpks-migration-stage-" + UUID.randomUUID());
        execute("Проверка структуры, пароля и всех контрольных сумм…", () -> {
            try {
                try (InputStream raw = getContentResolver().openInputStream(source)) {
                    if (raw == null) throw new IOException("Cannot open SAF import source");
                    final java.io.PushbackInputStream input = new java.io.PushbackInputStream(raw, 8);
                    if (KnowledgeDailyBackupRestore.isEncrypted(input)) {
                        return KnowledgeDailyBackupRestore.stage(input, target, key,
                                () -> ownerCurrent(request, epoch));
                    }
                    return KnowledgeMigrationPackage.stageAndVerify(input, target, key,
                            (bytes, files) -> progress("Проверено: " + files
                                    + " файлов, " + human(bytes)));
                }
            } catch (Exception failed) {
                deleteStage(target);
                throw failed;
            } finally {
                Arrays.fill(key, '\0');
            }
        }, result -> {
            releaseStage();
            verified = result;
            if (KnowledgeMigrationPackage.WORKSPACE_FORMAT.equals(result.format)) {
                if (!ownerCurrent(request, epoch)) {
                    releaseStage();
                    return;
                }
                preparePortablePreview(result);
                return;
            }
            int trained = 0;
            int open = 0;
            for (final KnowledgeMigrationPackage.Entry entry : result.entries) {
                if ("trained".equals(entry.kind)) trained++;
                if ("open".equals(entry.kind)) open++;
            }
            new AlertDialog.Builder(this)
                    .setTitle("Пакет проверен")
                    .setMessage("Файлов: " + result.entries.size() + ", объём: "
                            + human(result.bytes) + ". Открытых файлов: " + open
                            + ", обученных моделей: " + trained + ".\n\n"
                            + "Импорт НЕ перезаписывает существующие файлы. "
                            + "Настройки объединяются, но блокировка устройства и пути "
                            + "к папкам на старом устройстве не заменяют местные. "
                            + "Выберите папку для открытых заметок через SAF.")
                    .setNegativeButton("Отмена", (d, w) -> releaseStage())
                    .setPositiveButton("Выбрать папку", (d, w) -> {
                        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                        startActivityForResult(intent, DESTINATION_TREE);
                    }).show();
        }, failure -> noticeFailure(getString(R.string.knowledge_daily_restore_import_failed)));
    }

    /** V2 stays separate from the legacy restore path; root selection is read-only. */
    private void preparePortablePreview(final KnowledgeMigrationPackage.Verified stage) {
        final long expectedEpoch = KnowledgeWorkspaceOperations.selectionEpoch();
        final int request = ownerRequest.incrementAndGet();
        portableRestoreSession = true;
        execute(getString(R.string.knowledge_portable_checking), () -> {
            if (!ownerCurrent(request, expectedEpoch)) throw new IOException("Restore approval expired");
            final File root = KnowledgeVaultBinding.capture(
                    AppSettings.get(this).getNotebookDirectory());
            final String key = KnowledgeWorkspaceRoute.rootKey(root);
            KnowledgePortableWorkspacePlan.requireEpoch(expectedEpoch);
            return new String[]{key, root.getAbsolutePath()};
        }, root -> {
            if (!portableCurrent(stage, request, expectedEpoch)) {
                if (verified == stage) releaseStage();
                return;
            }
            ownerDialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_portable_preview_title)
                    .setMessage(getString(R.string.knowledge_portable_choose_root, root[1])
                            + (stage.dailyBackup ? "\n\n" + getString(stage.dailyNotesOnly
                                    ? R.string.knowledge_daily_notes_scope : R.string.knowledge_daily_restore_scope) : ""))
                    .setNegativeButton(android.R.string.cancel, (d, w) -> releaseStage())
                    .setOnCancelListener(d -> releaseStage())
                    .setPositiveButton(R.string.knowledge_portable_choose_folder, (d, w) -> {
                        if (busy) return;
                        if (!portableCurrent(stage, request, expectedEpoch)) {
                            if (verified == stage) releaseStage();
                            return;
                        }
                        portableRootKey = root[0];
                        portableRootEpoch = expectedEpoch;
                        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                        portableRestorePickerActive = true;
                        try {
                            startActivityForResult(intent, DESTINATION_TREE);
                        } catch (RuntimeException unavailable) {
                            releaseStage();
                            noticeFailure(getString(R.string.knowledge_portable_preview_failed));
                        }
                    }).show();
        }, failure -> portableFailure(stage, request, expectedEpoch,
                R.string.knowledge_portable_preview_failed));
    }

    /** SAF results may be delivered before onResume. Never start a write approval
     * flow until the activity is foreground, and never carry approval across pause. */
    private void startPortableRestoreIfReady() {
        if (!ownerForeground || pendingPortableRestoreUri == null || busy) return;
        final Uri destination = pendingPortableRestoreUri;
        pendingPortableRestoreUri = null;
        previewPortableRestore(destination);
    }

    private void previewPortableRestore(final Uri destination) {
        final KnowledgeMigrationPackage.Verified stage = verified;
        final String rootKey = portableRootKey;
        final long expectedEpoch = portableRootEpoch;
        final int request = ownerRequest.incrementAndGet();
        if (stage == null || rootKey == null || busy || !ownerCurrent(request, expectedEpoch)) {
            releaseStage();
            return;
        }
        portableRestoreSession = true;
        if (stage.dailyNotesOnly) {
            previewDailyNotes(stage, destination, rootKey, expectedEpoch, request);
            return;
        }
        execute(getString(R.string.knowledge_portable_checking), () -> {
            if (!ownerCurrent(request, expectedEpoch)) throw new IOException("Restore approval expired");
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                final File root = KnowledgePortableSafRoot.requireSelectedRoot(this, destination,
                        AppSettings.get(this).getNotebookDirectory());
                final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(
                        getNoBackupFilesDir(), root);
                return route.status == KnowledgeWorkspaceRoute.Status.RESTORE_PENDING
                        ? KnowledgePortableRestoreResume.inspect(this, stage, destination, rootKey, expectedEpoch,
                                () -> ownerCurrent(request, expectedEpoch))
                        : KnowledgePortableRestorePreview.inspect(this, stage, destination, rootKey, expectedEpoch,
                                () -> ownerCurrent(request, expectedEpoch));
            }
        }, result -> {
            if (portableCurrent(stage, request, expectedEpoch)) {
                showPortablePlan(stage, destination, result, request);
            }
        }, failure -> portableFailure(stage, request, expectedEpoch, R.string.knowledge_portable_preview_failed));
    }

    private void previewDailyNotes(final KnowledgeMigrationPackage.Verified stage, final Uri destination,
            final String rootKey, final long epoch, final int request) {
        execute(getString(R.string.knowledge_portable_checking), () -> {
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                final File root = KnowledgePortableSafRoot.requireSelectedRoot(this, destination,
                        AppSettings.get(this).getNotebookDirectory());
                return KnowledgeDailyNotesRestore.inspect(stage, getNoBackupFilesDir(), root, rootKey, epoch,
                        () -> ownerCurrent(request, epoch)
                                && KnowledgeVaultBinding.matches(root, AppSettings.get(this).getNotebookDirectory()));
            }
        }, preview -> {
            if (!portableCurrent(stage, request, epoch)) return;
            final String detail = getString(R.string.knowledge_daily_notes_preview,
                    preview.root.getAbsolutePath(), preview.notes.missing, preview.notes.identical, preview.notes.conflicts);
            final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_portable_preview_title)
                    .setMessage(detail + "\n\n" + getString(preview.notes.conflicts == 0
                            ? R.string.knowledge_daily_notes_confirm : R.string.knowledge_portable_conflicts))
                    .setNegativeButton(android.R.string.cancel, (d, w) -> releaseStage())
                    .setOnCancelListener(d -> releaseStage());
            if (preview.notes.conflicts == 0) dialog.setPositiveButton(R.string.knowledge_portable_install_action,
                    (d, w) -> installDailyNotes(stage, destination, preview, request, epoch));
            ownerDialog = dialog.show();
        }, failure -> portableFailure(stage, request, epoch, R.string.knowledge_portable_preview_failed));
    }

    private void installDailyNotes(final KnowledgeMigrationPackage.Verified stage, final Uri destination,
            final KnowledgeDailyNotesRestore.Preview preview, final int request, final long epoch) {
        if (busy || !portableCurrent(stage, request, epoch)) return;
        execute(getString(R.string.knowledge_portable_install_working), () -> {
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                final File root = KnowledgePortableSafRoot.requireSelectedRoot(this, destination,
                        AppSettings.get(this).getNotebookDirectory());
                return KnowledgeDailyNotesRestore.install(stage, getNoBackupFilesDir(), root, preview, true,
                        () -> ownerCurrent(request, epoch)
                                && KnowledgeVaultBinding.matches(root, AppSettings.get(this).getNotebookDirectory()), null);
            }
        }, result -> {
            if (!portableCurrent(stage, request, epoch)) return;
            status.setText(getString(R.string.knowledge_daily_notes_done, result.written, result.retained));
            releaseStage();
        }, failure -> portableFailure(stage, request, epoch, R.string.knowledge_daily_notes_failed));
    }

    private boolean portableCurrent(final KnowledgeMigrationPackage.Verified stage,
            final int request, final long epoch) {
        return verified == stage && portableRestoreSession && ownerCurrent(request, epoch);
    }

    private void portableFailure(final KnowledgeMigrationPackage.Verified stage,
            final int request, final long epoch, final int message) {
        if (!portableCurrent(stage, request, epoch)) {
            if (verified == stage) releaseStage();
            return;
        }
        releaseStage();
        noticeFailure(getString(message));
    }

    private String portableDetail(final KnowledgePortableRestorePreview result) {
        return getString(R.string.knowledge_portable_preview_ready, result.count)
                + "\n\n" + getString(result.missingJournal ? R.string.knowledge_portable_missing_state
                        : result.pending ? R.string.knowledge_portable_pending_state
                        : R.string.knowledge_portable_fresh_state)
                + "\n\n" + getString(R.string.knowledge_portable_notebook_plan,
                        result.notebook.missing, result.notebook.identical, result.notebook.conflicts)
                + "\n\n" + getString(R.string.knowledge_portable_private_plan,
                        result.privateData.missing, result.privateData.identical, result.privateData.conflicts,
                        result.privateData.databaseFiles, result.privateData.settingsGroups,
                        result.privateData.settingsEntries)
                + "\n\n" + getString(R.string.knowledge_portable_restore_policy,
                        result.privateData.portableSettingsEntries, result.privateData.deferredSettingsEntries,
                        result.privateData.databaseFiles)
                + "\n\n" + getString(R.string.knowledge_portable_database_report,
                        result.privateData.databasePlan.derived, result.privateData.databasePlan.orphan,
                        result.privateData.databasePlan.recovery, result.privateData.databasePlan.unknown,
                        result.privateData.databasePlan.offlineCheck)
                + "\n\n" + getString(R.string.knowledge_portable_sources,
                        result.sources.matching, result.sources.changed, result.sources.missing,
                        result.sources.unverified, result.sources.nonVault);
    }

    private void showPortablePlan(final KnowledgeMigrationPackage.Verified stage, final Uri destination,
            final KnowledgePortableRestorePreview preview, final int request) {
        final long epoch = preview.selectionEpoch;
        if (!portableCurrent(stage, request, epoch)) return;
        final String detail = portableDetail(preview);
        status.setText(detail);
        if (preview.pending && !preview.missingJournal) {
            try {
                KnowledgePortableRestoreFinish.requireComplete(preview.notebook, preview.privateData, true);
                showPortableFinish(stage, destination, preview, request);
                return;
            } catch (IOException incomplete) { /* Offer file phase only if no conflicts. */ }
        }
        final boolean conflicts = preview.notebook.conflicts != 0 || preview.privateData.conflicts != 0;
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_portable_preview_title)
                .setMessage(detail + "\n\n" + getString(conflicts
                        ? R.string.knowledge_portable_conflicts : R.string.knowledge_portable_install_confirm))
                .setNegativeButton(android.R.string.cancel, (d, w) -> releaseStage())
                .setOnCancelListener(d -> releaseStage());
        if (!conflicts) {
            dialog.setPositiveButton(preview.pending ? R.string.knowledge_portable_resume_action
                    : R.string.knowledge_portable_install_action,
                    (d, w) -> installPortable(stage, destination, preview, request));
        }
        ownerDialog = dialog.show();
    }

    private void installPortable(final KnowledgeMigrationPackage.Verified stage, final Uri destination,
            final KnowledgePortableRestorePreview preview, final int request) {
        final long epoch = preview.selectionEpoch;
        if (busy || !portableCurrent(stage, request, epoch)) return;
        execute(getString(R.string.knowledge_portable_install_working), () -> {
            final KnowledgeWorkspaceOperations.Access access = () -> ownerCurrent(request, epoch);
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                if (!access.allowed()) throw new IOException("Restore approval expired");
                if (preview.pending) {
                    KnowledgePortableRestoreResume.resume(this, stage, destination, preview,
                            preview.packageSha, true, access);
                } else {
                    KnowledgePortableRestorePrepare.prepare(this, stage, destination, preview,
                            preview.packageSha, true, access);
                    KnowledgePortableRestoreFiles.install(this, stage, destination, preview,
                            preview.packageSha, true, access);
                }
                if (!access.allowed()) throw new IOException("Restore approval expired");
                return KnowledgePortableRestoreResume.inspect(this, stage, destination, preview.rootKey, epoch, access);
            }
        }, completed -> {
            if (portableCurrent(stage, request, epoch)) {
                showPortableFinish(stage, destination, completed, request);
            }
        }, failure -> portableFailure(stage, request, epoch, R.string.knowledge_portable_install_failed));
    }

    private void showPortableFinish(final KnowledgeMigrationPackage.Verified stage, final Uri destination,
            final KnowledgePortableRestorePreview completed, final int request) {
        final long epoch = completed.selectionEpoch;
        if (!portableCurrent(stage, request, epoch)) return;
        try {
            if (!completed.pending || completed.missingJournal) throw new IOException("Journal not ready");
            KnowledgePortableRestoreFinish.requireComplete(completed.notebook, completed.privateData, true);
        } catch (IOException incomplete) {
            portableFailure(stage, request, epoch, R.string.knowledge_portable_install_failed);
            return;
        }
        final String detail = portableDetail(completed) + "\n\n" + getString(
                R.string.knowledge_portable_finish_confirm, completed.privateData.databaseFiles,
                completed.privateData.settingsEntries);
        status.setText(R.string.knowledge_portable_finish_ready);
        ownerDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_portable_finish_ready)
                .setMessage(detail)
                .setNegativeButton(R.string.knowledge_portable_finish_later, (d, w) -> releaseStage())
                .setNeutralButton(completed.privateData.databaseFiles == 0
                                ? R.string.knowledge_portable_settings_preview_action
                                : R.string.knowledge_portable_database_options,
                        (d, w) -> showPortableOptions(stage, destination, completed, request))
                .setOnCancelListener(d -> releaseStage())
                .setPositiveButton(R.string.knowledge_portable_finish_action,
                        (d, w) -> finishPortable(stage, destination, completed, request))
                .show();
        if (stage.dailyBackup)
            ownerDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(android.view.View.GONE);
    }

    private void showPortableOptions(final KnowledgeMigrationPackage.Verified stage, final Uri destination,
            final KnowledgePortableRestorePreview completed, final int request) {
        final long epoch = completed.selectionEpoch;
        if (busy || stage.dailyBackup || !portableCurrent(stage, request, epoch)) return;
        if (completed.privateData.databaseFiles == 0) {
            requestPortableSettingsPreview(stage, destination, completed, request);
            return;
        }
        final Runnable back = () -> {
            if (portableCurrent(stage, request, epoch)) showPortableFinish(stage, destination, completed, request);
        };
        ownerDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_portable_database_options)
                .setItems(new String[]{getString(R.string.knowledge_portable_settings_preview_action),
                        getString(R.string.knowledge_portable_database_diagnose)}, (di, which) -> {
                    if (!portableCurrent(stage, request, epoch)) return;
                    if (which == 0) requestPortableSettingsPreview(stage, destination, completed, request);
                    else confirmPortableDatabaseDiagnostics(stage, destination, completed, request);
                })
                .setNegativeButton(android.R.string.cancel, (di, which) -> back.run())
                .setOnCancelListener(di -> back.run()).show();
    }

    private void confirmPortableDatabaseDiagnostics(final KnowledgeMigrationPackage.Verified stage,
            final Uri destination, final KnowledgePortableRestorePreview completed, final int request) {
        final long epoch = completed.selectionEpoch;
        if (busy || !portableCurrent(stage, request, epoch)) return;
        final Runnable back = () -> {
            if (portableCurrent(stage, request, epoch)) showPortableFinish(stage, destination, completed, request);
        };
        ownerDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_portable_database_diagnose)
                .setMessage(R.string.knowledge_portable_database_diagnose_confirm)
                .setNegativeButton(android.R.string.cancel, (di, which) -> back.run())
                .setOnCancelListener(di -> back.run())
                .setPositiveButton(R.string.knowledge_portable_database_diagnose, (di, which) -> {
                    if (busy || !portableCurrent(stage, request, epoch)) return;
                    runPortableDatabaseDiagnostics(stage, destination, completed, request, null);
                }).show();
    }

    private void runPortableDatabaseDiagnostics(final KnowledgeMigrationPackage.Verified stage,
            final Uri destination, final KnowledgePortableRestorePreview completed, final int request,
            final KnowledgePortableDatabaseReport previous) {
        final int start = previous == null ? 0 : previous.next;
        final long epoch = completed.selectionEpoch;
        if (busy || !portableCurrent(stage, request, epoch)) return;
        final Runnable back = () -> {
            if (portableCurrent(stage, request, epoch)) showPortableFinish(stage, destination, completed, request);
        };
        execute(getString(R.string.knowledge_portable_checking), () -> {
            final KnowledgePortableDatabaseReport page = KnowledgePortableDatabaseReport.inspect(
                    this, stage, destination, completed, start, () -> ownerCurrent(request, epoch));
            return previous == null ? page : previous.append(page);
        }, report -> {
            if (!portableCurrent(stage, request, epoch)) return;
            final String result = getString(R.string.knowledge_portable_database_diagnose_progress,
                    report.next - start, report.next, report.total) + "\n\n"
                    + getString(R.string.knowledge_portable_database_diagnose_result,
                            report.passed, report.failed, report.unsupported, report.budget, report.derived);
            final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_portable_database_diagnose)
                    .setMessage(result)
                    .setOnCancelListener(di -> back.run());
            if (report.hasMore()) {
                dialog.setNegativeButton(android.R.string.cancel, (di, which) -> back.run())
                        .setPositiveButton(R.string.knowledge_portable_database_diagnose_next, (di, which) ->
                                runPortableDatabaseDiagnostics(stage, destination, completed, request, report));
            } else {
                dialog.setPositiveButton(android.R.string.ok, (di, which) -> back.run());
            }
            ownerDialog = dialog.show();
        }, failure -> portableFailure(stage, request, epoch, R.string.knowledge_portable_database_diagnose_failed));
    }

    private void requestPortableSettingsPreview(final KnowledgeMigrationPackage.Verified stage,
            final Uri destination, final KnowledgePortableRestorePreview completed, final int request) {
        final long epoch = completed.selectionEpoch;
        if (busy || !portableCurrent(stage, request, epoch)) return;
        ownerDialog = requestPassword(false, key -> {
            if (busy || !portableCurrent(stage, request, epoch)) {
                Arrays.fill(key, '\0');
                return;
            }
            clearPortableSettingsKey();
            portableSettingsKey.set(key);
            execute(getString(R.string.knowledge_portable_checking), () -> {
                final char[] workerKey = portableSettingsKey.getAndSet(null);
                if (workerKey == null) throw new IOException("Settings password expired");
                try {
                    if (!ownerCurrent(request, epoch)) throw new IOException("Settings preview expired");
                    return KnowledgePortableSettingsPlan.inspect(this, stage, destination, completed,
                            workerKey, () -> ownerCurrent(request, epoch));
                } finally {
                    Arrays.fill(workerKey, '\0');
                }
            }, plan -> {
                if (portableCurrent(stage, request, epoch)) {
                    showPortableSettingsPreview(stage, destination, completed, request, plan);
                }
            }, failure -> portableFailure(stage, request, epoch, R.string.knowledge_portable_settings_preview_failed));
        }, () -> {
            if (portableCurrent(stage, request, epoch)) showPortableFinish(stage, destination, completed, request);
        });
    }

    private void showPortableSettingsPreview(final KnowledgeMigrationPackage.Verified stage,
            final Uri destination, final KnowledgePortableRestorePreview completed, final int request,
            final KnowledgePortableSettingsPlan plan) {
        if (!portableCurrent(stage, request, completed.selectionEpoch)) return;
        final long epoch = completed.selectionEpoch;
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int pad = (int) (20 * getResources().getDisplayMetrics().density);
        content.setPadding(pad, pad, pad, pad);
        final TextView summary = new TextView(this);
        summary.setText(getString(R.string.knowledge_portable_settings_preview_summary,
                plan.missing, plan.identical, plan.different, plan.deferred));
        content.addView(summary);
        final java.util.Set<String> selected = new java.util.HashSet<>();
        final java.util.List<android.widget.CheckBox> choices = new ArrayList<>();
        for (java.util.Map.Entry<String, KnowledgePortableSettingsPlan.Item> e : plan.items.entrySet()) {
            final KnowledgePortableSettingsPlan.Item item = e.getValue();
            if (item.status == KnowledgePortableSettingsPlan.Status.IDENTICAL) continue;
            final String key = e.getKey();
            final android.widget.CheckBox choice = new android.widget.CheckBox(this);
            choice.setText(KnowledgePortableSettingsLabels.label(this, e.getKey()) + "\n"
                    + (item.status == KnowledgePortableSettingsPlan.Status.MISSING
                            ? getString(R.string.knowledge_portable_settings_unset)
                            : KnowledgePortableSettingsLabels.value(this, e.getKey(), item.local))
                    + " → " + KnowledgePortableSettingsLabels.value(this, e.getKey(), item.incoming));
            choice.setChecked(false);
            choice.setTag(key);
            choices.add(choice);
            content.addView(choice);
        }
        final ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        final Runnable back = () -> {
            if (portableCurrent(stage, request, epoch)) showPortableFinish(stage, destination, completed, request);
        };
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_portable_settings_preview_action)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, (di, which) -> back.run())
                .setPositiveButton(R.string.knowledge_portable_settings_select_continue, null)
                .setOnCancelListener(di -> back.run())
                .create();
        dialog.setOnShowListener(di -> {
            final Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setEnabled(false);
            for (android.widget.CheckBox choice : choices) {
                choice.setOnCheckedChangeListener((button, checked) -> {
                    final String key = (String) button.getTag();
                    if (checked) selected.add(key); else selected.remove(key);
                    next.setEnabled(!selected.isEmpty());
                });
            }
            next.setOnClickListener(v -> {
                if (busy || selected.isEmpty() || !portableCurrent(stage, request, epoch)) return;
                final java.util.Set<String> approved = java.util.Collections.unmodifiableSet(
                        new java.util.HashSet<>(selected));
                dialog.dismiss();
                confirmPortableSettings(stage, destination, completed, request, plan, approved);
            });
        });
        ownerDialog = dialog;
        dialog.show();
    }

    private void confirmPortableSettings(final KnowledgeMigrationPackage.Verified stage,
            final Uri destination, final KnowledgePortableRestorePreview completed, final int request,
            final KnowledgePortableSettingsPlan plan, final java.util.Set<String> approved) {
        final long epoch = completed.selectionEpoch;
        if (busy || !portableCurrent(stage, request, epoch)) return;
        try {
            KnowledgePortableSettingsApply.selectedValues(plan, approved);
        } catch (IOException invalid) {
            portableFailure(stage, request, epoch, R.string.knowledge_portable_settings_preview_failed);
            return;
        }
        final Runnable back = () -> {
            if (portableCurrent(stage, request, epoch)) {
                showPortableSettingsPreview(stage, destination, completed, request, plan);
            }
        };
        ownerDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_portable_settings_apply_action)
                .setMessage(getString(R.string.knowledge_portable_settings_apply_confirm, approved.size()))
                .setNegativeButton(android.R.string.cancel, (di, which) -> back.run())
                .setOnCancelListener(di -> back.run())
                .setPositiveButton(R.string.knowledge_portable_settings_apply_action, (di, which) -> {
                    if (busy || !portableCurrent(stage, request, epoch)) return;
                    ownerDialog = requestPassword(false, key ->
                            applyPortableSettings(stage, destination, completed, request, plan, approved, key), back);
                }).show();
    }

    private void applyPortableSettings(final KnowledgeMigrationPackage.Verified stage,
            final Uri destination, final KnowledgePortableRestorePreview completed, final int request,
            final KnowledgePortableSettingsPlan plan, final java.util.Set<String> approved, final char[] key) {
        final long epoch = completed.selectionEpoch;
        if (busy || !portableCurrent(stage, request, epoch)) {
            Arrays.fill(key, '\0');
            return;
        }
        clearPortableSettingsKey();
        portableSettingsKey.set(key);
        execute(getString(R.string.knowledge_portable_checking), () -> {
            final char[] workerKey = portableSettingsKey.getAndSet(null);
            if (workerKey == null) throw new IOException("Settings password expired");
            try {
                if (!ownerCurrent(request, epoch)) throw new IOException("Settings approval expired");
                return KnowledgePortableSettingsApply.apply(this, stage, destination, completed,
                        plan, approved, true, workerKey, () -> ownerCurrent(request, epoch));
            } finally {
                Arrays.fill(workerKey, '\0');
            }
        }, count -> {
            if (!portableCurrent(stage, request, epoch)) return;
            final Runnable next = () -> {
                if (portableCurrent(stage, request, epoch)) showPortableFinish(stage, destination, completed, request);
            };
            ownerDialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_portable_settings_apply_action)
                    .setMessage(getString(R.string.knowledge_portable_settings_apply_done, count))
                    .setPositiveButton(android.R.string.ok, (di, which) -> next.run())
                    .setOnCancelListener(di -> next.run()).show();
        }, failure -> portableFailure(stage, request, epoch, R.string.knowledge_portable_settings_apply_failed));
    }

    private void clearPortableSettingsKey() {
        final char[] key = portableSettingsKey.getAndSet(null);
        if (key != null) Arrays.fill(key, '\0');
    }

    private void finishPortable(final KnowledgeMigrationPackage.Verified stage, final Uri destination,
            final KnowledgePortableRestorePreview completed, final int request) {
        final long epoch = completed.selectionEpoch;
        if (busy || !portableCurrent(stage, request, epoch)) return;
        execute(getString(R.string.knowledge_portable_checking), () ->
                KnowledgePortableRestoreFinish.finish(this, stage, destination, completed,
                        completed.packageSha, true, true, () -> ownerCurrent(request, epoch)), result -> {
            if (!portableCurrent(stage, request, epoch)) return;
            releaseStage();
            status.setText(R.string.knowledge_portable_finish_done);
        }, failure -> portableFailure(stage, request, epoch, R.string.knowledge_portable_finish_failed));
    }

    @Override protected void onResume() {
        super.onResume();
        ownerForeground = true;
        startPortableExportIfReady();
        startPortableRestoreIfReady();
    }

    @Override protected void onPause() {
        ownerForeground = false;
        portableExportActive = false;
        ownerRequest.incrementAndGet();
        if (ownerDialog != null) {
            ownerDialog.dismiss();
            ownerDialog = null;
        }
        clearPortableSettingsKey();
        // Only the explicit destination picker may retain an authenticated read-only stage.
        if (portableRestoreSession && !portableRestorePickerActive) releaseStage();
        super.onPause();
    }

    private boolean ownerCurrent(final int request, final long epoch) {
        return ownerForeground && ownerRequest.get() == request && !isAppAccessLocked()
                && KnowledgeWorkspaceOperations.isSelectionCurrent(epoch)
                && !isFinishing() && !isDestroyed() && !Thread.currentThread().isInterrupted();
    }

    private static final class OwnerPreview {
        final File root;
        final String key;
        final KnowledgeWorkspaceRoute.Status route;
        OwnerPreview(final File root, final String key, final KnowledgeWorkspaceRoute.Status route) {
            this.root = root;
            this.key = key;
            this.route = route;
        }
    }

    private void inspectOwner() {
        if (busy || isAppAccessLocked() || !ownerForeground) return;
        final int request = ownerRequest.incrementAndGet();
        final long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
        execute(getString(R.string.knowledge_portable_checking), () -> {
            synchronized (KnowledgeWorkspaceOperations.LOCK) {
                if (!ownerCurrent(request, epoch)) throw new IOException("Owner request expired");
                final File root = KnowledgeVaultBinding.capture(AppSettings.get(this).getNotebookDirectory());
                final String key = KnowledgeWorkspaceRoute.rootKey(root);
                final KnowledgeWorkspaceRoute.Status route =
                        KnowledgeWorkspaceRoute.inspect(getNoBackupFilesDir(), root).status;
                if (!ownerCurrent(request, epoch)
                        || !KnowledgeVaultBinding.matches(root, AppSettings.get(this).getNotebookDirectory())) {
                    throw new IOException("Owner request expired");
                }
                return new OwnerPreview(root, key, route);
            }
        }, preview -> {
            if (!ownerCurrent(request, epoch)) return;
            final int detail;
            switch (preview.route) {
                case LEGACY_UNBOUND: detail = R.string.knowledge_workspace_confirm_owner; break;
                case LEGACY_BOUND: detail = R.string.knowledge_workspace_owner_bound; break;
                case SCOPED: detail = R.string.knowledge_workspace_scoped; break;
                case RESTORE_PENDING: detail = R.string.knowledge_workspace_pending; break;
                default: detail = R.string.knowledge_workspace_unavailable;
            }
            final AlertDialog.Builder builder = new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_workspace_manage)
                    .setMessage(getString(detail, preview.root.getAbsolutePath()));
            if (preview.route == KnowledgeWorkspaceRoute.Status.LEGACY_UNBOUND) {
                builder.setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.knowledge_workspace_bind, (dialog, which) -> {
                            if (!busy && ownerCurrent(request, epoch)) confirmOwner(preview, request, epoch);
                        });
            } else {
                builder.setPositiveButton(android.R.string.ok, null);
            }
            ownerDialog = builder.show();
        }, failure -> noticeFailure(getString(R.string.knowledge_workspace_owner_failed)));
    }

    private void confirmOwner(final OwnerPreview preview, final int request, final long epoch) {
        execute(getString(R.string.knowledge_portable_checking), () ->
                KnowledgeWorkspaceOwner.confirmSelected(getNoBackupFilesDir(), preview.root, preview.key, epoch,
                        () -> AppSettings.get(this).getNotebookDirectory(), () -> ownerCurrent(request, epoch)),
                result -> {
                    if (!ownerCurrent(request, epoch)) return;
                    status.setText(R.string.knowledge_workspace_owner_saved);
                    new AlertDialog.Builder(this).setTitle(R.string.knowledge_workspace_manage)
                            .setMessage(R.string.knowledge_workspace_owner_saved)
                            .setPositiveButton(android.R.string.ok, null).show();
                }, failure -> noticeFailure(getString(R.string.knowledge_workspace_owner_failed)));
    }

    private void inspectPending() {
        if (busy || isAppAccessLocked()) return;
        final long expectedEpoch = KnowledgeWorkspaceOperations.selectionEpoch();
        execute(getString(R.string.knowledge_portable_checking), () -> {
            final File root = KnowledgeVaultBinding.capture(
                    AppSettings.get(this).getNotebookDirectory());
            final String key = KnowledgeWorkspaceRoute.rootKey(root);
            final KnowledgeWorkspaceRoute.Selection route = KnowledgeWorkspaceRoute.inspect(
                    getNoBackupFilesDir(), root);
            final JSONObject result;
            if (route.status == KnowledgeWorkspaceRoute.Status.RESTORE_PENDING) {
                result = KnowledgePendingRestore.inspect(this, key, expectedEpoch);
            } else {
                result = new JSONObject().put("status",
                        route.status == KnowledgeWorkspaceRoute.Status.UNAVAILABLE
                                ? "unavailable" : "missing_marker");
            }
            KnowledgePortableWorkspacePlan.requireEpoch(expectedEpoch);
            if (!KnowledgeVaultBinding.matches(root, AppSettings.get(this).getNotebookDirectory())) {
                throw new IOException("Notebook changed");
            }
            return result;
        }, result -> {
            if (!KnowledgeWorkspaceOperations.isSelectionCurrent(expectedEpoch)) {
                noticeFailure(getString(R.string.knowledge_portable_pending_unavailable));
                return;
            }
            final int message;
            switch (result.optString("status")) {
                case "coordinated_pending": message = R.string.knowledge_portable_pending_mixed; break;
                case "missing_marker": message = R.string.knowledge_portable_pending_none; break;
                case "invalid_marker": message = R.string.knowledge_portable_pending_bad_marker; break;
                case "missing_journal": message = R.string.knowledge_portable_pending_no_journal; break;
                case "invalid_journal": message = R.string.knowledge_portable_pending_bad_journal; break;
                case "hash_mismatch": message = R.string.knowledge_portable_pending_hash; break;
                case "ready": message = R.string.knowledge_portable_pending_ready; break;
                default: message = R.string.knowledge_portable_pending_unavailable;
            }
            final String detail = message == R.string.knowledge_portable_pending_ready
                    ? getString(message, result.optInt("count")) : getString(message);
            status.setText(detail);
            new AlertDialog.Builder(this).setTitle(R.string.knowledge_portable_pending_check)
                    .setMessage(detail).setPositiveButton(android.R.string.ok, null).show();
        }, failure -> noticeFailure(getString(R.string.knowledge_portable_pending_unavailable)));
    }

    private void restore(final Uri destination, final char[] key) {
        final KnowledgeMigrationPackage.Verified stage = verified;
        if (stage == null || !KnowledgeMigrationPackage.FORMAT.equals(stage.format)
                || busy || isAppAccessLocked()) { Arrays.fill(key, '\0'); return; }
        execute("Восстановление без перезаписи существующих файлов…", () -> {
            try {
                return KnowledgeMigrationRestore.install(this, stage, destination, key);
            } finally {
                Arrays.fill(key, '\0');
            }
        }, result -> {
            status.setText("Готово: добавлено " + result.installed + ", уже было "
                    + result.skipped + ", настроек применено " + result.preferences
                    + ". Скачанные модели потребуется установить отдельно. "
                    + "Перезапустите приложение для обновления сервисов и баз.");
            releaseStage();
        }, failure -> noticeFailure("Восстановление остановлено: возможен частичный импорт. "
                + "Существующие файлы сохранены; повторите операцию для пропущенных."));
    }

    private void previewRestore(final Uri destination) {
        final KnowledgeMigrationPackage.Verified stage = verified;
        if (stage == null || !KnowledgeMigrationPackage.FORMAT.equals(stage.format)) return;
        execute("Проверка существующих файлов в папке восстановления…",
                () -> KnowledgeMigrationRestore.inspect(this, stage, destination), result ->
                        new AlertDialog.Builder(this)
                                .setTitle("Предпросмотр восстановления")
                                .setMessage("Новых файлов: " + result.newFiles
                                        + ". Уже существуют и будут пропущены: "
                                        + result.existingFiles + ".\n\n"
                                        + "Проверка выполнена без изменений данных. "
                                        + "Файлы могут измениться до начала импорта, "
                                        + "поэтому во время восстановления совпадения "
                                        + "проверяются повторно. Настройки объединяются "
                                        + "после переноса файлов. Продолжить?")
                                .setNegativeButton("Отмена", null)
                                .setPositiveButton("Восстановить", (d, w) ->
                                        requestPassword(false, key -> restore(destination, key)))
                                .show(),
                failure -> noticeFailure("Невозможно проверить папку назначения. "
                        + "Выберите другую папку при повторном импорте."));
    }

    private interface Work<T> { T run() throws Exception; }
    private interface Done<T> { void done(T value); }
    private interface Failed { void failed(Exception error); }

    private <T> void execute(final String message, final Work<T> task,
                             final Done<T> done, final Failed failed) {
        if (busy) return;
        busy = true;
        setActionsEnabled(false);
        final int run = ++generation;
        status.setText(message);
        worker.submit(() -> {
            T value = null;
            Exception error = null;
            try { value = task.run(); }
            catch (Exception exception) { error = exception; }
            final T result = value;
            final Exception failure = error;
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing() || isDestroyed() || generation != run) return;
                setActionsEnabled(true);
                if (isAppAccessLocked()) {
                    if (result instanceof KnowledgeMigrationPackage.Verified) {
                        final File stage = ((KnowledgeMigrationPackage.Verified) result).staging;
                        worker.submit(() -> deleteStage(stage));
                    }
                    releaseStage();
                    return;
                }
                if (failure == null) done.done(result);
                else failed.failed(failure);
            });
        });
    }

    private void setActionsEnabled(final boolean enabled) {
        exportButton.setEnabled(enabled);
        importButton.setEnabled(enabled);
        pendingButton.setEnabled(enabled);
        ownerButton.setEnabled(enabled);
    }

    private void progress(final String message) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) status.setText(message);
        });
    }

    private void noticeFailure(final String message) {
        status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private static String human(final long bytes) {
        if (bytes < 1_000_000) return bytes / 1024 + " КиБ";
        if (bytes < 1_000_000_000) return bytes / 1_048_576 + " МиБ";
        return bytes / 1_073_741_824 + " ГиБ";
    }

    private void releaseStage() {
        clearPortableSettingsKey();
        final KnowledgeMigrationPackage.Verified old = verified;
        verified = null;
        portableRestoreSession = false;
        portableRestorePickerActive = false;
        pendingPortableRestoreUri = null;
        portableRootKey = null;
        portableRootEpoch = -1L;
        if (old != null) worker.submit(() -> deleteStage(old.staging));
    }

    private void clearExportKey() {
        if (pendingExportKey != null) Arrays.fill(pendingExportKey, '\0');
        pendingExportKey = null;
    }

    private void purgeOldStages() {
        worker.submit(() -> {
            KnowledgePortableMigrationExport.purgeOldStages(getCacheDir());
            KnowledgePortableDatabaseOffline.purgeOldChecks(getCacheDir(), System.currentTimeMillis());
            final File[] files = getCacheDir().listFiles();
            if (files == null) return;
            for (final File file : files) {
                if (file.getName().startsWith("dpks-migration-stage-")
                        && System.currentTimeMillis() - file.lastModified() > 12 * 60 * 60_000L) {
                    deleteStage(file);
                }
            }
        });
    }

    private void deleteStage(final File root) {
        try {
            final File cache = getCacheDir().getCanonicalFile();
            final File safe = root.getCanonicalFile();
            if (!safe.getParentFile().equals(cache)
                    || !safe.getName().startsWith("dpks-migration-stage-")) return;
            deleteRecursive(safe, safe.getCanonicalPath());
        } catch (IOException ignored) { }
    }

    private static void deleteRecursive(final File file, final String root) throws IOException {
        final String path = file.getCanonicalPath();
        if (!path.equals(root) && !path.startsWith(root + File.separator)) {
            throw new IOException("Refusing to clean outside staging root");
        }
        if (file.isDirectory()) {
            final File[] children = file.listFiles();
            if (children != null) {
                for (final File child : children) deleteRecursive(child, root);
            }
        }
        // App-created ephemeral staging file only.
        if (!file.delete()) throw new IOException("Could not clean staging file");
    }

    @Override
    protected void onDestroy() {
        ++generation;
        ownerRequest.incrementAndGet();
        ownerForeground = false;
        portableExportActive = false;
        clearPortableExport();
        clearExportKey();
        clearPortableSettingsKey();
        worker.shutdownNow();
        if (!busy && verified != null) deleteStage(verified.staging);
        super.onDestroy();
    }
}
