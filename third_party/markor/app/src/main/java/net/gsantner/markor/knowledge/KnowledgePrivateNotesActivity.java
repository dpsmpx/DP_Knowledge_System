/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;

import com.google.android.material.button.MaterialButton;

import net.gsantner.markor.R;
import net.gsantner.markor.activity.MarkorBaseActivity;
import net.gsantner.markor.activity.MainActivity;
import net.gsantner.markor.activity.AppSetupDialog;
import net.gsantner.markor.model.AppSettings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Isolated Markdown-only private notebook. No disk plaintext, cached index, or
 * unencrypted automatic backup. The normal shared Markdown notebook remains
 * available as a separate, deliberately unencrypted Obsidian-compatible mode.
 */
public final class KnowledgePrivateNotesActivity extends MarkorBaseActivity {
    private static final int PICK_FOLDER = 7081;
    private static final int PICK_ZIP = 7082;
    private static final int PICK_ENCRYPTED = 7083;
    private static final int EXPORT_ENCRYPTED = 7084;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<String, byte[]> notes = new LinkedHashMap<>();
    private final ArrayList<String> titles = new ArrayList<>();
    private KnowledgePrivateNotesStore store;
    private ArrayAdapter<String> adapter;
    private TextView status;
    private Button newNoteButton;
    private Button notebookTools;
    private PopupMenu activeNotebookMenu;
    private AlertDialog notebookInfoDialog;
    private AlertDialog sharedModeDialog;
    private AlertDialog importDialog;
    private char[] sessionPassword;
    private char[] pendingPassword;
    private AlertDialog activeEditorDialog;
    private EditText activeEditorText;
    private AlertDialog unlockDialog;
    private AlertDialog quoteDialog;
    private AlertDialog relatedDialog;
    private KnowledgeBookQuoteTransfer.Pending pendingBookQuote;
    private String pendingBookSha;
    private String pendingBookPassage;
    private EditText unlockText;
    private EditText unlockConfirm;
    private Uri queuedUri;
    private int queuedAction;
    private boolean promptShowing;
    private boolean busy;
    private volatile boolean foreground;
    private volatile int sessionEpoch;

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        store = new KnowledgePrivateNotesStore(this);
        final Intent source = getIntent();
        if (source != null) {
            final String linkSha = source.getStringExtra(KnowledgeBookBacklinks.EXTRA_BOOK_SHA);
            source.removeExtra(KnowledgeBookBacklinks.EXTRA_BOOK_SHA);
            final String passageUri = source.getStringExtra(KnowledgeBookBacklinks.EXTRA_PASSAGE_URI);
            source.removeExtra(KnowledgeBookBacklinks.EXTRA_PASSAGE_URI);
            if (KnowledgeNotesMode.isPrivate(this) && KnowledgeBookBacklinks.validSha(linkSha)
                    && (passageUri == null || KnowledgeBookBacklinks.validPassage(linkSha, passageUri))) {
                pendingBookSha = linkSha;
                pendingBookPassage = passageUri;
            }
            final String token = source.getStringExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN);
            source.removeExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN);
            if (KnowledgeNotesMode.isPrivate(this)) {
                pendingBookQuote = KnowledgeBookQuoteTransfer.consume(token);
            } else {
                KnowledgeBookQuoteTransfer.cancel(token);
            }
        }

        final LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        final int padding = (int) (16 * getResources().getDisplayMetrics().density);
        page.setPadding(padding, padding, padding, padding);

        final TextView heading = new TextView(this);
        heading.setText(R.string.dpks_private_heading);
        heading.setTextSize(22);
        page.addView(heading);
        status = new TextView(this);
        status.setText(R.string.dpks_private_closed);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status);

        final LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        newNoteButton = new MaterialButton(this);
        newNoteButton.setText(R.string.dpks_private_new_note);
        newNoteButton.setMinHeight(dp(48));
        newNoteButton.setOnClickListener(view -> {
            if (canUseNotebook()) editNote(null);
        });
        actions.addView(newNoteButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        notebookTools = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        notebookTools.setText(R.string.dpks_private_tools);
        notebookTools.setMinHeight(dp(48));
        notebookTools.setOnClickListener(this::showNotebookTools);
        final LinearLayout.LayoutParams toolsParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        toolsParams.setMarginStart(dp(8));
        actions.addView(notebookTools, toolsParams);
        page.addView(actions);
        refreshNotebookActions();

        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, titles);
        final ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (canUseNotebook() && position >= 0 && position < titles.size()) {
                editNote(titles.get(position));
            }
        });
        page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));

        setContentView(page);
    }

    private int dp(final int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private boolean canUseNotebook() {
        return foreground && !busy && sessionPassword != null && !isAppAccessLocked()
                && !isFinishing() && !isDestroyed();
    }

    private void refreshNotebookActions() {
        final boolean enabled = canUseNotebook();
        if (newNoteButton != null) newNoteButton.setEnabled(enabled);
        if (notebookTools != null) notebookTools.setEnabled(enabled);
        if (!enabled && activeNotebookMenu != null) activeNotebookMenu.dismiss();
    }

    private void showNotebookTools(final View anchor) {
        if (!canUseNotebook()) return;
        if (activeNotebookMenu != null) activeNotebookMenu.dismiss();
        final PopupMenu menu = new PopupMenu(this, anchor);
        activeNotebookMenu = menu;
        final int epoch = sessionEpoch;
        addNotebookAction(menu, R.string.dpks_private_import, epoch, this::chooseImport);
        addNotebookAction(menu, R.string.dpks_private_export, epoch, this::pickExport);
        addNotebookAction(menu, R.string.dpks_private_settings, epoch,
                () -> AppSetupDialog.show(this, false));
        addNotebookAction(menu, R.string.dpks_private_info, epoch, this::showNotebookInfo);
        addNotebookAction(menu, R.string.dpks_private_shared, epoch, this::offerSharedMode);
        menu.setOnDismissListener(dismissed -> {
            if (activeNotebookMenu == dismissed) activeNotebookMenu = null;
        });
        menu.show();
    }

    private void addNotebookAction(final PopupMenu menu, final int title,
                                   final int epoch, final Runnable action) {
        menu.getMenu().add(title).setOnMenuItemClickListener(item -> {
            if (epoch == sessionEpoch && canUseNotebook()) action.run();
            return true;
        });
    }

    private void showNotebookInfo() {
        if (!canUseNotebook()) return;
        notebookInfoDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.dpks_private_info)
                .setMessage(R.string.dpks_private_info_body)
                .setPositiveButton(android.R.string.ok, null).create();
        notebookInfoDialog.setOnDismissListener(dialog -> notebookInfoDialog = null);
        notebookInfoDialog.show();
    }

    private void dismissNotebookChrome() {
        if (activeNotebookMenu != null) activeNotebookMenu.dismiss();
        if (notebookInfoDialog != null) notebookInfoDialog.dismiss();
        if (sharedModeDialog != null) sharedModeDialog.dismiss();
        if (importDialog != null) importDialog.dismiss();
    }

    private void offerSharedMode() {
        // Also reachable directly from the password dialog, without decrypting the notebook.
        if (!foreground || busy || isAppAccessLocked() || isFinishing() || isDestroyed()) return;
        final int epoch = sessionEpoch;
        sharedModeDialog = new AlertDialog.Builder(this)
                .setTitle("Открытая папка")
                .setMessage("Заметки в общей папке доступны другим приложениям и не зашифрованы. "
                        + "Приватный архив сохраняется отдельно и не удаляется. "
                        + "Открыть его без пароля будет невозможно.")
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> {
                    if (foreground && epoch == sessionEpoch && sessionPassword == null) promptPassword();
                })
                .setPositiveButton("Переключиться", (dialog, which) -> {
                    if (!foreground || busy || epoch != sessionEpoch || isAppAccessLocked()) return;
                    KnowledgeNotesMode.setPrivate(this, false);
                    startActivity(new Intent(this, MainActivity.class).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    finish();
                }).create();
        sharedModeDialog.setOnDismissListener(dialog -> sharedModeDialog = null);
        sharedModeDialog.show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        refreshNotebookActions();
        if (!isAppAccessLocked() && sessionPassword == null) {
            getWindow().getDecorView().post(this::promptPassword);
        }
    }

    @Override
    protected void onAppUnlocked() {
        super.onAppUnlocked();
        refreshNotebookActions();
        if (sessionPassword == null) getWindow().getDecorView().post(this::promptPassword);
    }

    private void promptPassword() {
        if (isFinishing() || isDestroyed() || isAppAccessLocked() || busy
                || promptShowing || sessionPassword != null) return;
        promptShowing = true;
        final boolean creating = !store.exists();
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(creating ? "Новый пароль (от 5 символов)" : "Пароль хранилища");
        final LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.addView(input);
        final EditText confirmation = new EditText(this);
        if (creating) {
            confirmation.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            confirmation.setHint("Повторите новый пароль");
            fields.addView(confirmation);
        }
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(creating ? "Создать приватное хранилище" : "Открыть заметки")
                .setMessage(creating ? "Рекомендуется длинная уникальная парольная фраза. "
                        + "Потерянный пароль восстановить нельзя." : "Введите пароль от заметок.")
                .setView(fields)
                .setCancelable(false)
                .setNegativeButton("Общая папка", (d, w) -> offerSharedMode())
                .setPositiveButton(creating ? "Создать" : "Открыть", null)
                .create();
        unlockDialog = dialog;
        unlockText = input;
        unlockConfirm = confirmation;
        dialog.setOnDismissListener(d -> {
            promptShowing = false;
            if (unlockDialog == dialog) {
                unlockDialog = null;
                unlockText = null;
                unlockConfirm = null;
            }
        });
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    final char[] entered = new char[input.length()];
                    input.getText().getChars(0, input.length(), entered, 0);
                    input.getText().clear();
                    if (creating) {
                        final char[] again = new char[confirmation.length()];
                        confirmation.getText().getChars(0, confirmation.length(), again, 0);
                        confirmation.getText().clear();
                        final boolean same = Arrays.equals(entered, again);
                        Arrays.fill(again, '\0');
                        if (!same) {
                            Arrays.fill(entered, '\0');
                            message("Пароли не совпадают");
                            return;
                        }
                    }
                    if (Character.codePointCount(entered, 0, entered.length) < 5) {
                        Arrays.fill(entered, '\0');
                        message("Пароль должен содержать не менее 5 символов");
                        return;
                    }
                    dialog.dismiss();
                    pendingPassword = entered;
                    final char[] workPassword = entered.clone();
                    execute("Проверка пароля…", () -> {
                        try {
                            if (creating) {
                                // Atomic encrypted empty ZIP. Never write plaintext to disk.
                                store.write(new LinkedHashMap<>(), workPassword);
                            }
                            return store.read(workPassword);
                        } finally {
                            Arrays.fill(workPassword, '\0');
                        }
                    }, result -> {
                        pendingPassword = null;
                        sessionPassword = entered;
                        notes.putAll(result);
                        refreshList();
                        status.setText("Хранилище открыто · " + notes.size() + " заметок");
                        if (pendingBookQuote != null) {
                            confirmPendingBookQuote();
                        } else if (pendingBookSha != null) {
                            showBookRelatedNotes();
                        } else if (queuedUri != null) {
                            final Uri uri = queuedUri;
                            final int action = queuedAction;
                            queuedUri = null;
                            consumeSelection(action, uri);
                        } else if (creating) {
                            new AlertDialog.Builder(this)
                                    .setTitle("Перенести имеющиеся заметки?")
                                    .setMessage("Можно скопировать Markdown-файлы текущей общей "
                                            + "папки в зашифрованный блокнот. Все исходники "
                                            + "останутся в открытой папке, пока вы отдельно "
                                            + "не проверите перенос и не удалите их сами.")
                                    .setNegativeButton("Позже", null)
                                    .setPositiveButton("Скопировать и зашифровать",
                                            (confirmationDialog, which) -> importCurrentNotebook())
                                    .show();
                        }
                    }, failure -> {
                        pendingPassword = null;
                        Arrays.fill(entered, '\0');
                        message("Неверный пароль или ошибка зашифрованного хранилища");
                        promptPassword();
                    });
                }));
        dialog.show();
    }

    private void refreshList() {
        titles.clear();
        titles.addAll(new TreeMap<>(notes).keySet());
        adapter.notifyDataSetChanged();
    }

    /** Search only already-decrypted session notes, after a successful password check. */
    private void showBookRelatedNotes() {
        if (pendingBookSha == null || sessionPassword == null || isAppAccessLocked() || busy) {
            return;
        }
        final String sha = pendingBookSha;
        final String uri = pendingBookPassage;
        pendingBookSha = null; // One-shot request, never persisted across process death.
        pendingBookPassage = null;
        final Map<String, byte[]> snapshot = new LinkedHashMap<>();
        for (final Map.Entry<String, byte[]> item : notes.entrySet()) {
            snapshot.put(item.getKey(), item.getValue().clone());
        }
        execute("Ищу точные ссылки на книгу в разблокированных заметках…", () -> {
            try {
                return uri == null ? KnowledgeBookBacklinks.privateNotes(snapshot, sha)
                        : KnowledgeBookBacklinks.privateNotes(snapshot, sha, uri);
            } finally {
                discardResult(snapshot);
            }
        }, summary -> showPrivateRelatedPage(summary, 0, sha, uri), failure ->
                message("Поиск связей не завершён: заметки не изменены"));
    }

    private void showPrivateRelatedPage(final KnowledgeBookBacklinks.Summary matches,
                                        final int pageIndex, final String sha, final String uri) {
        if (sessionPassword == null || isAppAccessLocked() || busy) return;
        final int pages = KnowledgeBookBacklinks.pageCount(matches);
        final String title = uri == null ? "Заметки по книге · " + matches.names.size()
                : getString(R.string.knowledge_book_passage_notes_count, matches.names.size());
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setNegativeButton("Закрыть", null);
        if (pages == 0) {
            dialog.setMessage(uri == null ? "В зашифрованном блокноте проверено заметок: "
                    + matches.scannedNotes + ". Точных ссылок на книгу не найдено."
                    : getString(R.string.knowledge_book_passage_notes_empty, matches.scannedNotes));
        } else {
            final java.util.List<String> page = KnowledgeBookBacklinks.page(matches, pageIndex);
            dialog.setTitle(title + " · "
                    + (pageIndex + 1) + "/" + pages)
                    .setItems(page.toArray(new String[0]), (ignored, index) -> {
                        if (sessionPassword == null || isAppAccessLocked() || busy) return;
                        final String name = page.get(index);
                        if (uri != null) {
                            try {
                                if (!KnowledgeBookBacklinks.matchesPassage(notes.get(name), sha, uri)) {
                                    message(getString(R.string.knowledge_book_passage_notes_stale));
                                    return;
                                }
                            } catch (IOException invalid) {
                                message(getString(R.string.knowledge_book_passage_notes_stale));
                                return;
                            }
                        }
                        editNote(name);
                    });
            if (pageIndex > 0) dialog.setNeutralButton("Назад", (ignored, which) ->
                    showPrivateRelatedPage(matches, pageIndex - 1, sha, uri));
            if (pageIndex + 1 < pages) dialog.setPositiveButton("Далее", (ignored, which) ->
                    showPrivateRelatedPage(matches, pageIndex + 1, sha, uri));
        }
        final AlertDialog shown = dialog.create();
        relatedDialog = shown;
        shown.setOnDismissListener(d -> {
            if (relatedDialog == shown) relatedDialog = null;
        });
        shown.show();
    }

    /** Explicit opt-in: only an unlocked session can commit the incoming book note. */
    private void confirmPendingBookQuote() {
        if (pendingBookQuote == null || sessionPassword == null || isAppAccessLocked()) return;
        final KnowledgeBookQuoteTransfer.Pending quote = pendingBookQuote;
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Сохранить заметку по книге в зашифрованном блокноте?")
                .setMessage("Источник: библиотека книг DPKS.\n\nНовая Markdown-заметка: "
                        + quote.name + "\n\nЦитата и возможная авторская аннотация "
                        + "будут зашифрованы паролем вашего "
                        + "приватного блокнота. Исходная книга сохранится отдельно и "
                        + "остаётся незашифрованной. Передача работает только в памяти; "
                        + "при отмене или уходе из приложения текст будет отброшен.")
                .setNegativeButton("Отменить", (d, w) -> clearPendingBookQuote())
                .setPositiveButton("Зашифровать и сохранить", (d, w) -> {
                    if (pendingBookQuote != quote || sessionPassword == null
                            || isAppAccessLocked() || busy) {
                        clearPendingBookQuote();
                        return;
                    }
                    final String name;
                    try {
                        name = KnowledgeBookQuoteTransfer.availableName(quote.name, notes.keySet());
                    } catch (IOException invalid) {
                        message("Не удалось подобрать безопасное имя заметки");
                        clearPendingBookQuote();
                        return;
                    }
                    final Map<String, byte[]> updated = new LinkedHashMap<>(notes);
                    final byte[] value = quote.markdown.clone();
                    updated.put(name, value);
                    try { saveNext(updated); }
                    finally {
                        Arrays.fill(value, (byte) 0);
                        clearPendingBookQuote();
                    }
                }).create();
        quoteDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (quoteDialog == dialog) quoteDialog = null;
            clearPendingBookQuote();
        });
        dialog.show();
    }

    private void clearPendingBookQuote() {
        if (pendingBookQuote != null) pendingBookQuote.clear();
        pendingBookQuote = null;
    }

    private void editNote(@Nullable final String existingName) {
        final EditText editor = new EditText(this);
        editor.setMinLines(5);
        editor.setGravity(Gravity.TOP);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if (existingName != null) {
            final byte[] raw = notes.get(existingName);
            if (raw != null) editor.setText(new String(raw, StandardCharsets.UTF_8));
        }
        final EditText nameInput = new EditText(this);
        nameInput.setSingleLine(true);
        nameInput.setHint("Путь/Название.md");
        if (existingName != null) nameInput.setText(existingName);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(nameInput);
        content.addView(editor);
        // The button is never added for ordinary notes. No private text or path
        // enters the external Intent; only a validated book/citation digest pair.
        final KnowledgeBookNoteLink.Reference linkedSource = existingName == null ? null
                : KnowledgeBookNoteLink.findFirst(editor.getText().toString());
        final Button sourceButton;
        if (linkedSource != null) {
            sourceButton = new Button(this);
            sourceButton.setText("Открыть книгу-источник в DPKS");
            content.addView(sourceButton);
        } else {
            sourceButton = null;
        }
        final AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(existingName == null ? "Новая заметка" : "Изменить заметку")
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Сохранить", null);
        if (existingName != null) {
            builder.setNeutralButton("Удалить", (d, w) -> confirmDelete(existingName));
        }
        final AlertDialog dialog = builder.create();
        if (sourceButton != null) {
            sourceButton.setOnClickListener(view -> {
                if (sessionPassword == null || isAppAccessLocked()) return;
                final KnowledgeBookNoteLink.Reference link = KnowledgeBookNoteLink.findFirst(
                        editor.getText().toString());
                if (link == null) {
                    message("В заметке больше нет корректной ссылки на книгу");
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle("Открыть книгу-источник?")
                        .setMessage("Несохранённые правки этой заметки будут потеряны. "
                                + "DPKS сверит SHA-256 оригинала и точный фрагмент перед показом. "
                                + "Сам текст приватной заметки никуда не передаётся.")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton("Проверить источник", (confirmationDialog, which) -> {
                            if (isAppAccessLocked() || sessionPassword == null) return;
                            final Intent intent = new Intent(this, KnowledgeBooksActivity.class);
                            intent.putExtra(KnowledgeBookNoteLink.EXTRA_URI, link.uri);
                            dialog.dismiss();
                            startActivity(intent);
                        }).show();
            });
        }
        activeEditorDialog = dialog;
        activeEditorText = editor;
        dialog.setOnDismissListener(d -> {
            editor.getText().clear();
            if (activeEditorDialog == dialog) {
                activeEditorDialog = null;
                activeEditorText = null;
            }
        });
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    final String path = nameInput.getText().toString().trim();
                    if (!KnowledgeNotesArchive.validNotePath(path)
                            || (existingName == null && notes.containsKey(path))
                            || (existingName != null && !existingName.equals(path)
                            && notes.containsKey(path))) {
                        message("Недопустимое имя или заметка уже существует");
                        return;
                    }
                    final byte[] value = editor.getText().toString()
                            .getBytes(StandardCharsets.UTF_8);
                    if (value.length > KnowledgeNotesArchive.MAX_NOTE_BYTES) {
                        message("Заметка слишком большая");
                        return;
                    }
                    final Map<String, byte[]> next = new LinkedHashMap<>(notes);
                    if (existingName != null) next.remove(existingName);
                    next.put(path, value);
                    saveNext(next);
                    editor.getText().clear();
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private void confirmDelete(final String name) {
        new AlertDialog.Builder(this)
                .setTitle("Удалить заметку?")
                .setMessage(name)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Удалить", (d, w) -> {
                    final Map<String, byte[]> next = new LinkedHashMap<>(notes);
                    next.remove(name);
                    saveNext(next);
                }).show();
    }

    private void saveNext(final Map<String, byte[]> next) {
        if (sessionPassword == null) return;
        // UI note buffers are scrubbed onStop. Never let a background save
        // observe those mutations or the session key being cleared mid-KDF.
        final Map<String, byte[]> prepared = new LinkedHashMap<>();
        for (final Map.Entry<String, byte[]> entry : next.entrySet()) {
            prepared.put(entry.getKey(), entry.getValue().clone());
        }
        final char[] key = sessionPassword.clone();
        execute("Шифрование и сохранение…", () -> {
            try {
                store.write(prepared, key);
                return store.read(key);
            } finally {
                discardResult(prepared);
                Arrays.fill(key, '\0');
            }
        }, result -> {
            clearNotes();
            notes.putAll(result);
            refreshList();
            status.setText("Сохранено · " + notes.size() + " заметок");
        }, failure -> message("Не удалось сохранить: предыдущий архив не изменён"));
    }

    private void chooseImport() {
        if (!canUseNotebook()) return;
        final int epoch = sessionEpoch;
        importDialog = new AlertDialog.Builder(this)
                .setTitle("Импорт заметок через SAF")
                .setItems(new String[]{"Текущая общая папка DPKS",
                        "Папка через SAF (.md/.txt)", "ZIP с открытыми заметками",
                        "Зашифрованный архив (.dpksn)"}, (d, choice) -> {
                    if (epoch != sessionEpoch || !canUseNotebook()) return;
                    if (choice == 0) {
                        importCurrentNotebook();
                        return;
                    }
                    final Intent intent;
                    final int request;
                    if (choice == 1) {
                        intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                        request = PICK_FOLDER;
                    } else {
                        intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType(choice == 2 ? "application/zip" : "*/*");
                        request = choice == 2 ? PICK_ZIP : PICK_ENCRYPTED;
                    }
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivityForResult(intent, request);
                }).create();
        importDialog.setOnDismissListener(dialog -> importDialog = null);
        importDialog.show();
    }

    private void importCurrentNotebook() {
        if (sessionPassword == null) return;
        final char[] key = sessionPassword.clone();
        execute("Перенос из общей папки…", () -> {
            try {
                final Map<String, byte[]> incoming = KnowledgeNotesSaf.readLocalFolder(
                        AppSettings.get(this).getNotebookDirectory());
                return mergeAndSave(incoming, key);
            } finally {
                Arrays.fill(key, '\0');
            }
        }, this::showImported, failure ->
                message("Не удалось импортировать общую папку — исходники не изменены"));
    }

    private void pickExport() {
        final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/octet-stream");
        intent.putExtra(Intent.EXTRA_TITLE, "dpks-notes.dpksn");
        startActivityForResult(intent, EXPORT_ENCRYPTED);
    }

    @Override
    protected void onActivityResult(final int requestCode, final int resultCode,
                                    @Nullable final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode < PICK_FOLDER || requestCode > EXPORT_ENCRYPTED) return;
        if (sessionPassword == null) {
            queuedUri = data.getData();
            queuedAction = requestCode;
            promptPassword();
        } else {
            consumeSelection(requestCode, data.getData());
        }
    }

    private void consumeSelection(final int requestCode, final Uri uri) {
        if (sessionPassword == null) return;
        final char[] key = sessionPassword.clone();
        if (requestCode == EXPORT_ENCRYPTED) {
            execute("Экспорт зашифрованного архива…", () -> {
                try {
                    final byte[] encrypted = store.encryptedSnapshot(key);
                    try (OutputStream output = getContentResolver().openOutputStream(uri, "w")) {
                        if (output == null) throw new IOException("SAF output unavailable");
                        output.write(encrypted);
                        output.flush();
                    } finally {
                        Arrays.fill(encrypted, (byte) 0);
                    }
                } finally {
                    Arrays.fill(key, '\0');
                }
                return 0;
            }, count -> message("Зашифрованный архив экспортирован"),
                    failure -> message("Экспорт не завершён: проверьте выбранный файл"));
            return;
        }
        execute("Чтение и проверка источника…", () -> {
            try {
                final Map<String, byte[]> incoming;
                if (requestCode == PICK_FOLDER) {
                    incoming = KnowledgeNotesSaf.readTree(this, uri);
                } else {
                    try (InputStream input = getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new IOException("SAF input unavailable");
                        incoming = requestCode == PICK_ZIP
                                ? KnowledgeNotesSaf.readZip(input)
                                : KnowledgeNotesSaf.readEncrypted(input, key);
                    }
                }
                return mergeAndSave(incoming, key);
            } finally {
                Arrays.fill(key, '\0');
            }
        }, this::showImported, failure ->
                message("Импорт отклонён: неверный пароль, повреждённый или опасный архив"));
    }

    private ImportResult mergeAndSave(final Map<String, byte[]> incoming, final char[] key)
            throws IOException, GeneralSecurityException {
        if (incoming.isEmpty()) throw new IOException("No supported notes found");
        final Map<String, byte[]> updated = new LinkedHashMap<>(store.read(key));
        int added = 0;
        for (final Map.Entry<String, byte[]> entry : incoming.entrySet()) {
            if (!updated.containsKey(entry.getKey())) {
                updated.put(entry.getKey(), entry.getValue());
                added++;
            }
        }
        if (added > 0) store.write(updated, key);
        return new ImportResult(store.read(key), added, incoming.size() - added);
    }

    private void showImported(final ImportResult result) {
        clearNotes();
        notes.putAll(result.notes);
        refreshList();
        message("Импортировано: " + result.added + ", совпадений пропущено: "
                + result.skipped + ". Исходные файлы сохранены.");
    }

    private void message(final String text) {
        status.setText(text);
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private interface Work<T> { T run() throws Exception; }
    private interface Done<T> { void run(T value); }
    private interface Failure { void run(Exception error); }

    private <T> void execute(final String progress, final Work<T> action,
                             final Done<T> done, final Failure failed) {
        if (busy) return;
        busy = true;
        refreshNotebookActions();
        final int epoch = sessionEpoch;
        status.setText(progress);
        io.submit(() -> {
            T value = null;
            Exception error = null;
            try {
                value = action.run();
            } catch (Exception exception) {
                error = exception;
            }
            final T finalValue = value;
            final Exception finalError = error;
            runOnUiThread(() -> {
                busy = false;
                refreshNotebookActions();
                if (isFinishing() || isDestroyed() || !foreground || epoch != sessionEpoch) {
                    discardResult(finalValue);
                    if (foreground && sessionPassword == null) promptPassword();
                    return;
                }
                if (finalError == null) done.run(finalValue);
                else failed.run(finalError);
                refreshNotebookActions();
                if (sessionPassword == null && !promptShowing) promptPassword();
            });
        });
    }

    private static void discardResult(final Object result) {
        if (result instanceof ImportResult) {
            discardResult(((ImportResult) result).notes);
        } else if (result instanceof Map) {
            for (final Object value : ((Map<?, ?>) result).values()) {
                if (value instanceof byte[]) Arrays.fill((byte[]) value, (byte) 0);
            }
        }
    }

    private void clearNotes() {
        for (final byte[] raw : notes.values()) Arrays.fill(raw, (byte) 0);
        notes.clear();
        titles.clear();
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    @Override
    protected void onStop() {
        super.onStop();
        foreground = false;
        sessionEpoch++;
        dismissNotebookChrome();
        refreshNotebookActions();
        if (activeEditorText != null) activeEditorText.getText().clear();
        if (activeEditorDialog != null) activeEditorDialog.dismiss();
        if (unlockText != null) unlockText.getText().clear();
        if (unlockConfirm != null) unlockConfirm.getText().clear();
        if (unlockDialog != null) unlockDialog.dismiss();
        if (quoteDialog != null) quoteDialog.dismiss();
        if (relatedDialog != null) relatedDialog.dismiss();
        clearPendingBookQuote();
        // Do not leave unlocked text/password in an Activity while in background.
        clearNotes();
        if (sessionPassword != null) Arrays.fill(sessionPassword, '\0');
        sessionPassword = null;
        if (pendingPassword != null) Arrays.fill(pendingPassword, '\0');
        pendingPassword = null;
        status.setText(R.string.dpks_private_closed);
    }

    @Override
    protected void onDestroy() {
        dismissNotebookChrome();
        io.shutdownNow();
        super.onDestroy();
    }

    private static final class ImportResult {
        final Map<String, byte[]> notes;
        final int added;
        final int skipped;

        ImportResult(final Map<String, byte[]> notes, final int added, final int skipped) {
            this.notes = notes;
            this.added = added;
            this.skipped = skipped;
        }
    }
}
