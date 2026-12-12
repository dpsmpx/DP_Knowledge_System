/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;

import net.gsantner.markor.R;
import net.gsantner.markor.activity.MarkorBaseActivity;
import net.gsantner.markor.model.AppSettings;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** First offline book shelf: private SAF import and literal, source-cited search. */
public final class KnowledgeBooksActivity extends MarkorBaseActivity {
    private static final int PICK_BOOK = 7401;
    private static final int CREATE_CITATION = 7402;
    private static final int PASSAGE_PAGE_SIZE = 40;
    private static final int COLLECTION_PAGE_SIZE = 40;
    private static final String PROGRESS_PREFERENCES = "dpks-book-reading-position-v1";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<KnowledgeBookStore.Book> books = new ArrayList<>();
    private final List<KnowledgeBookText.Passage> results = new ArrayList<>();
    private final List<KnowledgeBookLibrarySearch.Hit> collectionHits = new ArrayList<>();
    private final List<KnowledgeBookLibraryQuestionEvidence.Hit> collectionQuestionHits =
            new ArrayList<>();
    private final List<KnowledgeBookLibrarySearch.BookCount> collectionBookCounts = new ArrayList<>();
    private KnowledgeBookStore store;
    private KnowledgeBookStore.Book selected;
    private KnowledgeBookText.Result extracted;
    private ArrayAdapter<String> bookAdapter;
    private ArrayAdapter<String> resultAdapter;
    private ArrayAdapter<String> collectionAdapter;
    private LinearLayout shelf;
    private LinearLayout reader;
    private LinearLayout collectionResults;
    private TextView status;
    private TextView resultsStatus;
    private TextView collectionStatus;
    private TextView bookTitle;
    private String readingPosition = "";
    private String readThroughPosition = "";
    private Button resumeButton;
    private Button previousPassages;
    private Button nextPassages;
    private Button previousCollection;
    private Button nextCollection;
    private Button collectionTools;
    private AlertDialog activeLibraryQuestionDialog;
    private AlertDialog activeReaderStatus;
    private AlertDialog activeQuoteDialog;
    private AlertDialog activeQuoteActions;
    private boolean readerForeground;
    private int readerSession;
    private PopupMenu activeReaderMenu;
    private String activeCollectionQuery = "";
    private boolean collectionQuestionMode;
    private String activeLibraryEvidenceQuestion = "";
    private int collectionPageIndex;
    private String activePassageQuery = "";
    private int passagePageIndex;
    private KnowledgeBookQuestionEvidence.Summary questionEvidence;
    private List<KnowledgeBookQuestionEvidence.Hit> questionPage = Collections.emptyList();
    private boolean questionMode;
    private String activeEvidenceQuestion = "";
    private Button evidenceWorksheetButton;
    private EditText query;
    private EditText collectionQuery;
    private Button importButton;
    private int generation;
    private boolean busy;
    private byte[] pendingCitation;
    private String pendingCitationName;
    private List<KnowledgeBookStore.Book> pendingCitationSources = Collections.emptyList();
    private boolean pendingDPLearnTransfer;
    private KnowledgeBookNoteLink.Reference pendingSourceLink;
    private EditText activeAnnotationInput;
    private EditText activeDecisionChecksInput;
    private final OnBackPressedCallback back = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() { showShelf(); }
    };

    @Override
    protected void onCreate(@Nullable final Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        KnowledgePdfText.initialize(getApplicationContext());
        store = new KnowledgeBookStore(new File(getFilesDir(), KnowledgeBookStore.DIRECTORY));
        final Intent sourceIntent = getIntent();
        if (sourceIntent != null) {
            pendingSourceLink = KnowledgeBookNoteLink.parse(
                    sourceIntent.getStringExtra(KnowledgeBookNoteLink.EXTRA_URI));
            sourceIntent.removeExtra(KnowledgeBookNoteLink.EXTRA_URI);
        }
        getOnBackPressedDispatcher().addCallback(this, back);

        final LinearLayout outer = column();
        outer.setPadding(dp(16), dp(12), dp(16), dp(12));
        shelf = column();
        shelf.addView(label("Библиотека книг", 23));
        shelf.addView(label("Изучение без сети · PDF с текстом, EPUB, FB2, DOCX, TXT, Markdown.", 14));
        shelf.addView(menuButton(getString(R.string.knowledge_book_shelf_tools), this::showShelfTools));
        importButton = button("Импортировать книгу", () -> chooseBook());
        shelf.addView(importButton);
        final LinearLayout collectionControls = new LinearLayout(this);
        collectionControls.setOrientation(LinearLayout.HORIZONTAL);
        collectionQuery = new EditText(this);
        collectionQuery.setSingleLine(true);
        collectionQuery.setHint("Поиск по всей коллекции");
        collectionQuery.setFilters(new InputFilter[]{new InputFilter.LengthFilter(
                KnowledgeBookQuestionEvidence.MAX_QUESTION_CHARS)});
        collectionQuery.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        collectionControls.addView(collectionQuery, new LinearLayout.LayoutParams(0, -2, 1));
        collectionControls.addView(menuButton("Поиск…",
                anchor -> showSearchModes(anchor, true)));
        shelf.addView(collectionControls);
        status = label("Выберите книгу для чтения и поиска.", 14);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        shelf.addView(status);
        final ListView bookList = new ListView(this);
        bookAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                new ArrayList<>());
        bookList.setAdapter(bookAdapter);
        bookList.setOnItemClickListener((parent, view, position, id) -> open(books.get(position)));
        bookList.setOnItemLongClickListener((parent, view, position, id) -> {
            confirmRemove(books.get(position));
            return true;
        });
        shelf.addView(bookList, new LinearLayout.LayoutParams(-1, 0, 1));

        reader = column();
        reader.addView(button("Назад к книгам", this::showShelf));
        bookTitle = label("", 20);
        reader.addView(bookTitle);
        final LinearLayout readerControls = new LinearLayout(this);
        readerControls.setOrientation(LinearLayout.HORIZONTAL);
        resumeButton = button("Продолжить чтение", this::resumeReading);
        resumeButton.setEnabled(false);
        readerControls.addView(resumeButton, new LinearLayout.LayoutParams(0, -2, 1));
        readerControls.addView(menuButton("Навигация и инструменты…", this::showReaderTools),
                new LinearLayout.LayoutParams(0, -2, 1));
        reader.addView(readerControls);
        query = new EditText(this);
        query.setSingleLine(true);
        query.setHint("Слова или вопрос по этой книге");
        query.setFilters(new InputFilter[]{new InputFilter.LengthFilter(
                KnowledgeBookQuestionEvidence.MAX_QUESTION_CHARS)});
        query.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(final CharSequence s, final int start,
                                                    final int count, final int after) { }
            @Override public void onTextChanged(final CharSequence s, final int start,
                                                final int before, final int count) { }
            @Override public void afterTextChanged(final Editable changed) {
                if (questionMode && !activeEvidenceQuestion.contentEquals(changed)) {
                    invalidateQuestionEvidence();
                }
            }
        });
        final LinearLayout readerSearch = new LinearLayout(this);
        readerSearch.setOrientation(LinearLayout.HORIZONTAL);
        readerSearch.addView(query, new LinearLayout.LayoutParams(0, -2, 1));
        readerSearch.addView(menuButton("Поиск…", anchor -> showSearchModes(anchor, false)));
        reader.addView(readerSearch);
        evidenceWorksheetButton = button("Создать рабочий лист по вопросу (до 5 ссылок)",
                this::chooseQuestionWorksheetDestination);
        evidenceWorksheetButton.setEnabled(false);
        reader.addView(evidenceWorksheetButton);
        resultsStatus = label("", 13);
        resultsStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        reader.addView(resultsStatus);
        final LinearLayout pageControls = new LinearLayout(this);
        pageControls.setOrientation(LinearLayout.HORIZONTAL);
        previousPassages = button("← Предыдущие", () ->
                showCurrentPassagePage(passagePageIndex - 1));
        previousPassages.setEnabled(false);
        pageControls.addView(previousPassages, new LinearLayout.LayoutParams(0, -2, 1));
        nextPassages = button("Следующие →", () ->
                showCurrentPassagePage(passagePageIndex + 1));
        nextPassages.setEnabled(false);
        pageControls.addView(nextPassages, new LinearLayout.LayoutParams(0, -2, 1));
        reader.addView(pageControls);
        final ListView resultList = new ListView(this);
        resultAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                new ArrayList<>());
        resultList.setAdapter(resultAdapter);
        resultList.setOnItemClickListener((parent, view, position, id) -> {
            if (questionMode && selected != null && extracted != null
                    && position < questionPage.size()) {
                openPassageIndex(selected, extracted, questionPage.get(position).passageIndex);
            } else if (position < results.size()) {
                showPassage(selected, results.get(position));
            }
        });
        resultList.setOnItemLongClickListener((parent, view, position, id) -> {
            toggleBookmark(selected, results.get(position));
            return true;
        });
        reader.addView(resultList, new LinearLayout.LayoutParams(-1, 0, 1));
        reader.setVisibility(View.GONE);

        collectionResults = column();
        collectionResults.addView(button("Назад к библиотеке", this::showShelf));
        collectionResults.addView(label("Результаты по книгам", 20));
        collectionStatus = label("", 14);
        collectionStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        collectionResults.addView(collectionStatus);
        collectionTools = menuButton("Действия с результатами…", this::showCollectionTools);
        collectionTools.setEnabled(false);
        collectionResults.addView(collectionTools);
        final LinearLayout collectionPages = new LinearLayout(this);
        collectionPages.setOrientation(LinearLayout.HORIZONTAL);
        previousCollection = button("← Предыдущие", () ->
                showCollectionPage(activeCollectionQuery, collectionPageIndex - 1));
        previousCollection.setEnabled(false);
        collectionPages.addView(previousCollection, new LinearLayout.LayoutParams(0, -2, 1));
        nextCollection = button("Следующие →", () ->
                showCollectionPage(activeCollectionQuery, collectionPageIndex + 1));
        nextCollection.setEnabled(false);
        collectionPages.addView(nextCollection, new LinearLayout.LayoutParams(0, -2, 1));
        collectionResults.addView(collectionPages);
        final ListView collectionList = new ListView(this);
        collectionAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                new ArrayList<>());
        collectionList.setAdapter(collectionAdapter);
        collectionList.setOnItemClickListener((parent, view, position, id) -> {
            if (collectionQuestionMode && position < collectionQuestionHits.size()) {
                openCollectionQuestionHit(collectionQuestionHits.get(position));
            } else if (!collectionQuestionMode && position < collectionHits.size()) {
                openCollectionHit(collectionHits.get(position));
            }
        });
        collectionList.setOnItemLongClickListener((parent, view, position, id) -> {
            if (collectionQuestionMode && position < collectionQuestionHits.size()) {
                final KnowledgeBookLibraryQuestionEvidence.Hit hit = collectionQuestionHits.get(position);
                toggleCollectionBookmark(hit.book, hit.sha256, hit.passage, hit.passageIndex);
            } else if (!collectionQuestionMode && position < collectionHits.size()) {
                final KnowledgeBookLibrarySearch.Hit hit = collectionHits.get(position);
                toggleCollectionBookmark(hit.book, hit.sha256, hit.passage, hit.passageIndex);
            }
            return true;
        });
        collectionResults.addView(collectionList, new LinearLayout.LayoutParams(-1, 0, 1));
        collectionResults.setVisibility(View.GONE);

        outer.addView(shelf, new LinearLayout.LayoutParams(-1, 0, 1));
        outer.addView(reader, new LinearLayout.LayoutParams(-1, 0, 1));
        outer.addView(collectionResults, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(outer);
        if (!isAppAccessLocked()) {
            reload();
            openLinkedSource();
        }
    }

    @Override protected void onAppUnlocked() {
        reload();
        openLinkedSource();
    }

    private void openLinkedSource() {
        if (isAppAccessLocked() || pendingSourceLink == null || busy) return;
        final KnowledgeBookNoteLink.Reference link = pendingSourceLink;
        pendingSourceLink = null; // One-shot navigation, including rotation and authentication.
        for (final KnowledgeBookStore.Book book : books) {
            if (book.file.getName().startsWith(link.originalSha256 + ".")) {
                open(book, link);
                return;
            }
        }
        status.setText("Книга-источник ещё не импортирована. "
                + "Выберите оригинал через SAF, затем откройте ссылку снова.");
    }

    private void reload() {
        if (isAppAccessLocked()) return;
        books.clear();
        books.addAll(store.list());
        final List<String> titles = new ArrayList<>();
        for (final KnowledgeBookStore.Book book : books) titles.add(book.title + " (" + book.extension + ")");
        bookAdapter.clear();
        bookAdapter.addAll(titles);
        bookAdapter.notifyDataSetChanged();
        status.setText(books.isEmpty() ? "Книг пока нет." : "Книг: " + books.size()
                + ". Нажмите для изучения; удерживайте для удаления.");
    }

    private void chooseBook() {
        if (busy || isAppAccessLocked()) return;
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/epub+zip",
                "application/pdf",
                "application/xhtml+xml",
                "application/x-fictionbook+xml", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "text/plain", "text/markdown", "text/xml", "application/xml",
                "application/zip", "application/x-zip-compressed", "application/octet-stream"});
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, PICK_BOOK);
    }

    @Override
    protected void onActivityResult(final int requestCode, final int resultCode,
                                    @Nullable final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == CREATE_CITATION) {
            finishCitationExport(resultCode, data);
            return;
        }
        if (requestCode != PICK_BOOK || resultCode != Activity.RESULT_OK || data == null) return;
        final Uri uri = data.getData();
        if (busy || isAppAccessLocked() || uri == null || !"content".equals(uri.getScheme())) {
            status.setText("Импорт отклонён: требуется доступ и SAF-файл.");
            return;
        }
        String title = null;
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) title = cursor.getString(0);
        } catch (RuntimeException providerError) {
            status.setText("Не удалось прочитать имя выбранного файла.");
            return;
        }
        final String filename = title;
        try { KnowledgeBookStore.extension(filename); }
        catch (IOException unsupported) {
            status.setText("Поддерживаются PDF с текстом, EPUB, FB2, DOCX, XHTML, TXT и Markdown.");
            return;
        }
        execute("Проверяю книгу и копирую в приватный каталог…", () -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Cannot open selected book");
                return store.importBook(input, filename);
            }
        }, imported -> {
            reload();
            status.setText("Импортирована: " + imported.title);
            open(imported);
        });
    }

    private void open(final KnowledgeBookStore.Book book) {
        open(book, null);
    }

    private static final class OpenedBook {
        final KnowledgeBookText.Result text;
        final KnowledgeBookText.Passage linkedPassage;

        OpenedBook(final KnowledgeBookText.Result text,
                   final KnowledgeBookText.Passage linkedPassage) {
            this.text = text;
            this.linkedPassage = linkedPassage;
        }
    }

    private static final class PreparedBookNote {
        final String markdown;
        final String filename;

        PreparedBookNote(final String markdown, final String filename) {
            this.markdown = markdown;
            this.filename = filename;
        }
    }

    private void open(final KnowledgeBookStore.Book book,
                      @Nullable final KnowledgeBookNoteLink.Reference reference) {
        if (busy || isAppAccessLocked()) return;
        execute("Извлекаю текст без передачи в сеть…",
                () -> {
                    store.verify(book);
                    final KnowledgeBookText.Result text = KnowledgeBookReader.extract(
                            book.file, book.extension);
                    return new OpenedBook(text, reference == null ? null
                            : KnowledgeBookNoteLink.findVerifiedPassage(text, reference));
                }, opened -> displayOpenedBook(book, opened));
    }

    private void displayOpenedBook(final KnowledgeBookStore.Book book, final OpenedBook opened) {
        selected = book;
        extracted = opened.text;
        bookTitle.setText(book.title);
        query.setText("");
        updateReadingPosition(book, opened.text);
        reader.setVisibility(View.VISIBLE);
        shelf.setVisibility(View.GONE);
        back.setEnabled(true);
        final int index = opened.linkedPassage == null ? 0 : opened.text.passages.indexOf(opened.linkedPassage);
        showPassagesPage("", Math.max(0, index) / PASSAGE_PAGE_SIZE);
        if (opened.linkedPassage != null) showPassage(book, opened.linkedPassage);
    }

    private void showBookFormats() {
        new AlertDialog.Builder(this)
                .setTitle("Как DPKS хранит книги")
                .setMessage("Оригиналы книг хранятся в приватном каталоге приложения БЕЗ "
                        + "дополнительного шифрования и входят в полный пакет миграции "
                        + "в открытом виде. DPKS не отправляет книги в Интернет. "
                        + "TXT и Markdown должны быть в UTF-8. Поддерживается только текстовая "
                        + "часть EPUB, FB2 и DOCX, а также текстовый слой PDF до 300 страниц. "
                        + "Сканированные PDF, изображения, DRM и PDF с паролем не анализируются. "
                        + "Копирование в системный буфер обмена делает текст доступным другим "
                        + "приложениям. Markdown-цитаты через SAF тоже сохраняются открытыми. "
                        + "Нейросетевой анализ и API — отдельные будущие этапы.")
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void showShelfTools(final View anchor) {
        if (busy || !readerForeground || isAppAccessLocked()) return;
        final PopupMenu menu = readerMenu(anchor);
        addAction(menu, getString(R.string.knowledge_book_progress_overview),
                () -> showProgressPage(false, 0));
        addAction(menu, getString(R.string.knowledge_book_formats), this::showBookFormats);
        menu.show();
    }

    private String progressCheckpoint(final KnowledgeBookStore.Book book) {
        final String key = KnowledgeBookReadThrough.key(book.file.getName());
        if (key == null) return "invalid";
        try {
            return getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE).getString(key, null);
        } catch (ClassCastException malformed) {
            return "invalid";
        }
    }

    private void showProgressPage(final boolean markedOnly, final int page) {
        if (busy || !readerForeground || isAppAccessLocked()
                || shelf.getVisibility() != View.VISIBLE || page < 0) return;
        final int session = readerSession;
        final List<KnowledgeBookStore.Book> snapshot = new ArrayList<>(books);
        execute(getString(R.string.knowledge_book_progress_checking), () -> {
            final List<KnowledgeBookStore.Book> filtered = new ArrayList<>();
            final java.util.Map<String, String> markers = new java.util.HashMap<>();
            for (final KnowledgeBookStore.Book book : snapshot) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                final String marker = progressCheckpoint(book);
                if (!markedOnly || marker != null) {
                    filtered.add(book);
                    markers.put(book.file.getName(), marker);
                }
            }
            final int offset = KnowledgeBookProgressOverview.offset(page, filtered.size());
            final List<KnowledgeBookProgressOverview.Row> rows = new ArrayList<>();
            for (int i = offset; i < Math.min(offset + KnowledgeBookProgressOverview.PAGE_SIZE, filtered.size()); i++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                final KnowledgeBookStore.Book book = filtered.get(i);
                rows.add(KnowledgeBookProgressOverview.inspect(store, book, markers.get(book.file.getName())));
            }
            return new ProgressPage(rows, filtered.size(), snapshot.size(), offset);
        }, result -> {
            if (!readerForeground || session != readerSession || isAppAccessLocked()
                    || shelf.getVisibility() != View.VISIBLE) return;
            final String[] labels = new String[result.rows.size()];
            for (int i = 0; i < labels.length; i++) {
                final KnowledgeBookProgressOverview.Row row = result.rows.get(i);
                final String description;
                switch (row.state) {
                    case IN_PROGRESS:
                    case COMPLETE:
                        description = getString(row.state == KnowledgeBookProgressOverview.State.COMPLETE
                                ? R.string.knowledge_book_progress_complete : R.string.knowledge_book_progress_partial,
                                row.ordinal, row.total);
                        break;
                    case STALE: description = getString(R.string.knowledge_book_progress_stale); break;
                    case UNAVAILABLE: description = getString(R.string.knowledge_book_progress_unavailable); break;
                    default: description = getString(R.string.knowledge_book_progress_unmarked);
                }
                labels[i] = row.book.title + " · " + row.book.file.getName().substring(0, 12) + "…\n" + description;
            }
            final String heading = getString(R.string.knowledge_book_progress_page,
                    markedOnly ? getString(R.string.knowledge_book_progress_marked_filter)
                            : getString(R.string.knowledge_book_progress_all_filter),
                    result.rows.isEmpty() ? 0 : result.offset + 1,
                    result.offset + result.rows.size(), result.filtered, result.library);
            final LinearLayout contents = column();
            contents.setPadding(dp(16), dp(8), dp(16), dp(8));
            contents.addView(label(heading, 14));
            contents.addView(label(getString(R.string.knowledge_book_progress_explanation), 14));
            final ListView list = new ListView(this);
            list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
            contents.addView(list, new LinearLayout.LayoutParams(-1, dp(320)));
            final AlertDialog dialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_book_progress_overview).setView(contents)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(markedOnly ? R.string.knowledge_book_progress_all_filter
                            : R.string.knowledge_book_progress_marked_filter,
                            (d, w) -> showProgressPage(!markedOnly, 0))
                    .setPositiveButton(R.string.knowledge_book_progress_pages,
                            (d, w) -> showProgressPages(markedOnly, page, result.filtered, session))
                    .create();
            list.setOnItemClickListener((parent, view, position, id) -> {
                if (!readerForeground || session != readerSession || busy || isAppAccessLocked()
                        || position < 0 || position >= result.rows.size()) return;
                dialog.dismiss();
                chooseProgressBook(result.rows.get(position), session);
            });
            showLibraryQuestionDialog(dialog);
        });
    }

    private static final class ProgressPage {
        final List<KnowledgeBookProgressOverview.Row> rows;
        final int filtered, library, offset;
        ProgressPage(final List<KnowledgeBookProgressOverview.Row> rows, final int filtered,
                final int library, final int offset) {
            this.rows = rows; this.filtered = filtered; this.library = library; this.offset = offset;
        }
    }

    private void showProgressPages(final boolean markedOnly, final int page, final int total,
            final int session) {
        if (!readerForeground || session != readerSession || busy || isAppAccessLocked()) return;
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_book_progress_pages)
                .setNegativeButton(android.R.string.cancel, null);
        if (page > 0) dialog.setNeutralButton(R.string.knowledge_book_read_previous,
                (d, w) -> showProgressPage(markedOnly, page - 1));
        if ((long) (page + 1) * KnowledgeBookProgressOverview.PAGE_SIZE < total)
            dialog.setPositiveButton(R.string.knowledge_book_read_next,
                    (d, w) -> showProgressPage(markedOnly, page + 1));
        showLibraryQuestionDialog(dialog.create());
    }

    private void chooseProgressBook(final KnowledgeBookProgressOverview.Row row, final int session) {
        if (!readerForeground || session != readerSession || busy || isAppAccessLocked()) return;
        if (row.state != KnowledgeBookProgressOverview.State.IN_PROGRESS) {
            open(row.book);
            return;
        }
        showLibraryQuestionDialog(new AlertDialog.Builder(this)
                .setTitle(row.book.title)
                .setItems(new String[]{getString(R.string.knowledge_book_progress_open),
                        getString(R.string.knowledge_book_progress_continue)}, (d, which) -> {
                    if (!readerForeground || session != readerSession || busy || isAppAccessLocked()) return;
                    if (which == 0) open(row.book);
                    else openAfterCheckpoint(row.book, row.checkpoint);
                }).setNegativeButton(android.R.string.cancel, null).create());
    }

    private void openAfterCheckpoint(final KnowledgeBookStore.Book book, final String checkpoint) {
        if (busy || !readerForeground || isAppAccessLocked()) return;
        final int session = readerSession;
        execute(getString(R.string.knowledge_book_progress_checking), () -> {
            store.verify(book);
            final KnowledgeBookText.Result text = KnowledgeBookReader.extract(book.file, book.extension);
            final int next = KnowledgeBookProgressOverview.nextIndex(book.file.getName(), text, checkpoint);
            store.verify(book);
            if (!checkpoint.equals(progressCheckpoint(book)))
                throw new IOException("Reading checkpoint changed");
            return new OpenedBook(text, text.passages.get(next));
        }, opened -> {
            if (!readerForeground || session != readerSession || isAppAccessLocked()
                    || !checkpoint.equals(progressCheckpoint(book))) return;
            displayOpenedBook(book, opened);
        });
    }

    private void showSearchModes(final View anchor, final boolean wholeCollection) {
        if (busy || isAppAccessLocked()) return;
        final PopupMenu menu = readerMenu(anchor);
        addAction(menu, wholeCollection ? "Буквальный поиск по коллекции" : "Буквальный поиск по книге",
                wholeCollection ? this::searchCollection : this::search);
        addAction(menu, "Подобрать фрагменты по вопросу (без ИИ)",
                wholeCollection ? this::searchCollectionQuestion : this::searchQuestionEvidence);
        menu.show();
    }

    private void showReaderTools(final View anchor) {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final PopupMenu menu = readerMenu(anchor);
        addAction(menu, "Разделы книги · перейти", this::showSections);
        if (!extracted.toc.isEmpty()) {
            addAction(menu, "Оглавление EPUB · перейти", this::showEpubToc);
        }
        if (!extracted.publisherPages.isEmpty()) {
            addAction(menu, "Метки страниц EPUB · перейти", this::showEpubPages);
        }
        addAction(menu, "Закладки этой книги", this::showBookmarks);
        addAction(menu, getString(R.string.knowledge_book_recall_title), this::startBookRecall);
        addAction(menu, "Прогресс чтения…", this::showReadThroughActions);
        final String checkpoint = progressCheckpoint(selected);
        final KnowledgeBookReadThrough.Checked marked = savedReadThrough(selected, extracted);
        if (checkpoint != null && marked != null && marked.ordinal < marked.total) {
            final KnowledgeBookStore.Book book = selected;
            addAction(menu, getString(R.string.knowledge_book_progress_continue),
                    () -> openAfterCheckpoint(book, checkpoint));
        }
        addAction(menu, "Статус чтения и навигации", this::showReaderStatus);
        addAction(menu, "Библиографическая карточка", this::showBibliography);
        addAction(menu, "Заметки и аннотации по этой книге", this::showRelatedNotes);
        addAction(menu, "Создать шаблон конспекта по разделам", this::showStudyOutline);
        menu.show();
    }

    private void showReaderStatus() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        String message = readingPosition + "\n\n" + readThroughPosition;
        if ("epub".equals(selected.extension)) {
            message += "\n\n" + epubTocCoverageLabel(extracted)
                    + "\n" + epubPageCoverageLabel(extracted);
        }
        activeReaderStatus = new AlertDialog.Builder(this).setTitle("Статус чтения и навигации")
                .setMessage(message).setPositiveButton(android.R.string.ok, null).create();
        activeReaderStatus.setOnDismissListener(dialog -> activeReaderStatus = null);
        activeReaderStatus.show();
    }

    private PopupMenu readerMenu(final View anchor) {
        if (activeReaderMenu != null) activeReaderMenu.dismiss();
        final PopupMenu menu = new PopupMenu(this, anchor);
        activeReaderMenu = menu;
        menu.setOnDismissListener(dismissed -> {
            if (activeReaderMenu == dismissed) activeReaderMenu = null;
        });
        return menu;
    }

    private void dismissReaderChrome() {
        if (activeReaderMenu != null) activeReaderMenu.dismiss();
        if (activeReaderStatus != null) activeReaderStatus.dismiss();
        if (activeQuoteDialog != null) activeQuoteDialog.dismiss();
        if (activeQuoteActions != null) activeQuoteActions.dismiss();
    }

    private void addAction(final PopupMenu menu, final String title, final Runnable action) {
        menu.getMenu().add(title).setOnMenuItemClickListener(item -> {
            if (!busy && !isAppAccessLocked()) action.run();
            return true;
        });
    }

    private Button menuButton(final String title, final View.OnClickListener action) {
        final Button result = new Button(this);
        result.setText(title);
        result.setMinHeight(dp(48));
        result.setOnClickListener(action);
        return result;
    }

    private void search() {
        if (extracted == null || selected == null || busy || isAppAccessLocked()) return;
        final String input = query.getText().toString().trim();
        if (input.length() > 200) {
            resultsStatus.setText("Поисковая фраза не должна превышать 200 символов.");
        } else {
            showPassagesPage(input, 0);
        }
    }

    private void searchQuestionEvidence() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final String question = query.getText().toString();
        final KnowledgeBookStore.Book book = selected;
        final KnowledgeBookText.Result text = extracted;
        execute("Проверяю оригинал и ищу буквальные основания без ИИ…", () -> {
            store.verify(book);
            return KnowledgeBookQuestionEvidence.find(text, question);
        }, evidence -> {
            if (selected == null || !selected.file.getName().equals(book.file.getName())
                    || !question.contentEquals(query.getText())) return;
            questionEvidence = evidence;
            activeEvidenceQuestion = question;
            questionMode = true;
            showQuestionEvidencePage(0);
        });
    }

    private void showCurrentPassagePage(final int pageIndex) {
        if (questionMode) showQuestionEvidencePage(pageIndex);
        else showPassagesPage(activePassageQuery, pageIndex);
    }

    private void showQuestionEvidencePage(final int pageIndex) {
        if (busy || isAppAccessLocked() || selected == null || questionEvidence == null
                || pageIndex < 0) return;
        final List<KnowledgeBookQuestionEvidence.Hit> page = questionEvidence.page(pageIndex);
        if (pageIndex > 0 && page.isEmpty()) return;
        questionMode = true;
        questionPage = page;
        evidenceWorksheetButton.setEnabled(!page.isEmpty());
        passagePageIndex = pageIndex;
        final int total = questionEvidence.hits.size();
        final long first = (long) pageIndex * KnowledgeBookQuestionEvidence.PAGE_SIZE;
        final long last = first + KnowledgeBookQuestionEvidence.PAGE_SIZE;
        previousPassages.setEnabled(pageIndex > 0);
        nextPassages.setEnabled(last < total);
        results.clear();
        final List<String> rows = new ArrayList<>();
        for (final KnowledgeBookQuestionEvidence.Hit hit : page) {
            final KnowledgeBookText.Passage part = hit.passage;
            results.add(part);
            rows.add("Совпало " + hit.matchedTerms + " из " + questionEvidence.questionTerms
                    + " значимых слов · найдено: " + questionEvidence.matchedWords(hit)
                    + (hit.matchedTerms == questionEvidence.questionTerms ? ""
                    : " · нет в этом фрагменте: " + questionEvidence.missingWords(hit))
                    + "\n" + part.section + " · " + part.unit + " "
                    + part.number + "\n" + KnowledgeBookSearchSnippet.previewForWords(
                            part.text, questionEvidence.terms, 240));
        }
        resultAdapter.clear();
        resultAdapter.addAll(rows);
        resultAdapter.notifyDataSetChanged();
        resultsStatus.setText("Подбор буквальных фрагментов по вопросу (не ответ ИИ): "
                + total + " из " + questionEvidence.scannedPassages + " фрагментов совпали. "
                + "Показаны " + (total == 0 ? 0 : first + 1) + "–"
                + Math.min(last, total) + " из " + total
                + ". Порядок: число разных совпавших слов, затем исходный порядок. "
                + "Нажмите фрагмент для повторной проверки оригинала.");
    }

    private void invalidateQuestionEvidence() {
        // An edited prompt must never leave an old result or export action looking current.
        questionMode = false;
        questionEvidence = null;
        questionPage = Collections.emptyList();
        activeEvidenceQuestion = "";
        results.clear();
        resultAdapter.clear();
        previousPassages.setEnabled(false);
        nextPassages.setEnabled(false);
        evidenceWorksheetButton.setEnabled(false);
        resultsStatus.setText("Вопрос изменён. Повторите подбор фрагментов по новому вопросу.");
    }

    private void chooseQuestionWorksheetDestination() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null
                || !questionMode || questionPage.isEmpty()
                || !activeEvidenceQuestion.contentEquals(query.getText())) return;
        final KnowledgeBookStore.Book book = selected;
        final String question = activeEvidenceQuestion;
        final int pageIndex = passagePageIndex;
        final List<KnowledgeBookQuestionEvidence.Hit> page = questionPage;
        final CharSequence[] labels = new CharSequence[page.size()];
        final boolean[] checked = new boolean[page.size()];
        for (int i = 0; i < page.size(); i++) {
            final KnowledgeBookQuestionEvidence.Hit hit = page.get(i);
            labels[i] = "№ " + ((long) pageIndex * KnowledgeBookQuestionEvidence.PAGE_SIZE
                    + i + 1) + " · " + hit.matchedTerms + "/" + questionEvidence.questionTerms
                    + " слов · " + hit.passage.section + "\n"
                    + KnowledgeBookSearchSnippet.previewForWords(
                            hit.passage.text, questionEvidence.terms, 90);
            // Preserve the original top-five defaults, but allow replacing any item.
            checked[i] = i < KnowledgeBookQuestionWorksheet.MAX_SOURCES;
        }
        new AlertDialog.Builder(this).setTitle("Выберите от 1 до 5 фрагментов")
                .setMessage("Отмечены первые пять по рейтингу. Можно убрать их и выбрать "
                        + "другие из текущих 40 результатов. Это не проверка истинности.")
                .setMultiChoiceItems(labels, checked, (dialog, index, isChecked) -> {
                    checked[index] = isChecked;
                    int count = 0;
                    for (final boolean selectedItem : checked) if (selectedItem) count++;
                    if (count > KnowledgeBookQuestionWorksheet.MAX_SOURCES) {
                        checked[index] = false;
                        ((AlertDialog) dialog).getListView().setItemChecked(index, false);
                        visibleResultStatus("Выберите не более пяти фрагментов.");
                    }
                })
                .setPositiveButton("Далее", (dialog, which) -> {
                    final List<Integer> positions = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) {
                        if (checked[i]) positions.add(i);
                    }
                    if (positions.isEmpty()) {
                        visibleResultStatus("Для рабочего листа нужен хотя бы один фрагмент.");
                        return;
                    }
                    if (busy || isAppAccessLocked() || !questionMode || selected == null
                            || !selected.file.getName().equals(book.file.getName())
                            || !question.equals(activeEvidenceQuestion)
                            || !question.contentEquals(query.getText())
                            || pageIndex != passagePageIndex || page != questionPage) return;
                    chooseQuestionWorksheetStorage(book, question, pageIndex, positions);
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseQuestionWorksheetStorage(final KnowledgeBookStore.Book book,
                                                final String question, final int pageIndex,
                                                final List<Integer> positions) {
        if (isAppAccessLocked() || !questionMode || !question.equals(activeEvidenceQuestion)
                || !question.contentEquals(query.getText())) return;
        if (!KnowledgeNotesMode.isPrivate(this)) {
            createQuestionWorksheet(book, question, pageIndex, positions, false);
            return;
        }
        new AlertDialog.Builder(this).setTitle("Куда сохранить рабочий лист?")
                .setMessage("Вопрос и " + positions.size() + " выбранных фрагментов. "
                        + "Это черновик без ответа ИИ и без записи в журнал решений.")
                .setItems(new String[]{"В зашифрованные заметки DPKS",
                        "Открытый .md через SAF"}, (dialog, choice) ->
                        createQuestionWorksheet(book, question, pageIndex, positions,
                                choice == 0))
                .show();
    }

    private void createQuestionWorksheet(final KnowledgeBookStore.Book book,
                                         final String question, final int pageIndex,
                                         final List<Integer> selectedPositions,
                                         final boolean privateDestination) {
        if (busy || isAppAccessLocked() || !questionMode
                || !question.equals(activeEvidenceQuestion)
                || !question.contentEquals(query.getText())
                || pageIndex != passagePageIndex || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        final List<Integer> chosen = Collections.unmodifiableList(
                new ArrayList<>(selectedPositions));
        execute("Проверяю оригинал и ссылки для рабочего листа…", () -> {
            store.verify(book);
            // Re-extract and re-rank at export time: do not trust a previously cached result.
            final KnowledgeBookText.Result checked = KnowledgeBookReader.extract(
                    book.file, book.extension);
            return KnowledgeBookQuestionWorksheet.markdown(book.title,
                    book.file.getName().substring(0, 64), checked, question,
                    pageIndex, chosen);
        }, markdown -> {
            if (isAppAccessLocked() || !questionMode
                    || !question.equals(activeEvidenceQuestion)
                    || !question.contentEquals(query.getText()) || selected == null
                    || !selected.file.getName().equals(book.file.getName())) return;
            byte[] bytes = null;
            String token = null;
            try {
                final String sha256 = book.file.getName().substring(0, 64);
                final String name = KnowledgeBookQuestionWorksheet.suggestedName(
                        sha256, question, pageIndex, chosen);
                bytes = markdown.getBytes(StandardCharsets.UTF_8);
                if (privateDestination) {
                    if (!KnowledgeNotesMode.isPrivate(this)) return;
                    token = KnowledgeBookQuoteTransfer.stage(name, bytes);
                    final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                    intent.putExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN, token);
                    startActivity(intent);
                    visibleResultStatus("Откройте зашифрованный блокнот и подтвердите лист.");
                } else {
                    clearPendingCitation();
                    pendingCitation = bytes;
                    bytes = null; // Export dialog owns and clears the pending bytes.
                    pendingCitationName = name;
                    pendingCitationSources = Collections.singletonList(book);
                    showPendingMarkdownExportDialog();
                }
            } catch (IOException | RuntimeException failed) {
                if (token != null) KnowledgeBookQuoteTransfer.cancel(token);
                if (!privateDestination) clearPendingCitation();
                visibleResultStatus("Не удалось создать рабочий лист по вопросу.");
            } finally {
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
        });
    }

    private void showPassagesPage(final String phrase, final int pageIndex) {
        if (extracted == null || selected == null || busy || isAppAccessLocked()
                || pageIndex < 0) return;
        questionMode = false;
        questionEvidence = null;
        questionPage = Collections.emptyList();
        activeEvidenceQuestion = "";
        evidenceWorksheetButton.setEnabled(false);
        final List<KnowledgeBookText.Passage> page;
        final int total;
        if (phrase.isEmpty()) {
            total = extracted.passages.size();
            final long first = (long) pageIndex * PASSAGE_PAGE_SIZE;
            if (first >= total) return;
            page = extracted.passages.subList((int) first,
                    Math.min((int) first + PASSAGE_PAGE_SIZE, total));
        } else {
            final KnowledgeBookText.Result.SearchSummary found =
                    extracted.searchPage(phrase, pageIndex, PASSAGE_PAGE_SIZE);
            total = found.totalMatches;
            if (pageIndex > 0 && found.hits.isEmpty()) return;
            page = found.hits;
        }
        activePassageQuery = phrase;
        passagePageIndex = pageIndex;
        previousPassages.setEnabled(pageIndex > 0);
        final long last = (long) (pageIndex + 1) * PASSAGE_PAGE_SIZE;
        nextPassages.setEnabled(last < total);
        final long firstShown = total == 0 ? 0 : (long) pageIndex * PASSAGE_PAGE_SIZE + 1;
        populate(page, (phrase.isEmpty() ? "Чтение книги" : "Буквальный поиск: «" + phrase + "»")
                + " · фрагменты " + firstShown + "–" + Math.min(last, total) + " из " + total
                + ". " + (phrase.isEmpty() ? "Поиск найдёт фразу во всей книге."
                : "Результаты — точные фрагменты книги, не ответы ИИ."));
    }

    /** Parser-derived section navigation, not an externally verified table of contents. */
    private void showSections() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final KnowledgeBookText.Result text = extracted;
        execute("Проверяю оригинал перед переходом по разделам…", () -> {
            store.verify(book);
            return KnowledgeBookSections.from(text);
        }, sections -> showSectionsPage(book, text, sections, 0));
    }

    /** Publisher links are not silently presented as fully readable when some targets failed. */
    private static String epubTocCoverageLabel(final KnowledgeBookText.Result text) {
        if (text.tocDeclaredEntries == 0) {
            return "Издательское оглавление EPUB отсутствует или не удалось разобрать. "
                    + "Доступны извлечённые разделы книги.";
        }
        final int confirmed = text.toc.size();
        return "Оглавление EPUB: проверяемых переходов " + confirmed + " из "
                + text.tocDeclaredEntries + ". "
                + (confirmed < text.tocDeclaredEntries
                ? "Недоступные, неоднозначные или пустые цели скрыты."
                : "Все заявленные пункты сопоставлены с извлечённым текстом.");
    }

    private static String epubPageCoverageLabel(final KnowledgeBookText.Result text) {
        if (text.pageDeclaredEntries == 0) {
            return "Издательские метки страниц EPUB отсутствуют или недоступны. "
                    + "Номера печатных страниц не определяются автоматически.";
        }
        return "Издательские метки страниц EPUB: проверяемых "
                + text.publisherPages.size() + " из " + text.pageDeclaredEntries
                + ". Это заявленные EPUB границы, не подтверждённые страницы "
                + "печатного издания и не процент прочтения.";
    }

    /** Publisher-declared EPUB hierarchy; each item already resolves to an extracted passage. */
    private void showEpubToc() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null
                || extracted.toc.isEmpty()) return;
        final KnowledgeBookStore.Book book = selected;
        final KnowledgeBookText.Result text = extracted;
        execute("Проверяю оригинал перед переходом по оглавлению…", () -> {
            store.verify(book);
            return text.toc;
        }, entries -> showEpubTocPage(book, text, entries, 0));
    }

    private void showEpubTocPage(final KnowledgeBookStore.Book book,
                                 final KnowledgeBookText.Result text,
                                 final List<KnowledgeBookText.NavigationEntry> entries,
                                 final int pageIndex) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())
                || pageIndex < 0 || entries.isEmpty()) return;
        final int pages = (entries.size() - 1) / PASSAGE_PAGE_SIZE + 1;
        if (pageIndex >= pages) return;
        final int start = pageIndex * PASSAGE_PAGE_SIZE;
        final int end = Math.min(start + PASSAGE_PAGE_SIZE, entries.size());
        final String[] labels = new String[end - start];
        for (int i = start; i < end; i++) {
            final KnowledgeBookText.NavigationEntry entry = entries.get(i);
            final StringBuilder label = new StringBuilder();
            for (int depth = 0; depth < entry.level; depth++) label.append("  · ");
            label.append(entry.title).append(" · фрагмент ")
                    .append(entry.firstPassageIndex + 1);
            labels[i - start] = label.toString();
        }
        resultsStatus.setText(epubTocCoverageLabel(text)
                + " Номера страниц не подтверждаются.");
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Оглавление EPUB · " + (pageIndex + 1) + "/" + pages)
                .setItems(labels, (ignored, index) -> openPassageIndex(book, text,
                        entries.get(start + index).firstPassageIndex))
                .setNegativeButton("Закрыть", null);
        if (pageIndex > 0) dialog.setNeutralButton("Назад", (ignored, which) ->
                showEpubTocPage(book, text, entries, pageIndex - 1));
        if (pageIndex + 1 < pages) dialog.setPositiveButton("Далее", (ignored, which) ->
                showEpubTocPage(book, text, entries, pageIndex + 1));
        dialog.show();
    }

    /** Only page-list targets resolved to actual text are reachable; no inferred pagination. */
    private void showEpubPages() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null
                || extracted.publisherPages.isEmpty()) return;
        final KnowledgeBookStore.Book book = selected;
        final KnowledgeBookText.Result text = extracted;
        execute("Проверяю оригинал перед переходом к метке страницы…", () -> {
            store.verify(book);
            return text.publisherPages;
        }, pages -> showEpubPagesPage(book, text, pages, 0));
    }

    private void showEpubPagesPage(final KnowledgeBookStore.Book book,
                                   final KnowledgeBookText.Result text,
                                   final List<KnowledgeBookText.PageEntry> entries,
                                   final int pageIndex) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())
                || pageIndex < 0 || entries.isEmpty()) return;
        final int pageCount = (entries.size() - 1) / PASSAGE_PAGE_SIZE + 1;
        if (pageIndex >= pageCount) return;
        final int start = pageIndex * PASSAGE_PAGE_SIZE;
        final int end = Math.min(start + PASSAGE_PAGE_SIZE, entries.size());
        final String[] labels = new String[end - start];
        for (int i = start; i < end; i++) {
            final KnowledgeBookText.PageEntry entry = entries.get(i);
            labels[i - start] = "Метка «" + entry.label + "» · фрагмент "
                    + (entry.firstPassageIndex + 1);
        }
        resultsStatus.setText(epubPageCoverageLabel(text));
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Метки страниц EPUB · " + (pageIndex + 1) + "/" + pageCount)
                .setItems(labels, (ignored, index) -> openPassageIndex(book, text,
                        entries.get(start + index).firstPassageIndex))
                .setNegativeButton("Закрыть", null);
        if (pageIndex > 0) dialog.setNeutralButton("Назад", (ignored, which) ->
                showEpubPagesPage(book, text, entries, pageIndex - 1));
        if (pageIndex + 1 < pageCount) dialog.setPositiveButton("Далее", (ignored, which) ->
                showEpubPagesPage(book, text, entries, pageIndex + 1));
        dialog.show();
    }

    /** Manual outline with independently resolvable first-passage links, not an AI summary. */
    private void showStudyOutline() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final KnowledgeBookText.Result text = extracted;
        execute("Проверяю книгу для шаблона конспекта…", () -> {
            store.verify(book);
            return KnowledgeBookSections.from(text);
        }, sections -> showOutlinePart(book, text, sections, 0));
    }

    private void showOutlinePart(final KnowledgeBookStore.Book book,
                                 final KnowledgeBookText.Result text,
                                 final List<KnowledgeBookSections.Section> sections,
                                 final int pageIndex) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        final List<KnowledgeBookSections.Section> page =
                KnowledgeBookSections.page(sections, pageIndex);
        if (page.isEmpty()) return;
        final List<String> options = new ArrayList<>();
        options.add("Создать шаблон для этой части (" + page.size() + " разделов)");
        if (pageIndex > 0) options.add("← Предыдущая часть");
        if (pageIndex + 1 < KnowledgeBookSections.pageCount(sections)) {
            options.add("Следующая часть →");
        }
        new AlertDialog.Builder(this)
                .setTitle("Конспект · часть " + (pageIndex + 1) + "/"
                        + KnowledgeBookSections.pageCount(sections))
                .setMessage("Разделы от «" + page.get(0).title + "» до «"
                        + page.get(page.size() - 1).title + "». "
                        + "Создаётся пустой конспект без придуманных выводов. "
                        + "Каждый раздел получает ссылку на первый исходный фрагмент. "
                        + "Большие книги разбиваются на части до 40 разделов.")
                .setItems(options.toArray(new String[0]), (dialog, choice) -> {
                    if (choice == 0) chooseOutlineDestination(book, text, pageIndex);
                    else if (pageIndex > 0 && choice == 1) {
                        showOutlinePart(book, text, sections, pageIndex - 1);
                    } else {
                        showOutlinePart(book, text, sections, pageIndex + 1);
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void chooseOutlineDestination(final KnowledgeBookStore.Book book,
                                          final KnowledgeBookText.Result text,
                                          final int pageIndex) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        if (!KnowledgeNotesMode.isPrivate(this)) {
            prepareOutlineExport(book, text, pageIndex);
            return;
        }
        new AlertDialog.Builder(this).setTitle("Куда сохранить черновик конспекта?")
                .setItems(new String[]{"В зашифрованные заметки DPKS",
                        "Открытый .md через SAF"}, (dialog, choice) -> {
                    if (choice == 0) sendOutlineToPrivate(book, text, pageIndex);
                    else prepareOutlineExport(book, text, pageIndex);
                }).show();
    }

    private void sendOutlineToPrivate(final KnowledgeBookStore.Book book,
                                      final KnowledgeBookText.Result text,
                                      final int pageIndex) {
        if (busy || isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
        execute("Проверяю источник и ссылки разделов…", () -> {
            store.verify(book);
            return KnowledgeBookStudyOutline.markdown(book.title,
                    book.file.getName().substring(0, 64), text, pageIndex);
        }, markdown -> {
            if (isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
            byte[] bytes = null;
            String token = null;
            try {
                final String sha256 = book.file.getName().substring(0, 64);
                bytes = markdown.getBytes(StandardCharsets.UTF_8);
                token = KnowledgeBookQuoteTransfer.stage(
                        KnowledgeBookStudyOutline.suggestedName(sha256, pageIndex), bytes);
                final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                intent.putExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN, token);
                startActivity(intent);
                visibleResultStatus("Откройте зашифрованный блокнот и подтвердите конспект.");
            } catch (IOException | RuntimeException failed) {
                if (token != null) KnowledgeBookQuoteTransfer.cancel(token);
                visibleResultStatus("Не удалось передать конспект в приватный блокнот.");
            } finally {
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
        });
    }

    private void prepareOutlineExport(final KnowledgeBookStore.Book book,
                                      final KnowledgeBookText.Result text,
                                      final int pageIndex) {
        if (busy || isAppAccessLocked()) return;
        clearPendingCitation();
        try {
            final String sha256 = book.file.getName().substring(0, 64);
            pendingCitation = KnowledgeBookStudyOutline.markdown(
                    book.title, sha256, text, pageIndex).getBytes(StandardCharsets.UTF_8);
            pendingCitationName = KnowledgeBookStudyOutline.suggestedName(sha256, pageIndex);
            pendingCitationSources = Collections.singletonList(book);
            showPendingMarkdownExportDialog();
        } catch (IOException | RuntimeException invalid) {
            clearPendingCitation();
            visibleResultStatus("Не удалось создать шаблон конспекта по разделам.");
        }
    }

    private void showSectionsPage(final KnowledgeBookStore.Book book,
                                  final KnowledgeBookText.Result text,
                                  final List<KnowledgeBookSections.Section> sections,
                                  final int pageIndex) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        final List<KnowledgeBookSections.Section> page = KnowledgeBookSections.page(sections, pageIndex);
        if (page.isEmpty()) return;
        final String[] labels = new String[page.size()];
        for (int i = 0; i < page.size(); i++) {
            final KnowledgeBookSections.Section section = page.get(i);
            labels[i] = (section.firstPassageIndex + 1) + ". " + section.title
                    + " · фрагментов: " + section.passageCount;
        }
        final int pages = KnowledgeBookSections.pageCount(sections);
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Разделы · " + (pageIndex + 1) + "/" + pages)
                .setItems(labels, (ignored, index) ->
                        openSection(book, text, page.get(index)))
                .setNegativeButton("Закрыть", null);
        if (pageIndex > 0) {
            dialog.setNeutralButton("Назад", (ignored, which) ->
                    showSectionsPage(book, text, sections, pageIndex - 1));
        }
        if (pageIndex + 1 < pages) {
            dialog.setPositiveButton("Далее", (ignored, which) ->
                    showSectionsPage(book, text, sections, pageIndex + 1));
        }
        dialog.show();
    }

    private void openSection(final KnowledgeBookStore.Book book,
                             final KnowledgeBookText.Result text,
                             final KnowledgeBookSections.Section section) {
        openPassageIndex(book, text, section.firstPassageIndex);
    }

    private void openPassageIndex(final KnowledgeBookStore.Book book,
                                  final KnowledgeBookText.Result text, final int passageIndex) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())
                || passageIndex < 0 || passageIndex >= text.passages.size()) return;
        final KnowledgeBookNoteLink.Reference reference;
        try {
            reference = KnowledgeBookNoteLink.parse(KnowledgeBookNoteLink.create(
                    book.file.getName().substring(0, 64),
                    text.passages.get(passageIndex), passageIndex));
            if (reference == null) throw new IOException("Cannot resolve section reference");
        } catch (IOException | RuntimeException invalid) {
            resultsStatus.setText("Не удалось определить первый фрагмент раздела.");
            return;
        }
        execute("Сверяю книгу и фрагмент раздела…", () -> {
            store.verify(book);
            final KnowledgeBookText.Result checked = KnowledgeBookReader.extract(
                    book.file, book.extension);
            return new OpenedBook(checked,
                    KnowledgeBookNoteLink.findVerifiedPassage(checked, reference));
        }, opened -> {
            extracted = opened.text;
            showPassage(book, opened.linkedPassage);
        });
    }

    private void showBibliography() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final int passageCount = extracted.passages.size();
        execute("Проверяю оригинал и метаданные без сети…", () -> {
            store.verify(book);
            return KnowledgeBookMetadata.read(book.file, book.extension);
        }, metadata -> {
            final StringBuilder card = new StringBuilder();
            card.append("Имя импортированного файла: ").append(book.title)
                    .append("\nФормат: ").append(book.extension.toUpperCase(Locale.ROOT))
                    .append("\nРазмер оригинала: ").append(book.file.length()).append(" байт")
                    .append("\nИзвлечено текстовых фрагментов: ").append(passageCount)
                    .append("\nSHA-256 оригинала: ")
                    .append(book.file.getName(), 0, 64).append("\n\n")
                    .append("Поля, заявленные самим файлом:\n");
            if (!metadata.hasFields()) card.append("Не указаны или пока не извлекаются для формата.");
            appendBibliographicField(card, "Название", metadata.title);
            appendBibliographicField(card, "Автор(ы)", metadata.authors);
            appendBibliographicField(card, "Язык", metadata.language);
            appendBibliographicField(card, "Издатель", metadata.publisher);
            appendBibliographicField(card, "Дата", metadata.date);
            appendBibliographicField(card, "ISBN (контрольная цифра проверена)", metadata.isbn);
            card.append("\n\nМетаданные могут быть ошибочными или подделанными. "
                    + "DPKS не проверяет их по внешнему каталогу и не принимает как "
                    + "подтверждённые факты. Оригинал остаётся локальным.");
            new AlertDialog.Builder(this).setTitle("Сведения о книге")
                    .setMessage(card.toString())
                    .setPositiveButton(android.R.string.ok, null).show();
        });
    }

    private static void appendBibliographicField(final StringBuilder card,
                                                 final String label, final String value) {
        if (value != null) card.append(label).append(": ").append(value).append('\n');
    }

    /** Only the source digest crosses to the encrypted notebook, never its plaintext. */
    private void showRelatedNotes() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final String sha = book.file.getName().substring(0, 64);
        if (KnowledgeNotesMode.isPrivate(this)) {
            execute("Проверяю книгу перед открытием зашифрованного блокнота…", () -> {
                store.verify(book);
                return true;
            }, checked -> {
                if (isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
                final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                intent.putExtra(KnowledgeBookBacklinks.EXTRA_BOOK_SHA, sha);
                startActivity(intent);
            });
        } else {
            final File notebook = AppSettings.get(this).getNotebookDirectory();
            execute("Проверяю Markdown-ссылки в общей папке без создания индекса…", () -> {
                store.verify(book);
                return KnowledgeBookBacklinks.sharedNotebook(notebook, sha);
            }, summary -> showSharedRelatedPage(book, notebook, sha, summary, 0));
        }
    }

    private void showSharedRelatedPage(final KnowledgeBookStore.Book book,
                                       final File notebook, final String sha,
                                       final KnowledgeBookBacklinks.Summary matches,
                                       final int pageIndex) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        final int pages = KnowledgeBookBacklinks.pageCount(matches);
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Связанные заметки · " + matches.names.size())
                .setNegativeButton("Закрыть", null);
        if (pages == 0) {
            dialog.setMessage("В общей папке проверено Markdown/TXT-файлов: "
                    + matches.scannedNotes + ". Ссылок на эту книгу не найдено. "
                    + "Экспортированные через SAF файлы вне общей папки не сканируются.");
        } else {
            final List<String> names = KnowledgeBookBacklinks.page(matches, pageIndex);
            dialog.setTitle("Связанные заметки · " + matches.names.size() + " · "
                    + (pageIndex + 1) + "/" + pages)
                    .setItems(names.toArray(new String[0]), (ignored, index) ->
                            openSharedRelatedNote(book, notebook, sha, names.get(index)));
            if (pageIndex > 0) dialog.setNeutralButton("Назад", (ignored, which) ->
                    showSharedRelatedPage(book, notebook, sha, matches, pageIndex - 1));
            if (pageIndex + 1 < pages) dialog.setPositiveButton("Далее", (ignored, which) ->
                    showSharedRelatedPage(book, notebook, sha, matches, pageIndex + 1));
        }
        dialog.show();
    }

    private void openSharedRelatedNote(final KnowledgeBookStore.Book book,
                                       final File notebook, final String sha,
                                       final String relativeName) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        execute("Повторно проверяю книгу и Markdown-ссылку…", () -> {
            store.verify(book);
            return KnowledgeBookBacklinks.verifiedSharedNote(notebook, relativeName, sha);
        }, file -> KnowledgeDocumentActivity.open(this, file));
    }

    @Nullable
    private KnowledgeBookText.Passage savedReadingPassage(final KnowledgeBookStore.Book book,
                                                          final KnowledgeBookText.Result text) {
        final String key = KnowledgeBookReadingPosition.key(book.file.getName());
        if (key == null || text == null) return null;
        final String uri;
        try {
            uri = getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE)
                    .getString(key, null);
        } catch (ClassCastException obsoleteOrDamaged) {
            // Older snapshots may have stored an index; never guess which passage it was.
            return null;
        }
        final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(uri);
        if (reference == null || !KnowledgeBookReadingPosition.matchesSource(
                book.file.getName(), reference.originalSha256)) return null;
        try {
            // Verify the complete passage fingerprint, not its position in a parser revision.
            return KnowledgeBookNoteLink.findVerifiedPassage(text, reference);
        } catch (IOException stale) {
            return null;
        }
    }

    private void updateReadingPosition(final KnowledgeBookStore.Book book,
                                       final KnowledgeBookText.Result text) {
        final KnowledgeBookText.Passage passage = savedReadingPassage(book, text);
        resumeButton.setEnabled(passage != null);
        if (passage == null) {
            readingPosition = "Место чтения ещё не сохранено. Откройте фрагмент.";
        } else {
            readingPosition = "Последний открытый фрагмент: " + passage.section
                    + " · " + passage.unit + " " + passage.number
                    + ". Это не отметка об освоении или прочтении всей книги.";
        }
        final KnowledgeBookReadThrough.Checked marked = savedReadThrough(book, text);
        if (marked == null) {
            readThroughPosition = "Действительной ручной отметки прочтения пока нет.";
        } else {
            readThroughPosition = "Отмечено прочитанным вручную до фрагмента "
                    + marked.ordinal + " из " + marked.total + ": "
                    + marked.passage.section + ". Это счёт извлечённых фрагментов, "
                    + "не страниц и не освоенных знаний.";
        }
    }

    @Nullable
    private KnowledgeBookReadThrough.Checked savedReadThrough(
            final KnowledgeBookStore.Book book, final KnowledgeBookText.Result text) {
        final String key = KnowledgeBookReadThrough.key(book.file.getName());
        if (key == null || text == null) return null;
        try {
            final String stored = getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE)
                    .getString(key, null);
            return KnowledgeBookReadThrough.resolve(book.file.getName(), text, stored);
        } catch (IOException | ClassCastException invalid) {
            return null;
        }
    }

    private void showReadThroughActions() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final KnowledgeBookText.Result text = extracted;
        new AlertDialog.Builder(this).setTitle("Ручная отметка чтения")
                .setMessage("Только вы решаете, какой текст прочитан. Это не время чтения, "
                        + "не издательские страницы и не подтверждение знаний.")
                .setItems(new String[]{"Отметить до последнего открытого фрагмента",
                        "Сбросить ручную отметку"}, (dialog, choice) -> {
                    if (choice == 0) {
                        final KnowledgeBookText.Passage opened = savedReadingPassage(book, text);
                        if (opened == null) {
                            visibleResultStatus("Откройте проверяемый фрагмент книги, "
                                    + "затем отдельно подтвердите его прочтение.");
                        } else confirmMarkReadThrough(book, text, opened);
                    } else confirmClearReadThrough(book, text);
                }).setNegativeButton("Закрыть", null).show();
    }

    private void confirmMarkReadThrough(final KnowledgeBookStore.Book book,
                                        final KnowledgeBookText.Result text,
                                        final KnowledgeBookText.Passage passage) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        final int ordinal = text.passages.indexOf(passage) + 1;
        if (ordinal <= 0) return;
        new AlertDialog.Builder(this).setTitle("Отметить прочитанным?")
                .setMessage("Отметить вручную фрагменты 1–" + ordinal + " из "
                        + text.passages.size() + " извлечённых фрагментов? "
                        + "Это заменит прежнюю отметку и не изменит исходную книгу, "
                        + "заметки или журнал решений.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Отметить", (dialog, which) -> {
                    if (isAppAccessLocked()) return;
                    execute("Сверяю оригинал перед ручной отметкой…", () -> {
                        store.verify(book);
                        final String uri = KnowledgeBookReadThrough.checkpoint(
                                book.file.getName(), text, passage);
                        final KnowledgeBookReadThrough.Checked checked =
                                KnowledgeBookReadThrough.resolve(book.file.getName(), text, uri);
                        if (checked == null || checked.passage != passage) {
                            throw new IOException("Неоднозначный или устаревший фрагмент");
                        }
                        return uri;
                    }, uri -> {
                        if (isAppAccessLocked() || selected == null
                                || !selected.file.getName().equals(book.file.getName())) return;
                        final String key = KnowledgeBookReadThrough.key(book.file.getName());
                        if (key == null) return;
                        getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE)
                                .edit().putString(key, uri).apply();
                        updateReadingPosition(book, text);
                        visibleResultStatus("Ручная отметка прочтения сохранена.");
                    });
                }).show();
    }

    private void confirmClearReadThrough(final KnowledgeBookStore.Book book,
                                         final KnowledgeBookText.Result text) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        new AlertDialog.Builder(this).setTitle("Сбросить отметку чтения?")
                .setMessage("Удалится только ручная отметка этой книги. "
                        + "Последний открытый фрагмент, закладки и заметки сохранятся.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сбросить", (dialog, which) -> {
                    if (isAppAccessLocked() || selected == null
                            || !selected.file.getName().equals(book.file.getName())) return;
                    final String key = KnowledgeBookReadThrough.key(book.file.getName());
                    if (key == null) return;
                    getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE)
                            .edit().remove(key).apply();
                    updateReadingPosition(book, text);
                    visibleResultStatus("Ручная отметка удалена.");
                }).show();
    }

    private void resumeReading() {
        if (busy || selected == null || extracted == null || isAppAccessLocked()) return;
        final KnowledgeBookText.Passage passage = savedReadingPassage(selected, extracted);
        if (passage == null) {
            updateReadingPosition(selected, extracted);
            return;
        }
        showPassage(selected, passage);
    }

    /** Stored bookmarks are opaque, app-private references and are validated on each display. */
    private Set<String> savedBookmarks(final KnowledgeBookStore.Book book) throws IOException {
        final String key = KnowledgeBookBookmarks.key(book.file.getName());
        if (key == null) throw new IOException("Invalid book identity");
        try {
            final Set<String> stored = getSharedPreferences(KnowledgeBookBookmarks.PREFERENCES,
                    MODE_PRIVATE).getStringSet(key, null);
            return stored == null ? new HashSet<>() : new HashSet<>(stored);
        } catch (ClassCastException malformed) {
            throw new IOException("Invalid saved bookmarks", malformed);
        }
    }

    private void toggleBookmark(final KnowledgeBookStore.Book book,
                                final KnowledgeBookText.Passage passage) {
        if (busy || isAppAccessLocked() || selected == null || extracted == null
                || book == null || !selected.file.getName().equals(book.file.getName())
                || !extracted.passages.contains(passage)) return;
        final KnowledgeBookText.Result text = extracted;
        final int index = text.passages.indexOf(passage);
        execute("Проверяю книгу перед изменением закладки…", () -> {
            store.verify(book);
            return KnowledgeBookBookmarks.toggle(book.file.getName(), text,
                    savedBookmarks(book), index);
        }, changed -> {
            if (isAppAccessLocked() || selected == null
                    || !selected.file.getName().equals(book.file.getName())) return;
            final String key = KnowledgeBookBookmarks.key(book.file.getName());
            if (key == null) return;
            getSharedPreferences(KnowledgeBookBookmarks.PREFERENCES, MODE_PRIVATE)
                    .edit().putStringSet(key, new HashSet<>(changed.references)).apply();
            resultsStatus.setText((changed.removed ? "Закладка удалена." : "Закладка добавлена.")
                    + " Откройте «Закладки этой книги» для перехода к сохранённым местам.");
        });
    }

    /** Manual bookmark from either cross-book result view; never trust a cached search hit. */
    private void toggleCollectionBookmark(final KnowledgeBookStore.Book book,
                                          final String originalSha256,
                                          final KnowledgeBookText.Passage passage,
                                          final int passageIndex) {
        if (busy || isAppAccessLocked() || book == null
                || collectionResults.getVisibility() != View.VISIBLE) return;
        execute("Повторно проверяю книгу и место закладки…", () -> {
            store.verify(book);
            final KnowledgeBookText.Result checked = KnowledgeBookReader.extract(
                    book.file, book.extension);
            final String expected = KnowledgeBookNoteLink.create(
                    originalSha256, passage, passageIndex);
            return KnowledgeBookBookmarks.toggleVerified(book.file.getName(), checked,
                    savedBookmarks(book), expected);
        }, changed -> {
            if (isAppAccessLocked() || collectionResults.getVisibility() != View.VISIBLE) return;
            final String key = KnowledgeBookBookmarks.key(book.file.getName());
            if (key == null) return;
            getSharedPreferences(KnowledgeBookBookmarks.PREFERENCES, MODE_PRIVATE)
                    .edit().putStringSet(key, new HashSet<>(changed.references)).apply();
            collectionStatus.setText((changed.removed ? "Закладка удалена" : "Закладка добавлена")
                    + " · " + book.title + ". Откройте книгу и её «Закладки» для перехода.");
        });
    }

    /** A disposable recall session uses user-selected, verified source fragments. */
    private void startBookRecall() {
        if (busy || !readerForeground || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final int session = readerSession;
        final boolean ranked = questionMode || !activePassageQuery.isEmpty();
        final int sourceLabel = questionMode ? R.string.knowledge_book_recall_question_results
                : ranked ? R.string.knowledge_book_recall_search_results : R.string.knowledge_book_recall_page;
        showLibraryQuestionDialog(new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_book_recall_title)
                .setItems(new String[]{getString(R.string.knowledge_book_recall_bookmarks),
                        getString(sourceLabel)}, (d, w) -> {
                    if (recallCurrent(book, session)) startBookRecall(w == 1);
                }).setNegativeButton(android.R.string.cancel, null).create());
    }

    private void startBookRecall(final boolean fromPage) {
        if (busy || !readerForeground || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final int session = readerSession;
        final KnowledgeBookText.Result shown = extracted;
        final int page = passagePageIndex;
        final int start = page * PASSAGE_PAGE_SIZE;
        final boolean rankedQuestion = questionMode;
        final String phrase = rankedQuestion ? activeEvidenceQuestion : activePassageQuery;
        final boolean ranked = rankedQuestion || !phrase.isEmpty();
        final List<KnowledgeBookText.Passage> visible = new ArrayList<>(results);
        execute(getString(R.string.knowledge_book_recall_checking), () -> {
            store.verify(book);
            final KnowledgeBookText.Result fresh = KnowledgeBookReader.extract(book.file, book.extension);
            final List<KnowledgeBookRecall.Card> cards;
            if (fromPage && ranked) {
                cards = KnowledgeBookRecall.searchCandidates(book.file.getName(), shown, fresh,
                        visible, phrase, page, rankedQuestion);
            } else if (fromPage) {
                cards = KnowledgeBookRecall.pageCandidates(book.file.getName(), shown, fresh,
                        start, PASSAGE_PAGE_SIZE);
            } else {
                final KnowledgeBookBookmarks.Checked checked =
                        KnowledgeBookBookmarks.resolve(book.file.getName(), fresh, savedBookmarks(book));
                cards = KnowledgeBookRecall.candidates(book.file.getName(), fresh, checked);
            }
            store.verify(book);
            return cards;
        }, candidates -> {
            if (!recallCurrent(book, session) || (fromPage && !recallPageCurrent(
                    shown, page, rankedQuestion, phrase, visible))) return;
            if (candidates.isEmpty()) {
                visibleResultStatus(getString(fromPage && ranked ? R.string.knowledge_book_recall_results_empty
                        : fromPage ? R.string.knowledge_book_recall_page_empty : R.string.knowledge_book_recall_empty));
                return;
            }
            final String[] labels = new String[candidates.size()];
            final boolean[] chosen = new boolean[candidates.size()];
            for (int i = 0; i < labels.length; i++) {
                final KnowledgeBookRecall.Card card = candidates.get(i);
                labels[i] = card.section + " · " + card.unit + " " + card.number
                        + " · #" + (card.index + 1);
            }
            showLibraryQuestionDialog(new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_book_recall_select)
                    .setMultiChoiceItems(labels, chosen, (d, w, checked) -> chosen[w] = checked)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.knowledge_book_recall_start, (d, w) -> {
                        if (!recallCurrent(book, session) || (fromPage && !recallPageCurrent(
                                shown, page, rankedQuestion, phrase, visible))) return;
                        final List<Integer> positions = new ArrayList<>();
                        for (int i = 0; i < chosen.length; i++) if (chosen[i]) positions.add(i);
                        try {
                            final KnowledgeBookRecall run = KnowledgeBookRecall.start(candidates, positions,
                                    fromPage && rankedQuestion ? phrase : "");
                            showRecallPrompt(book, session, run);
                        } catch (IOException invalid) {
                            visibleResultStatus(getString(R.string.knowledge_book_recall_select));
                        }
                    }).create());
        });
    }

    private boolean recallPageCurrent(final KnowledgeBookText.Result shown, final int page,
            final boolean rankedQuestion, final String phrase, final List<KnowledgeBookText.Passage> visible) {
        return extracted == shown && page == passagePageIndex && rankedQuestion == questionMode
                && phrase.equals(rankedQuestion ? activeEvidenceQuestion : activePassageQuery)
                && (!rankedQuestion || phrase.contentEquals(query.getText())) && visible.equals(results);
    }

    private boolean recallCurrent(final KnowledgeBookStore.Book book, final int session) {
        return !busy && readerForeground && session == readerSession && !isAppAccessLocked()
                && selected != null && selected.file.getName().equals(book.file.getName())
                && reader.getVisibility() == View.VISIBLE;
    }

    private void showRecallPrompt(final KnowledgeBookStore.Book book, final int session,
            final KnowledgeBookRecall run) {
        if (!recallCurrent(book, session)) return;
        if (run.finished()) {
            final AlertDialog.Builder summary = new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_book_recall_summary)
                    .setMessage(getString(R.string.knowledge_book_recall_counts,
                            run.recalled(), run.reviewAgain(), run.skipped(), run.total()))
                    .setPositiveButton(android.R.string.ok, null);
            if (run.canRetry()) summary.setNeutralButton(R.string.knowledge_book_recall_retry,
                    (d, w) -> {
                        if (recallCurrent(book, session)) showRecallPrompt(book, session, run.retry());
                    });
            showLibraryQuestionDialog(summary.create());
            return;
        }
        final KnowledgeBookRecall.Card card = run.current();
        final String prompt = getString(R.string.knowledge_book_recall_prompt,
                run.completed() + 1, run.total(), card.section, card.unit, card.number, card.index + 1);
        showLibraryQuestionDialog(new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_book_recall_title)
                .setMessage(run.question().isEmpty() ? prompt : prompt + "\n\n"
                        + getString(R.string.knowledge_book_recall_question_prompt, run.question()))
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.knowledge_book_recall_skip, (d, w) -> {
                    if (recallCurrent(book, session)) showRecallPrompt(book, session,
                            run.skip());
                })
                .setPositiveButton(R.string.knowledge_book_recall_reveal, (d, w) ->
                        revealRecallSource(book, session, run)).create());
    }

    private void revealRecallSource(final KnowledgeBookStore.Book book, final int session,
            final KnowledgeBookRecall run) {
        if (!recallCurrent(book, session) || run.finished()) return;
        execute(getString(R.string.knowledge_book_recall_checking), () -> {
            store.verify(book);
            final KnowledgeBookText.Result fresh = KnowledgeBookReader.extract(book.file, book.extension);
            final KnowledgeBookRecall.Card card = run.current();
            if (card.requiresBookmark) {
                final KnowledgeBookBookmarks.Checked checked = KnowledgeBookBookmarks.resolve(
                        book.file.getName(), fresh, savedBookmarks(book));
                if (!checked.passageIndices.contains(card.index))
                    throw new IOException("Recall bookmark no longer available");
            }
            final KnowledgeBookText.Passage quote = card.resolve(book.file.getName(), fresh);
            store.verify(book);
            return quote.text;
        }, quote -> {
            if (!recallCurrent(book, session)) return;
            showLibraryQuestionDialog(new AlertDialog.Builder(this)
                    .setTitle(R.string.knowledge_book_recall_source)
                    .setMessage(quote + "\n\n" + getString(R.string.knowledge_book_recall_self_assess))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(R.string.knowledge_book_recall_again, (d, w) -> {
                        if (recallCurrent(book, session)) showRecallPrompt(book, session,
                                run.assess(false));
                    })
                    .setPositiveButton(R.string.knowledge_book_recall_ok, (d, w) -> {
                        if (recallCurrent(book, session)) showRecallPrompt(book, session,
                                run.assess(true));
                    }).create());
        });
    }

    private void showBookmarks() {
        if (busy || isAppAccessLocked() || selected == null || extracted == null) return;
        final KnowledgeBookStore.Book book = selected;
        final KnowledgeBookText.Result text = extracted;
        execute("Проверяю оригинал и отпечатки закладок…", () -> {
            store.verify(book);
            return KnowledgeBookBookmarks.resolve(book.file.getName(), text, savedBookmarks(book));
        }, checked -> {
            final List<KnowledgeBookText.Passage> passages = checked.passages;
            final String[] labels = new String[passages.size()];
            for (int i = 0; i < passages.size(); i++) {
                final KnowledgeBookText.Passage passage = passages.get(i);
                labels[i] = passage.section + " · " + passage.unit + " " + passage.number
                        + " · позиция " + (checked.passageIndices.get(i) + 1);
            }
            final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                    .setTitle("Закладки · " + passages.size())
                    .setNegativeButton(android.R.string.cancel, null);
            if (labels.length > 0) dialog.setItems(labels,
                    (ignored, index) -> showPassage(book, passages.get(index),
                            checked.passageIndices.get(index)));
            else dialog.setMessage("Закладок с проверяемыми фрагментами пока нет. "
                    + "Удерживайте нужный фрагмент в списке результатов книги.");
            if (checked.staleCount > 0) {
                resultsStatus.setText("Недоступных или устаревших закладок: "
                        + checked.staleCount + ". Они не показаны как проверенные.");
                dialog.setNeutralButton("Очистить устаревшие…", (ignored, which) ->
                        confirmCleanStaleBookmarks(book, checked));
            }
            dialog.show();
        });
    }

    private void confirmCleanStaleBookmarks(final KnowledgeBookStore.Book book,
                                            final KnowledgeBookBookmarks.Checked checked) {
        if (busy || isAppAccessLocked() || selected == null
                || !selected.file.getName().equals(book.file.getName())) return;
        new AlertDialog.Builder(this).setTitle("Удалить недоступные закладки?")
                .setMessage("Будут сохранены только " + checked.validReferences.size()
                        + " закладок, совпадающих с проверенными фрагментами этой книги. "
                        + "Оригинал книги и заметки не изменятся.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Удалить недоступные", (dialog, which) -> {
                    if (isAppAccessLocked()) return;
                    final String key = KnowledgeBookBookmarks.key(book.file.getName());
                    if (key == null) return;
                    getSharedPreferences(KnowledgeBookBookmarks.PREFERENCES, MODE_PRIVATE)
                            .edit().putStringSet(key, new HashSet<>(checked.validReferences)).apply();
                    resultsStatus.setText("Недоступные закладки удалены по вашему подтверждению.");
                }).show();
    }

    private void rememberOpenedPassage(final KnowledgeBookStore.Book book,
                                       final KnowledgeBookText.Passage passage) {
        if (selected == null || extracted == null || isAppAccessLocked()
                || !selected.file.getName().equals(book.file.getName())) return;
        final String key = KnowledgeBookReadingPosition.key(book.file.getName());
        final int index = extracted.passages.indexOf(passage);
        if (index < 0 || key == null) return;
        final String reference;
        try {
            reference = KnowledgeBookNoteLink.create(book.file.getName().substring(0, 64),
                    passage, index);
        } catch (IOException invalid) {
            return;
        }
        getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE)
                .edit().putString(key, reference).apply();
        updateReadingPosition(book, extracted);
    }

    private void searchCollection() {
        if (busy || isAppAccessLocked()) return;
        final String phrase = collectionQuery.getText().toString();
        if (books.isEmpty()) {
            status.setText("Сначала импортируйте хотя бы одну книгу.");
            return;
        }
        showCollectionPage(phrase, 0);
    }

    private void searchCollectionQuestion() {
        if (busy || isAppAccessLocked()) return;
        if (books.isEmpty()) {
            status.setText("Сначала импортируйте хотя бы одну книгу.");
            return;
        }
        final String question = collectionQuery.getText().toString();
        final List<KnowledgeBookStore.Book> sources = new ArrayList<>(books);
        execute("Проверяю книги и подбираю по одному буквальному основанию…",
                () -> KnowledgeBookLibraryQuestionEvidence.find(store, sources, question),
                summary -> {
                    if (isAppAccessLocked()
                            || !question.contentEquals(collectionQuery.getText())) return;
                    collectionQuestionMode = true;
                    activeLibraryEvidenceQuestion = question;
                    activeCollectionQuery = "";
                    collectionPageIndex = 0;
                    previousCollection.setEnabled(false);
                    nextCollection.setEnabled(false);
                    collectionHits.clear();
                    collectionBookCounts.clear();
                    collectionQuestionHits.clear();
                    collectionQuestionHits.addAll(summary.hits);
                    refreshCollectionTools();
                    final List<String> rows = new ArrayList<>();
                    for (final KnowledgeBookLibraryQuestionEvidence.Hit hit : summary.hits) {
                        rows.add(hit.book.title + " · " + hit.sha256.substring(0, 12)
                                + "… · " + hit.matchingPassagesInBook + " совпадений в книге"
                                + "\nСовпало " + hit.matchedTerms + "/" + hit.questionTerms
                                + " слов: " + hit.matchedWords
                                + (hit.matchedTerms == hit.questionTerms ? ""
                                : " · не найдены: " + hit.missingWords)
                                + "\n" + hit.passage.section + " · " + hit.passage.unit + " "
                                + hit.passage.number + "\n"
                                + KnowledgeBookSearchSnippet.previewForWords(
                                        hit.passage.text, java.util.Arrays.asList(
                                                hit.matchedWords.split(", ")), 180));
                    }
                    collectionAdapter.clear();
                    collectionAdapter.addAll(rows);
                    collectionAdapter.notifyDataSetChanged();
                    collectionStatus.setText("Проверено книг: " + summary.scannedBooks
                            + ", с буквальными совпадениями: " + summary.matchingBooks
                            + ", всего совпавших фрагментов: " + summary.totalMatchingPassages
                            + ". Показан только лучший фрагмент из каждой книги (не все). "
                            + "Рейтинг: число разных совпавших слов. Нет ИИ-ответа. "
                            + "Нажмите источник для повторной проверки оригинала. "
                            + "Удерживайте результат, чтобы добавить или удалить закладку.");
                    selected = null;
                    extracted = null;
                    reader.setVisibility(View.GONE);
                    shelf.setVisibility(View.GONE);
                    collectionResults.setVisibility(View.VISIBLE);
                    back.setEnabled(true);
                });
    }

    private void showCollectionPage(final String phrase, final int pageIndex) {
        if (busy || isAppAccessLocked() || pageIndex < 0) return;
        final List<KnowledgeBookStore.Book> sources = new ArrayList<>(books);
        execute("Проверяю оригиналы и ищу точные фрагменты…",
                () -> KnowledgeBookLibrarySearch.searchPage(store, sources, phrase,
                        pageIndex, COLLECTION_PAGE_SIZE), summary -> {
                    if (pageIndex > 0 && summary.hits.isEmpty()) return;
                    collectionQuestionMode = false;
                    collectionQuestionHits.clear();
                    activeLibraryEvidenceQuestion = "";
                    activeCollectionQuery = phrase;
                    collectionPageIndex = pageIndex;
                    previousCollection.setEnabled(pageIndex > 0);
                    final long last = ((long) pageIndex + 1) * COLLECTION_PAGE_SIZE;
                    nextCollection.setEnabled(last < summary.totalMatchingPassages);
                    collectionHits.clear();
                    collectionHits.addAll(summary.hits);
                    collectionBookCounts.clear();
                    collectionBookCounts.addAll(summary.bookCounts);
                    refreshCollectionTools();
                    final List<String> rows = new ArrayList<>();
                    for (final KnowledgeBookLibrarySearch.Hit hit : summary.hits) {
                        final KnowledgeBookText.Passage passage = hit.passage;
                        rows.add(hit.book.title + " · " + hit.sha256.substring(0, 12) + "…\n"
                                + passage.section + " · " + passage.unit + " " + passage.number + "\n"
                                + KnowledgeBookSearchSnippet.preview(passage.text, phrase, 180));
                    }
                    collectionAdapter.clear();
                    collectionAdapter.addAll(rows);
                    collectionAdapter.notifyDataSetChanged();
                    collectionStatus.setText("Проверено книг: " + summary.scannedBooks
                            + ", с совпадениями: " + summary.matchingBooks
                            + ", найдено абзацев: " + summary.totalMatchingPassages
                            + ". Показаны " + (summary.totalMatchingPassages == 0 ? 0
                            : (long) pageIndex * COLLECTION_PAGE_SIZE + 1)
                            + "–" + Math.min(last, summary.totalMatchingPassages)
                            + "; остальные доступны постранично."
                            + " Локальный буквальный поиск, не ответы ИИ. "
                            + "Удерживайте результат, чтобы добавить или удалить закладку.");
                    selected = null;
                    extracted = null;
                    reader.setVisibility(View.GONE);
                    shelf.setVisibility(View.GONE);
                    collectionResults.setVisibility(View.VISIBLE);
                    back.setEnabled(true);
                });
    }

    private void openCollectionHit(final KnowledgeBookLibrarySearch.Hit hit) {
        if (busy || isAppAccessLocked()) return;
        execute("Повторно проверяю источник выбранной цитаты…", () -> {
            store.verify(hit.book);
            final KnowledgeBookText.Result checked = KnowledgeBookReader.extract(
                    hit.book.file, hit.book.extension);
            final KnowledgeBookNoteLink.Reference reference = KnowledgeBookNoteLink.parse(
                    KnowledgeBookNoteLink.create(hit.sha256, hit.passage, hit.passageIndex));
            return KnowledgeBookNoteLink.findVerifiedPassage(checked, reference);
        }, checked -> showPassage(hit.book, checked, hit.passageIndex));
    }

    private void openCollectionQuestionHit(final KnowledgeBookLibraryQuestionEvidence.Hit hit) {
        if (busy || isAppAccessLocked() || !collectionQuestionMode) return;
        execute("Повторно сверяю книгу и точный фрагмент вопроса…", () -> {
            store.verify(hit.book);
            final KnowledgeBookText.Result checked = KnowledgeBookReader.extract(
                    hit.book.file, hit.book.extension);
            if (hit.passageIndex < 0 || hit.passageIndex >= checked.passages.size()) {
                throw new IOException("Question source position has changed");
            }
            final KnowledgeBookText.Passage current = checked.passages.get(hit.passageIndex);
            if (!KnowledgeBookNoteLink.create(hit.sha256, current).equals(
                    KnowledgeBookNoteLink.create(hit.sha256, hit.passage))) {
                throw new IOException("Question source citation has changed");
            }
            return current;
        }, checked -> {
            if (collectionQuestionMode && !isAppAccessLocked()) {
                showPassage(hit.book, checked, hit.passageIndex);
            }
        });
    }

    private void chooseLibraryQuestionWorksheet() {
        if (busy || isAppAccessLocked() || !collectionQuestionMode
                || collectionQuestionHits.size() < KnowledgeBookLibraryQuestionWorksheet.MIN_BOOKS
                || !activeLibraryEvidenceQuestion.contentEquals(collectionQuery.getText())) return;
        final String question = activeLibraryEvidenceQuestion;
        final List<KnowledgeBookLibraryQuestionEvidence.Hit> hits =
                new ArrayList<>(collectionQuestionHits);
        final String[] labels = new String[hits.size()];
        final boolean[] checked = new boolean[hits.size()];
        for (int i = 0; i < hits.size(); i++) {
            final KnowledgeBookLibraryQuestionEvidence.Hit hit = hits.get(i);
            labels[i] = hit.book.title + " · " + hit.sha256.substring(0, 12) + "… · "
                    + hit.matchedTerms + "/" + hit.questionTerms
                    + " слов · " + hit.matchingPassagesInBook + " фрагментов";
            checked[i] = i < KnowledgeBookLibraryQuestionWorksheet.MAX_BOOKS;
        }
        final AlertDialog choices = new AlertDialog.Builder(this)
                .setTitle("Выберите 2–5 книг для анализа")
                .setMessage("Отмечены первые пять по рейтингу. Можно снять отметки и "
                        + "выбрать другие книги; каждая даёт только один буквальный фрагмент.")
                .setMultiChoiceItems(labels, checked, (dialog, index, isChecked) -> {
                    checked[index] = isChecked;
                    int count = 0;
                    for (final boolean item : checked) if (item) count++;
                    if (count > KnowledgeBookLibraryQuestionWorksheet.MAX_BOOKS) {
                        checked[index] = false;
                        ((AlertDialog) dialog).getListView().setItemChecked(index, false);
                        visibleResultStatus("Выберите не более пяти книг.");
                    }
                })
                .setPositiveButton("Далее", (dialog, which) -> {
                    final List<String> chosenNames = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) {
                        if (checked[i]) chosenNames.add(hits.get(i).book.file.getName());
                    }
                    if (chosenNames.size() < KnowledgeBookLibraryQuestionWorksheet.MIN_BOOKS) {
                        visibleResultStatus("Для исследования нужны хотя бы две книги.");
                        return;
                    }
                    if (busy || isAppAccessLocked() || !collectionQuestionMode
                            || !question.equals(activeLibraryEvidenceQuestion)
                            || !question.contentEquals(collectionQuery.getText())) return;
                    loadLibraryQuestionAlternatives(question, chosenNames);
                })
                .setNegativeButton(android.R.string.cancel, null).create();
        showLibraryQuestionDialog(choices);
    }

    private void loadLibraryQuestionAlternatives(final String question,
                                                 final List<String> chosenNames) {
        if (busy || isAppAccessLocked() || !collectionQuestionMode
                || !question.equals(activeLibraryEvidenceQuestion)
                || !question.contentEquals(collectionQuery.getText())) return;
        final List<KnowledgeBookStore.Book> sources = new ArrayList<>(books);
        final List<String> names = new ArrayList<>(chosenNames);
        execute("Проверяю книги и подбираю до пяти выдержек на выбор…", () ->
                KnowledgeBookLibraryQuestionWorksheet.alternatives(store, sources,
                        question, names), options -> {
            if (isAppAccessLocked() || !collectionQuestionMode
                    || !question.equals(activeLibraryEvidenceQuestion)
                    || !question.contentEquals(collectionQuery.getText())) return;
            showLibraryQuestionAlternative(question, options, 0, new ArrayList<>());
        });
    }

    /** One choice per book; cancellation abandons the whole unsaved worksheet. */
    private void showLibraryQuestionAlternative(final String question,
            final List<KnowledgeBookLibraryQuestionWorksheet.BookOptions> options,
            final int position,
            final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> chosen) {
        if (busy || isAppAccessLocked() || !collectionQuestionMode
                || !question.equals(activeLibraryEvidenceQuestion)
                || !question.contentEquals(collectionQuery.getText())) return;
        if (position >= options.size()) {
            chooseLibraryQuestionWorksheetStorage(question, chosen);
            return;
        }
        final KnowledgeBookLibraryQuestionWorksheet.BookOptions book = options.get(position);
        final KnowledgeBookLibraryQuestionWorksheet.SelectionGuide guide;
        try {
            guide = KnowledgeBookLibraryQuestionWorksheet.selectionGuide(options,
                    position, chosen);
        } catch (IOException invalid) {
            visibleResultStatus("Выбор источника устарел. Повторите подбор по вопросу.");
            return;
        }
        final int[] rank = {0};
        final AlertDialog choices = new AlertDialog.Builder(this)
                .setTitle("Выдержка " + (position + 1) + "/" + options.size()
                        + ": " + book.title + " · " + book.bookName.substring(0, 12) + "…")
                .setMessage("Выберите один буквальный фрагмент. По умолчанию — лучший "
                        + "по числу слов вопроса; остальные — варианты из этой книги. "
                        + "Все исходники будут повторно проверены перед сохранением.\n\n"
                        + guide.status)
                .setSingleChoiceItems(guide.labels.toArray(new String[0]), 0,
                        (dialog, which) -> rank[0] = which)
                .setPositiveButton(position + 1 == options.size() ? "Сохранить…" : "Следующая",
                        (dialog, which) -> {
                    final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> next =
                            new ArrayList<>(chosen);
                    next.add(new KnowledgeBookLibraryQuestionWorksheet.PassageChoice(
                            book.bookName, rank[0]));
                    showLibraryQuestionAlternative(question, options, position + 1, next);
                })
                .setNegativeButton(android.R.string.cancel, null).create();
        showLibraryQuestionDialog(choices);
    }

    /** Remove source previews if the screen closes or is backgrounded. */
    private void showLibraryQuestionDialog(final AlertDialog dialog) {
        if (activeLibraryQuestionDialog != null) activeLibraryQuestionDialog.dismiss();
        activeLibraryQuestionDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (activeLibraryQuestionDialog == dialog) activeLibraryQuestionDialog = null;
        });
        dialog.show();
    }

    private void dismissLibraryQuestionDialog() {
        if (activeLibraryQuestionDialog != null) activeLibraryQuestionDialog.dismiss();
        activeLibraryQuestionDialog = null;
    }

    private void chooseLibraryQuestionWorksheetStorage(final String question,
            final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> chosen) {
        if (busy || isAppAccessLocked() || !collectionQuestionMode
                || !question.equals(activeLibraryEvidenceQuestion)) return;
        if (!KnowledgeNotesMode.isPrivate(this)) {
            createLibraryQuestionWorksheet(question, chosen, false);
            return;
        }
        final AlertDialog destination = new AlertDialog.Builder(this)
                .setTitle("Куда сохранить исследовательский лист?")
                .setMessage("Исходный вопрос, " + chosen.size() + " проверяемых цитат "
                        + "и пустые поля для ручного анализа. Открытый SAF-файл не шифруется.")
                .setItems(new String[]{"В зашифрованные заметки DPKS",
                        "Открытый .md через SAF"}, (dialog, choice) ->
                        createLibraryQuestionWorksheet(question, chosen, choice == 0))
                .create();
        showLibraryQuestionDialog(destination);
    }

    private void createLibraryQuestionWorksheet(final String question,
            final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> chosen,
                                                final boolean privateDestination) {
        if (busy || isAppAccessLocked() || !collectionQuestionMode
                || !question.equals(activeLibraryEvidenceQuestion)
                || !question.contentEquals(collectionQuery.getText())) return;
        final List<KnowledgeBookStore.Book> sources = new ArrayList<>(books);
        final List<KnowledgeBookLibraryQuestionWorksheet.PassageChoice> selectedChoices =
                Collections.unmodifiableList(new ArrayList<>(chosen));
        execute("Повторно проверяю книги для исследовательского листа…", () ->
                KnowledgeBookLibraryQuestionWorksheet.markdownWithChoices(store, sources,
                        question, selectedChoices), markdown -> {
            if (isAppAccessLocked() || !collectionQuestionMode
                    || !question.equals(activeLibraryEvidenceQuestion)
                    || !question.contentEquals(collectionQuery.getText())) return;
            byte[] bytes = null;
            String token = null;
            try {
                final String name = KnowledgeBookLibraryQuestionWorksheet.suggestedNameWithChoices(
                        question, selectedChoices);
                bytes = markdown.getBytes(StandardCharsets.UTF_8);
                if (privateDestination) {
                    if (!KnowledgeNotesMode.isPrivate(this)) return;
                    token = KnowledgeBookQuoteTransfer.stage(name, bytes);
                    final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                    intent.putExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN, token);
                    startActivity(intent);
                    visibleResultStatus("Откройте приватный блокнот и подтвердите сохранение.");
                } else {
                    final List<KnowledgeBookStore.Book> selectedBooks = new ArrayList<>();
                    for (final KnowledgeBookStore.Book book : sources) {
                        for (final KnowledgeBookLibraryQuestionWorksheet.PassageChoice choice
                                : selectedChoices) {
                            if (choice.bookName.equals(book.file.getName())) {
                                selectedBooks.add(book);
                                break;
                            }
                        }
                    }
                    if (selectedBooks.size() != selectedChoices.size()) return;
                    clearPendingCitation();
                    pendingCitation = bytes;
                    bytes = null;
                    pendingCitationName = name;
                    pendingCitationSources = selectedBooks;
                    showPendingMarkdownExportDialog();
                }
            } catch (IOException | RuntimeException invalid) {
                if (token != null) KnowledgeBookQuoteTransfer.cancel(token);
                if (!privateDestination) clearPendingCitation();
                visibleResultStatus("Не удалось создать лист по нескольким книгам.");
            } finally {
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
        });
    }

    /** Counts are literal occurrences of a phrase across verified sources, not a comparison of claims. */
    private boolean canBuildCollectionWorksheet() {
        return collectionQuestionMode
                && collectionQuestionHits.size() >= KnowledgeBookLibraryQuestionWorksheet.MIN_BOOKS
                && activeLibraryEvidenceQuestion.contentEquals(collectionQuery.getText());
    }

    private boolean canCompareCollectionBooks() {
        if (collectionQuestionMode) return false;
        int matching = 0;
        for (final KnowledgeBookLibrarySearch.BookCount count : collectionBookCounts) {
            if (count.matches > 0 && count.firstHit != null) matching++;
        }
        return matching >= KnowledgeBookComparisonDraft.MIN_BOOKS;
    }

    private void refreshCollectionTools() {
        collectionTools.setEnabled(collectionQuestionMode ? canBuildCollectionWorksheet()
                : !collectionBookCounts.isEmpty());
    }

    private void showCollectionTools(final View anchor) {
        if (busy || isAppAccessLocked()
                || collectionResults.getVisibility() != View.VISIBLE) return;
        final PopupMenu menu = readerMenu(anchor);
        if (collectionQuestionMode) {
            if (!canBuildCollectionWorksheet()) return;
            addAction(menu, "Рабочий лист по вопросу: 2–5 книг", this::chooseLibraryQuestionWorksheet);
        } else {
            if (collectionBookCounts.isEmpty()) return;
            addAction(menu, "Сводка совпадений по книгам", this::showCollectionComparison);
            if (canCompareCollectionBooks()) {
                addAction(menu, "Создать черновик сравнения книг", this::chooseComparisonBooks);
            }
        }
        menu.show();
    }

    private void showCollectionComparison() {
        if (busy || isAppAccessLocked() || collectionBookCounts.isEmpty()) return;
        final String[] rows = new String[collectionBookCounts.size()];
        for (int i = 0; i < collectionBookCounts.size(); i++) {
            final KnowledgeBookLibrarySearch.BookCount count = collectionBookCounts.get(i);
            rows[i] = count.book.title + " · " + count.matches + " совпадений · "
                    + count.book.file.getName().substring(0, 12) + "…";
        }
        new AlertDialog.Builder(this)
                .setTitle("Точные совпадения по книгам")
                .setItems(rows, (dialog, which) -> {
                    if (which < 0 || which >= collectionBookCounts.size()) return;
                    final KnowledgeBookLibrarySearch.Hit hit = collectionBookCounts.get(which).firstHit;
                    if (hit != null) openCollectionHit(hit);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Explicit multi-source selection: counts are not interpreted as agreement or conflict. */
    private void chooseComparisonBooks() {
        if (busy || isAppAccessLocked()) return;
        final List<KnowledgeBookLibrarySearch.BookCount> candidates = new ArrayList<>();
        for (final KnowledgeBookLibrarySearch.BookCount count : collectionBookCounts) {
            if (count.matches > 0 && count.firstHit != null) candidates.add(count);
        }
        if (candidates.size() < KnowledgeBookComparisonDraft.MIN_BOOKS) {
            visibleResultStatus("Для сравнения нужны совпадения минимум в двух книгах.");
            return;
        }
        final String[] labels = new String[candidates.size()];
        final boolean[] chosen = new boolean[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            final KnowledgeBookLibrarySearch.BookCount count = candidates.get(i);
            labels[i] = count.book.title + " · найдено фрагментов: " + count.matches;
        }
        final String phrase = activeCollectionQuery;
        new AlertDialog.Builder(this).setTitle("Выберите от 2 до 6 книг")
                .setMultiChoiceItems(labels, chosen, (dialog, which, checked) ->
                        chosen[which] = checked)
                .setNegativeButton("Отменить", null)
                .setPositiveButton("Создать черновик", (dialog, which) -> {
                    final List<KnowledgeBookLibrarySearch.BookCount> selection = new ArrayList<>();
                    for (int i = 0; i < chosen.length; i++) {
                        if (chosen[i]) selection.add(candidates.get(i));
                    }
                    if (selection.size() < KnowledgeBookComparisonDraft.MIN_BOOKS
                            || selection.size() > KnowledgeBookComparisonDraft.MAX_BOOKS) {
                        visibleResultStatus("Выберите от 2 до 6 книг с найденной фразой.");
                    } else {
                        chooseComparisonDestination(phrase, selection);
                    }
                }).show();
    }

    private void chooseComparisonDestination(final String phrase,
            final List<KnowledgeBookLibrarySearch.BookCount> chosen) {
        if (busy || isAppAccessLocked()) return;
        if (!KnowledgeNotesMode.isPrivate(this)) {
            prepareComparisonExport(phrase, chosen);
            return;
        }
        new AlertDialog.Builder(this).setTitle("Куда сохранить сравнение?")
                .setMessage("Это пустой шаблон для ручного анализа, не подтверждённое решение.")
                .setItems(new String[]{"В зашифрованные заметки DPKS",
                        "Открытый .md через SAF"}, (dialog, choice) -> {
                    if (choice == 0) sendComparisonToPrivate(phrase, chosen);
                    else prepareComparisonExport(phrase, chosen);
                }).show();
    }

    private static List<KnowledgeBookStore.Book> comparisonSources(
            final List<KnowledgeBookLibrarySearch.BookCount> chosen) {
        final List<KnowledgeBookStore.Book> sources = new ArrayList<>();
        for (final KnowledgeBookLibrarySearch.BookCount item : chosen) sources.add(item.book);
        return sources;
    }

    private void sendComparisonToPrivate(final String phrase,
            final List<KnowledgeBookLibrarySearch.BookCount> chosen) {
        if (busy || isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
        final List<KnowledgeBookStore.Book> sources = comparisonSources(chosen);
        execute("Сверяю все первоисточники перед сравнением…", () -> {
            for (final KnowledgeBookStore.Book source : sources) store.verify(source);
            return KnowledgeBookComparisonDraft.markdown(phrase, chosen);
        }, markdown -> {
            if (isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
            byte[] bytes = null;
            String token = null;
            try {
                bytes = markdown.getBytes(StandardCharsets.UTF_8);
                token = KnowledgeBookQuoteTransfer.stage(
                        KnowledgeBookComparisonDraft.suggestedName(phrase, chosen), bytes);
                final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                intent.putExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN, token);
                startActivity(intent);
                visibleResultStatus("Откройте зашифрованный блокнот и подтвердите сравнение.");
            } catch (IOException | RuntimeException failed) {
                if (token != null) KnowledgeBookQuoteTransfer.cancel(token);
                visibleResultStatus("Не удалось передать сравнение в приватный блокнот.");
            } finally {
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
        });
    }

    private void prepareComparisonExport(final String phrase,
            final List<KnowledgeBookLibrarySearch.BookCount> chosen) {
        if (busy || isAppAccessLocked()) return;
        final List<KnowledgeBookStore.Book> sources = comparisonSources(chosen);
        execute("Сверяю все книги перед экспортом сравнения…", () -> {
            for (final KnowledgeBookStore.Book source : sources) store.verify(source);
            return KnowledgeBookComparisonDraft.markdown(phrase, chosen);
        }, markdown -> {
            if (isAppAccessLocked()) return;
            clearPendingCitation();
            try {
                pendingCitation = markdown.getBytes(StandardCharsets.UTF_8);
                pendingCitationName = KnowledgeBookComparisonDraft.suggestedName(phrase, chosen);
                pendingCitationSources = sources;
                showPendingMarkdownExportDialog();
            } catch (IOException | RuntimeException invalid) {
                clearPendingCitation();
                visibleResultStatus("Не удалось подготовить экспорт сравнения.");
            }
        });
    }

    private void populate(final List<KnowledgeBookText.Passage> passages, final String message) {
        results.clear();
        results.addAll(passages);
        final List<String> rows = new ArrayList<>();
        for (final KnowledgeBookText.Passage p : passages) {
            rows.add(p.section + " · " + p.unit + " " + p.number + "\n"
                    + KnowledgeBookSearchSnippet.preview(p.text, activePassageQuery, 240));
        }
        resultAdapter.clear();
        resultAdapter.addAll(rows);
        resultAdapter.notifyDataSetChanged();
        resultsStatus.setText(message + " Удерживайте фрагмент для добавления или удаления закладки.");
    }

    private void showPassage(final KnowledgeBookStore.Book book,
                             final KnowledgeBookText.Passage part) {
        showPassage(book, part, citationIndexHint(book, part));
    }

    private void showPassage(final KnowledgeBookStore.Book book,
                             final KnowledgeBookText.Passage part,
                             final int passageIndex) {
        if (book == null || !readerForeground || busy || isAppAccessLocked()) return;
        if (part.text.length() > 20_000) {
            visibleResultStatus("Абзац слишком велик для безопасного просмотра цитаты. "
                    + "Используйте исходную книгу; неполная цитата не будет создана.");
            return;
        }
        final String quote = part.text + "\n\nИсточник: " + part.citation(book.title)
                + "\nSHA-256 оригинала: " + book.file.getName().substring(0, 64);
        final KnowledgeBookText.Result text = extracted;
        final boolean sequential = selected != null && text != null
                && selected.file.getName().equals(book.file.getName())
                && passageIndex >= 0 && passageIndex < text.passages.size()
                && text.passages.get(passageIndex) == part;
        final int session = readerSession;
        final AlertDialog quoteDialog = new AlertDialog.Builder(this)
                .setTitle(part.section + " · " + part.unit + " " + part.number)
                .setMessage(sequential ? getString(R.string.knowledge_book_read_position,
                        passageIndex + 1, text.passages.size()) + "\n\n" + quote : quote)
                .setNegativeButton(sequential ? R.string.knowledge_book_read_previous : android.R.string.cancel,
                        (dialog, which) -> {
                            if (sequential) moveReading(book, text, passageIndex, -1, session);
                        })
                .setNeutralButton(sequential ? getString(R.string.knowledge_book_read_actions) : "Сохранить…",
                        (dialog, which) -> {
                            if (!readerForeground || session != readerSession || isAppAccessLocked()) return;
                            if (sequential) showReadingActions(book, part, passageIndex, quote, session);
                            else chooseNoteType(book, part, passageIndex);
                        })
                .setPositiveButton(sequential ? getString(R.string.knowledge_book_read_next) : "Скопировать цитату",
                        (dialog, which) -> {
                            if (sequential) moveReading(book, text, passageIndex, 1, session);
                            else copyReadingQuote(quote, session);
                        }).create();
        if (activeQuoteDialog != null) activeQuoteDialog.dismiss();
        activeQuoteDialog = quoteDialog;
        quoteDialog.setOnDismissListener(dialog -> {
            if (activeQuoteDialog == quoteDialog) activeQuoteDialog = null;
        });
        quoteDialog.show();
        if (sequential) {
            quoteDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(passageIndex > 0);
            quoteDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(passageIndex + 1 < text.passages.size());
        }
        if ("код".equals(part.unit)) {
            final TextView message = quoteDialog.findViewById(android.R.id.message);
            if (message != null) message.setTypeface(Typeface.MONOSPACE);
        }
        // Record only a fragment the user actually opened; never infer completed reading.
        rememberOpenedPassage(book, part);
    }

    /** Move in extraction order, not search ranking; no implicit read-through confirmation. */
    private void moveReading(final KnowledgeBookStore.Book book, final KnowledgeBookText.Result text,
            final int index, final int delta, final int session) {
        if (!readerForeground || session != readerSession || busy || isAppAccessLocked()
                || selected == null || extracted != text
                || !selected.file.getName().equals(book.file.getName())) return;
        execute(getString(R.string.knowledge_book_read_verifying),
                () -> KnowledgeBookReadingNavigation.move(store, book, text, index, delta),
                step -> {
                    if (!readerForeground || session != readerSession || isAppAccessLocked()
                            || selected == null || extracted != text
                            || !selected.file.getName().equals(book.file.getName())) return;
                    showPassage(book, step.passage, step.index);
                });
    }

    private void copyReadingQuote(final String quote, final int session) {
        if (!readerForeground || session != readerSession || isAppAccessLocked()) return;
        final ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("Цитата из книги DPKS", quote));
    }

    private void showReadingActions(final KnowledgeBookStore.Book book,
            final KnowledgeBookText.Passage part, final int index, final String quote, final int session) {
        if (!readerForeground || session != readerSession || isAppAccessLocked()) return;
        final AlertDialog actions = new AlertDialog.Builder(this)
                .setTitle(R.string.knowledge_book_read_actions)
                .setItems(new String[]{getString(R.string.knowledge_book_read_save),
                        getString(R.string.knowledge_book_read_copy),
                        getString(R.string.knowledge_book_read_return),
                        getString(R.string.knowledge_book_passage_notes)}, (d, w) -> {
                    if (!readerForeground || session != readerSession || isAppAccessLocked()) return;
                    if (w == 0) chooseNoteType(book, part, index);
                    else if (w == 1) copyReadingQuote(quote, session);
                    else if (w == 2) showPassage(book, part, index);
                    else showPassageNotes(book, part, index, session);
                }).setNegativeButton(android.R.string.cancel, null).create();
        if (activeQuoteActions != null) activeQuoteActions.dismiss();
        activeQuoteActions = actions;
        actions.setOnDismissListener(dialog -> {
            if (activeQuoteActions == actions) activeQuoteActions = null;
        });
        actions.show();
    }

    /** Exact position filter, never a book-wide fallback or a new note index. */
    private void showPassageNotes(final KnowledgeBookStore.Book book,
            final KnowledgeBookText.Passage part, final int index, final int session) {
        if (!recallCurrent(book, session)) return;
        final boolean privateMode = KnowledgeNotesMode.isPrivate(this);
        final File notebook = privateMode ? null : AppSettings.get(this).getNotebookDirectory();
        final String sha = book.file.getName().substring(0, 64);
        execute(getString(R.string.knowledge_book_passage_notes_check), () -> {
            final int verified = verifiedCitationIndex(book, part, index);
            if (verified != index) throw new IOException("Passage position changed");
            return KnowledgeBookNoteLink.create(sha, part, index);
        }, uri -> {
            if (!recallCurrent(book, session) || privateMode != KnowledgeNotesMode.isPrivate(this)) return;
            if (privateMode) {
                final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                intent.putExtra(KnowledgeBookBacklinks.EXTRA_BOOK_SHA, sha);
                intent.putExtra(KnowledgeBookBacklinks.EXTRA_PASSAGE_URI, uri);
                startActivity(intent);
                return;
            }
            if (!notebook.equals(AppSettings.get(this).getNotebookDirectory())) return;
            execute(getString(R.string.knowledge_book_passage_notes_check), () -> {
                store.verify(book);
                final KnowledgeBookBacklinks.Summary summary =
                        KnowledgeBookBacklinks.sharedNotebook(notebook, sha, uri);
                store.verify(book);
                return summary;
            }, summary -> showPassageNotesPage(book, notebook, sha, uri, summary, 0, session));
        });
    }

    private boolean passageNotesCurrent(final KnowledgeBookStore.Book book,
            final File notebook, final int session) {
        return recallCurrent(book, session) && !KnowledgeNotesMode.isPrivate(this)
                && notebook.equals(AppSettings.get(this).getNotebookDirectory());
    }

    private void showPassageNotesPage(final KnowledgeBookStore.Book book, final File notebook,
            final String sha, final String uri, final KnowledgeBookBacklinks.Summary summary,
            final int page, final int session) {
        if (!passageNotesCurrent(book, notebook, session)) return;
        final int pages = KnowledgeBookBacklinks.pageCount(summary);
        final AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.knowledge_book_passage_notes_count, summary.names.size()))
                .setNegativeButton(android.R.string.cancel, null);
        if (pages == 0) {
            dialog.setMessage(getString(R.string.knowledge_book_passage_notes_empty, summary.scannedNotes));
        } else {
            final List<String> names = KnowledgeBookBacklinks.page(summary, page);
            dialog.setTitle(getString(R.string.knowledge_book_passage_notes_count, summary.names.size())
                    + " · " + (page + 1) + "/" + pages)
                    .setItems(names.toArray(new String[0]), (d, w) -> {
                        if (!passageNotesCurrent(book, notebook, session)) return;
                        execute(getString(R.string.knowledge_book_passage_notes_check), () -> {
                            store.verify(book);
                            return KnowledgeBookBacklinks.verifiedSharedNote(notebook, names.get(w), sha, uri);
                        }, file -> {
                            if (passageNotesCurrent(book, notebook, session))
                                KnowledgeDocumentActivity.open(this, file);
                        });
                    });
            if (page > 0) dialog.setNeutralButton(R.string.knowledge_book_read_previous,
                    (d, w) -> showPassageNotesPage(book, notebook, sha, uri, summary, page - 1, session));
            if (page + 1 < pages) dialog.setPositiveButton(R.string.knowledge_book_read_next,
                    (d, w) -> showPassageNotesPage(book, notebook, sha, uri, summary, page + 1, session));
        }
        showLibraryQuestionDialog(dialog.create());
    }

    private void chooseNoteType(final KnowledgeBookStore.Book book,
                                final KnowledgeBookText.Passage passage,
                                final int passageIndex) {
        if (busy || isAppAccessLocked()) return;
        new AlertDialog.Builder(this).setTitle("Создать заметку по фрагменту")
                .setItems(new String[]{"Только подтверждённая цитата",
                        "Цитата и моя аннотация",
                        "Черновик утверждения для проверки в DPKS",
                        "Учебная карточка: мой вопрос и ответ",
                        "Передать выбранный фрагмент в DPLearn (JSON)"}, (dialog, choice) -> {
                    if (choice == 0) chooseNoteDestination(book, passage, passageIndex, null);
                    else if (choice == 1) promptAnnotation(book, passage, passageIndex);
                    else if (choice == 2) promptDecisionDraft(book, passage, passageIndex);
                    else if (choice == 3) promptStudyCard(book, passage, passageIndex);
                    else prepareDPLearnTransfer(book, passage);
                }).show();
    }

    /** SAF-only, user-selected source transfer; never sends a full book or unlocks notes. */
    private void prepareDPLearnTransfer(final KnowledgeBookStore.Book book,
                                        final KnowledgeBookText.Passage passage) {
        if (busy || isAppAccessLocked()) return;
        execute("Проверяю оригинал перед передачей фрагмента…", () -> {
            store.verify(book);
            return KnowledgeLearnBridge.bookExcerpt(book.title,
                    book.file.getName().substring(0, 64), passage);
        }, payload -> {
            if (isAppAccessLocked()) {
                Arrays.fill(payload, (byte) 0);
                return;
            }
            clearPendingCitation();
            try {
                pendingCitation = payload;
                pendingCitationName = KnowledgeLearnBridge.suggestedName(
                        book.file.getName().substring(0, 64), passage);
                pendingCitationSources = Collections.singletonList(book);
                pendingDPLearnTransfer = true;
                new AlertDialog.Builder(this)
                        .setTitle("Передать выбранный фрагмент в DPLearn?")
                        .setMessage("Выбрана только эта цитата из «" + book.title + "» ("
                                + passage.text.length() + " символов), её раздел, SHA-256 и "
                                + "ссылка на оригинал. Файл JSON будет НЕЗАШИФРОВАННЫМ. "
                                + "Вы сами выбираете место через SAF, затем импортируете его "
                                + "в DPLearn. Приватные заметки и вся книга не передаются. "
                                + "DPLearn не признаёт материал освоенным автоматически.")
                        .setNegativeButton("Отмена", (dialog, which) -> clearPendingCitation())
                        .setOnCancelListener(dialog -> clearPendingCitation())
                        .setPositiveButton("Выбрать JSON-файл", (dialog, which) -> {
                            if (isAppAccessLocked()) { clearPendingCitation(); return; }
                            final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                            intent.addCategory(Intent.CATEGORY_OPENABLE);
                            intent.setType("application/json");
                            intent.putExtra(Intent.EXTRA_TITLE, pendingCitationName);
                            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                            startActivityForResult(intent, CREATE_CITATION);
                        }).show();
            } catch (IOException | RuntimeException invalid) {
                clearPendingCitation();
                visibleResultStatus("Не удалось подготовить проверенный фрагмент для DPLearn.");
            }
        });
    }

    private void promptStudyCard(final KnowledgeBookStore.Book book,
                                 final KnowledgeBookText.Passage passage,
                                 final int passageIndex) {
        if (busy || isAppAccessLocked()) return;
        clearAnnotationDraft();
        final LinearLayout fields = column();
        final EditText question = new EditText(this);
        question.setHint("Ваш вопрос по фрагменту · до 1000 символов");
        question.setMinLines(2);
        question.setMaxLines(5);
        configureProtectedInput(question, KnowledgeBookStudyCard.MAX_QUESTION_CHARS);
        activeAnnotationInput = question;
        fields.addView(question);
        final EditText answer = new EditText(this);
        answer.setHint("Ваш ответ · до 3000 символов");
        answer.setMinLines(3);
        answer.setMaxLines(7);
        configureProtectedInput(answer, KnowledgeBookStudyCard.MAX_ANSWER_CHARS);
        activeDecisionChecksInput = answer;
        fields.addView(answer);
        new AlertDialog.Builder(this)
                .setTitle("Учебная карточка · ручная самопроверка")
                .setMessage("Введите собственные вопрос и ответ. Карточка сохранит дословную "
                        + "цитату и проверяемую ссылку на книгу; ответ не будет считаться "
                        + "подтверждённым знанием или записью в журнале решений.")
                .setView(fields)
                .setNegativeButton("Отменить", (dialog, which) -> clearAnnotationDraft())
                .setOnCancelListener(dialog -> clearAnnotationDraft())
                .setPositiveButton("Продолжить", (dialog, which) -> {
                    final String userQuestion = question.getText().toString();
                    final String userAnswer = answer.getText().toString();
                    clearAnnotationDraft();
                    try {
                        KnowledgeBookStudyCard.validatedQuestion(userQuestion);
                        KnowledgeBookStudyCard.validatedAnswer(userAnswer);
                        chooseStudyCardDestination(book, passage, passageIndex,
                                userQuestion, userAnswer);
                    } catch (IOException invalid) {
                        visibleResultStatus("Нужны вопрос до 1000 и ответ до 3000 символов.");
                    }
                }).setOnDismissListener(dialog -> clearAnnotationDraft()).show();
    }

    private void chooseStudyCardDestination(final KnowledgeBookStore.Book book,
                                            final KnowledgeBookText.Passage passage,
                                            final int passageIndex,
                                            final String question, final String answer) {
        if (busy || isAppAccessLocked()) return;
        if (!KnowledgeNotesMode.isPrivate(this)) {
            prepareStudyCardExport(book, passage, passageIndex, question, answer);
            return;
        }
        new AlertDialog.Builder(this).setTitle("Куда сохранить учебную карточку?")
                .setItems(new String[]{"В зашифрованные заметки DPKS",
                        "Открытый .md через SAF"}, (dialog, choice) -> {
                    if (choice == 0) sendStudyCardToPrivate(book, passage, passageIndex,
                            question, answer);
                    else prepareStudyCardExport(book, passage, passageIndex, question, answer);
                }).show();
    }

    private void sendStudyCardToPrivate(final KnowledgeBookStore.Book book,
                                        final KnowledgeBookText.Passage passage,
                                        final int passageIndex,
                                        final String question, final String answer) {
        if (busy || isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
        execute("Проверяю первоисточник учебной карточки…", () -> {
            final int index = verifiedCitationIndex(book, passage, passageIndex);
            final String digest = book.file.getName().substring(0, 64);
            return new PreparedBookNote(KnowledgeBookStudyCard.markdown(book.title,
                    digest, passage, index, question, answer),
                    KnowledgeBookStudyCard.suggestedName(digest, passage, index));
        }, prepared -> {
            if (isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
            byte[] bytes = null;
            String token = null;
            try {
                bytes = prepared.markdown.getBytes(StandardCharsets.UTF_8);
                token = KnowledgeBookQuoteTransfer.stage(prepared.filename, bytes);
                final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                intent.putExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN, token);
                startActivity(intent);
                visibleResultStatus("Откройте зашифрованный блокнот и подтвердите карточку.");
            } catch (IOException | RuntimeException failed) {
                if (token != null) KnowledgeBookQuoteTransfer.cancel(token);
                visibleResultStatus("Не удалось передать карточку в приватный блокнот.");
            } finally {
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
        });
    }

    private void prepareStudyCardExport(final KnowledgeBookStore.Book book,
                                        final KnowledgeBookText.Passage passage,
                                        final int passageIndex,
                                        final String question, final String answer) {
        if (busy || isAppAccessLocked()) return;
        clearPendingCitation();
        execute("Проверяю оригинал и позицию карточки…", () -> {
            final int index = verifiedCitationIndex(book, passage, passageIndex);
            final String digest = book.file.getName().substring(0, 64);
            return new PreparedBookNote(KnowledgeBookStudyCard.markdown(book.title, digest,
                    passage, index, question, answer),
                    KnowledgeBookStudyCard.suggestedName(digest, passage, index));
        }, prepared -> {
            if (isAppAccessLocked()) return;
            clearPendingCitation();
            pendingCitation = prepared.markdown.getBytes(StandardCharsets.UTF_8);
            pendingCitationName = prepared.filename;
            pendingCitationSources = Collections.singletonList(book);
            showPendingMarkdownExportDialog();
        });
    }

    private void promptAnnotation(final KnowledgeBookStore.Book book,
                                  final KnowledgeBookText.Passage passage,
                                  final int passageIndex) {
        if (busy || isAppAccessLocked()) return;
        clearAnnotationDraft();
        final EditText input = new EditText(this);
        activeAnnotationInput = input;
        input.setHint("Ваши мысли, вопросы или выводы — отдельно от цитаты");
        input.setMinLines(4);
        input.setMaxLines(8);
        configureProtectedInput(input, KnowledgeBookAnnotation.MAX_CHARS);
        new AlertDialog.Builder(this).setTitle("Моя аннотация · до 4000 символов")
                .setMessage("Аннотация сохраняется как ваш текст, а не факт из книги или ответ ИИ. "
                        + "Сначала выберите приватный или открытый путь сохранения.")
                .setView(input)
                .setNegativeButton("Отменить", (dialog, which) -> clearAnnotationDraft())
                .setOnCancelListener(dialog -> clearAnnotationDraft())
                .setPositiveButton("Продолжить", (dialog, which) -> {
                    final String value = input.getText().toString();
                    clearAnnotationDraft();
                    try {
                        KnowledgeBookAnnotation.validatedText(value);
                        chooseNoteDestination(book, passage, passageIndex, value);
                    } catch (IOException invalid) {
                        visibleResultStatus("Аннотация должна содержать 1–4000 символов.");
                    }
                }).setOnDismissListener(dialog -> clearAnnotationDraft()).show();
    }

    /** A human-authored candidate: no automatic entry in the authoritative decision journal. */
    private void promptDecisionDraft(final KnowledgeBookStore.Book book,
                                     final KnowledgeBookText.Passage passage,
                                     final int passageIndex) {
        if (busy || isAppAccessLocked()) return;
        clearAnnotationDraft();
        final LinearLayout fields = column();
        final EditText claim = new EditText(this);
        claim.setHint("Ваше утверждение или гипотеза · до 1500 символов");
        claim.setMinLines(3);
        claim.setMaxLines(6);
        configureProtectedInput(claim, KnowledgeBookDecisionDraft.MAX_CLAIM_CHARS);
        activeAnnotationInput = claim;
        fields.addView(claim);
        final EditText checks = new EditText(this);
        checks.setHint("Что нужно проверить, контраргументы · до 2000 (необязательно)");
        checks.setMinLines(3);
        checks.setMaxLines(6);
        configureProtectedInput(checks, KnowledgeBookDecisionDraft.MAX_CHECKS_CHARS);
        activeDecisionChecksInput = checks;
        fields.addView(checks);
        new AlertDialog.Builder(this)
                .setTitle("Черновик для проверки, не принятое решение")
                .setMessage("Источник и цитата будут проверены при сохранении. "
                        + "Заметка не попадёт в журнал решений и не станет доказанным фактом. "
                        + "Для подтверждения потребуется отдельная ручная проверка DPKS.")
                .setView(fields)
                .setNegativeButton("Отменить", (dialog, which) -> clearAnnotationDraft())
                .setOnCancelListener(dialog -> clearAnnotationDraft())
                .setPositiveButton("Продолжить", (dialog, which) -> {
                    final String userClaim = claim.getText().toString();
                    final String userChecks = checks.getText().toString();
                    clearAnnotationDraft();
                    try {
                        KnowledgeBookDecisionDraft.validatedClaim(userClaim);
                        KnowledgeBookDecisionDraft.validatedChecks(userChecks);
                        chooseNoteDestination(book, passage, passageIndex,
                                null, userClaim, userChecks);
                    } catch (IOException invalid) {
                        visibleResultStatus("Черновик должен содержать утверждение до 1500 "
                                + "символов; план проверки — до 2000.");
                    }
                }).setOnDismissListener(dialog -> clearAnnotationDraft()).show();
    }

    private void configureProtectedInput(final EditText input, final int maxChars) {
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxChars)});
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        }
    }

    private void clearAnnotationDraft() {
        if (activeAnnotationInput != null) {
            activeAnnotationInput.setText("");
            activeAnnotationInput = null;
        }
        if (activeDecisionChecksInput != null) {
            activeDecisionChecksInput.setText("");
            activeDecisionChecksInput = null;
        }
    }

    private void chooseNoteDestination(final KnowledgeBookStore.Book book,
                                       final KnowledgeBookText.Passage passage,
                                       final int passageIndex,
                                       @Nullable final String annotation) {
        chooseNoteDestination(book, passage, passageIndex, annotation, null, null);
    }

    private void chooseNoteDestination(final KnowledgeBookStore.Book book,
                                       final KnowledgeBookText.Passage passage,
                                       final int passageIndex,
                                       @Nullable final String annotation,
                                       @Nullable final String userClaim,
                                       @Nullable final String checks) {
        if (busy || isAppAccessLocked()) return;
        if (!KnowledgeNotesMode.isPrivate(this)) {
            prepareCitation(book, passage, passageIndex, annotation, userClaim, checks);
            return;
        }
        new AlertDialog.Builder(this).setTitle("Куда сохранить заметку?")
                .setItems(new String[]{"В зашифрованные заметки DPKS",
                        "Открытый .md через SAF"}, (dialog, choice) -> {
                    if (choice == 0) sendCitationToPrivate(book, passage, passageIndex,
                            annotation, userClaim, checks);
                    else prepareCitation(book, passage, passageIndex,
                            annotation, userClaim, checks);
                }).show();
    }

    /** Existing selected-book objects have a known position; collection hits need unique lookup. */
    private int citationIndexHint(final KnowledgeBookStore.Book book,
                                  final KnowledgeBookText.Passage passage) {
        return selected != null && extracted != null && book != null
                && selected.file.getName().equals(book.file.getName())
                ? extracted.passages.indexOf(passage) : -1;
    }

    /** Always re-extract from a newly verified original before producing a v2 quote. */
    private int verifiedCitationIndex(final KnowledgeBookStore.Book book,
                                      final KnowledgeBookText.Passage passage,
                                      final int hint) throws IOException {
        store.verify(book);
        return KnowledgeBookCitation.verifiedIndex(book.file.getName().substring(0, 64),
                KnowledgeBookReader.extract(book.file, book.extension), passage, hint);
    }

    private static String noteMarkdown(final String title, final String sha256,
                                       final KnowledgeBookText.Passage passage, final int index,
                                       @Nullable final String annotation) throws IOException {
        return annotation == null ? KnowledgeBookCitation.markdown(title, sha256, passage, index)
                : KnowledgeBookAnnotation.markdown(title, sha256, passage, index, annotation);
    }

    private static String noteFilename(final String sha256,
                                       final KnowledgeBookText.Passage passage, final int index,
                                       @Nullable final String annotation) throws IOException {
        return annotation == null ? KnowledgeBookCitation.suggestedName(sha256, passage, index)
                : KnowledgeBookAnnotation.suggestedName(sha256, passage, index);
    }

    private static String noteMarkdown(final String title, final String sha256,
                                       final KnowledgeBookText.Passage passage, final int index,
                                       @Nullable final String annotation,
                                       @Nullable final String userClaim,
                                       @Nullable final String checks) throws IOException {
        return userClaim == null ? noteMarkdown(title, sha256, passage, index, annotation)
                : KnowledgeBookDecisionDraft.markdown(title, sha256, passage,
                        index, userClaim, checks);
    }

    private static String noteFilename(final String sha256,
                                       final KnowledgeBookText.Passage passage, final int index,
                                       @Nullable final String annotation,
                                       @Nullable final String userClaim) throws IOException {
        return userClaim == null ? noteFilename(sha256, passage, index, annotation)
                : KnowledgeBookDecisionDraft.suggestedName(sha256, passage, index);
    }

    private PreparedBookNote verifiedNote(final KnowledgeBookStore.Book book,
                                          final KnowledgeBookText.Passage passage,
                                          final int hint, @Nullable final String annotation,
                                          @Nullable final String userClaim,
                                          @Nullable final String checks) throws IOException {
        final int index = verifiedCitationIndex(book, passage, hint);
        final String digest = book.file.getName().substring(0, 64);
        return new PreparedBookNote(noteMarkdown(book.title, digest, passage, index,
                annotation, userClaim, checks),
                noteFilename(digest, passage, index, annotation, userClaim));
    }

    /** The private notebook receives only a one-time memory token, never plaintext Intent data. */
    private void sendCitationToPrivate(final KnowledgeBookStore.Book book,
                                       final KnowledgeBookText.Passage passage,
                                       final int passageIndex,
                                       @Nullable final String annotation,
                                       @Nullable final String userClaim,
                                       @Nullable final String checks) {
        if (busy || isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
        execute("Проверяю SHA-256 первоисточника…", () -> {
            return verifiedNote(book, passage, passageIndex, annotation, userClaim, checks);
        }, prepared -> {
            if (isAppAccessLocked() || !KnowledgeNotesMode.isPrivate(this)) return;
            byte[] markdown = null;
            String token = null;
            try {
                markdown = prepared.markdown.getBytes(StandardCharsets.UTF_8);
                token = KnowledgeBookQuoteTransfer.stage(prepared.filename, markdown);
                final Intent intent = new Intent(this, KnowledgePrivateNotesActivity.class);
                intent.putExtra(KnowledgeBookQuoteTransfer.EXTRA_TOKEN, token);
                startActivity(intent);
                visibleResultStatus("Откройте зашифрованный блокнот и подтвердите сохранение.");
            } catch (IOException | RuntimeException failed) {
                if (token != null) KnowledgeBookQuoteTransfer.cancel(token);
                visibleResultStatus("Не удалось передать заметку в приватный блокнот.");
            } finally {
                if (markdown != null) Arrays.fill(markdown, (byte) 0);
            }
        });
    }

    private void prepareCitation(final KnowledgeBookStore.Book book,
                                 final KnowledgeBookText.Passage passage,
                                 final int passageIndex,
                                 @Nullable final String annotation,
                                 @Nullable final String userClaim,
                                 @Nullable final String checks) {
        if (isAppAccessLocked() || book == null || busy) return;
        clearPendingCitation();
        execute("Проверяю оригинал и позицию цитаты…", () ->
                verifiedNote(book, passage, passageIndex, annotation, userClaim, checks), prepared -> {
            if (isAppAccessLocked()) return;
            clearPendingCitation();
            pendingCitation = prepared.markdown.getBytes(StandardCharsets.UTF_8);
            pendingCitationName = prepared.filename;
            pendingCitationSources = Collections.singletonList(book);
            showPendingMarkdownExportDialog();
        });
    }

    private void showPendingMarkdownExportDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Создать открытую Markdown-заметку?")
                .setMessage("Вы сами выбираете папку через Android SAF. Файл будет обычным "
                        + "НЕЗАШИФРОВАННЫМ Markdown и станет доступен другим приложениям "
                        + "с правом доступа к выбранной папке, например Obsidian. "
                        + "Это не запись в приватный зашифрованный блокнот. "
                        + "Если нужен приватный режим, импортируйте файл туда отдельно "
                        + "и после проверки самостоятельно удалите открытую копию.")
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> clearPendingCitation())
                .setOnCancelListener(dialog -> clearPendingCitation())
                .setPositiveButton("Выбрать расположение", (dialog, which) -> {
                    if (isAppAccessLocked()) { clearPendingCitation(); return; }
                    final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("text/plain");
                    intent.putExtra(Intent.EXTRA_TITLE, pendingCitationName);
                    intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    startActivityForResult(intent, CREATE_CITATION);
                }).show();
    }

    private void finishCitationExport(final int resultCode, @Nullable final Intent data) {
        final byte[] draft = pendingCitation;
        final List<KnowledgeBookStore.Book> sources = pendingCitationSources;
        final boolean dplearn = pendingDPLearnTransfer;
        pendingCitation = null;
        pendingCitationName = null;
        pendingCitationSources = Collections.emptyList();
        pendingDPLearnTransfer = false;
        final Uri destination = data == null ? null : data.getData();
        if (resultCode != Activity.RESULT_OK || destination == null || draft == null
                || sources.isEmpty() || isAppAccessLocked() || busy
                || !"content".equals(destination.getScheme())) {
            if (draft != null) Arrays.fill(draft, (byte) 0);
            visibleResultStatus("Сохранение Markdown отменено или заблокировано. "
                    + "Если документ уже создан через SAF, проверьте, не остался ли он пустым.");
            return;
        }
        execute("Проверяю источник и создаю Markdown…", () -> {
            try {
                // Every linked source must still be an intact original at the moment of export.
                for (final KnowledgeBookStore.Book source : sources) store.verify(source);
                try (OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) throw new IOException("Cannot open SAF destination");
                    output.write(draft);
                    output.flush();
                }
                return true;
            } finally {
                Arrays.fill(draft, (byte) 0);
            }
        }, written -> visibleResultStatus(dplearn
                ? "Фрагмент сохранён в открытом JSON. Импортируйте файл в DPLearn вручную."
                : "Markdown сохранён в выбранный .md. "
                + "Для появления в библиотеке заметок обновите индекс DPKS."));
    }

    private void clearPendingCitation() {
        if (pendingCitation != null) Arrays.fill(pendingCitation, (byte) 0);
        pendingCitation = null;
        pendingCitationName = null;
        pendingCitationSources = Collections.emptyList();
        pendingDPLearnTransfer = false;
    }

    private void confirmRemove(final KnowledgeBookStore.Book book) {
        if (busy || isAppAccessLocked()) return;
        new AlertDialog.Builder(this).setTitle("Удалить книгу из DPKS?")
                .setMessage(book.title + "\nУдалится только копия внутри DPKS. "
                        + "Исходный файл, выбранный через SAF, не изменяется.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Удалить", (dialog, which) -> execute("Удаляю копию…", () -> {
                    store.remove(book);
                    return true;
                }, removed -> {
                    final String key = KnowledgeBookReadingPosition.key(book.file.getName());
                    if (key != null) getSharedPreferences(PROGRESS_PREFERENCES, MODE_PRIVATE)
                            .edit().remove(key).apply();
                    final String readThroughKey = KnowledgeBookReadThrough.key(book.file.getName());
                    if (readThroughKey != null) getSharedPreferences(
                            PROGRESS_PREFERENCES, MODE_PRIVATE)
                            .edit().remove(readThroughKey).apply();
                    final String bookmarksKey = KnowledgeBookBookmarks.key(book.file.getName());
                    if (bookmarksKey != null) getSharedPreferences(
                            KnowledgeBookBookmarks.PREFERENCES, MODE_PRIVATE)
                            .edit().remove(bookmarksKey).apply();
                    reload();
                })).show();
    }

    private void showShelf() {
        dismissReaderChrome();
        dismissLibraryQuestionDialog();
        if (busy) {
            visibleResultStatus("Дождитесь завершения текущей операции.");
            return;
        }
        ++generation;
        selected = null;
        extracted = null;
        results.clear();
        resultAdapter.clear();
        previousPassages.setEnabled(false);
        nextPassages.setEnabled(false);
        activePassageQuery = "";
        passagePageIndex = 0;
        questionMode = false;
        questionEvidence = null;
        questionPage = Collections.emptyList();
        activeEvidenceQuestion = "";
        if (evidenceWorksheetButton != null) evidenceWorksheetButton.setEnabled(false);
        if (query != null) query.setText("");
        collectionHits.clear();
        collectionQuestionHits.clear();
        collectionQuestionMode = false;
        activeLibraryEvidenceQuestion = "";
        collectionAdapter.clear();
        collectionBookCounts.clear();
        refreshCollectionTools();
        activeCollectionQuery = "";
        collectionPageIndex = 0;
        previousCollection.setEnabled(false);
        nextCollection.setEnabled(false);
        reader.setVisibility(View.GONE);
        collectionResults.setVisibility(View.GONE);
        shelf.setVisibility(View.VISIBLE);
        back.setEnabled(false);
        reload();
    }

    private interface Task<T> { T run() throws Exception; }
    private interface Done<T> { void accept(T result); }

    private <T> void execute(final String message, final Task<T> task, final Done<T> done) {
        if (busy) return;
        busy = true;
        importButton.setEnabled(false);
        status.setText(message);
        if (reader != null && reader.getVisibility() == View.VISIBLE) {
            resultsStatus.setText(message);
        } else if (collectionResults != null
                && collectionResults.getVisibility() == View.VISIBLE) {
            collectionStatus.setText(message);
        }
        final int id = ++generation;
        worker.submit(() -> {
            T result = null;
            String error = null;
            try { result = task.run(); }
            catch (Exception failed) { error = failed.getMessage(); }
            final T value = result;
            final String problem = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || id != generation) return;
                busy = false;
                importButton.setEnabled(true);
                if (isAppAccessLocked()) {
                    status.setText("Операция завершена. Разблокируйте DPKS для просмотра.");
                } else if (problem != null) {
                    status.setText("Книга не обработана: " + problem);
                    if (reader.getVisibility() == View.VISIBLE) {
                        resultsStatus.setText("Операция не завершена: " + problem
                                + ". После ошибки записи SAF проверьте выбранный файл: "
                                + "он может быть неполным.");
                    } else if (collectionResults.getVisibility() == View.VISIBLE) {
                        collectionStatus.setText("Операция не завершена: " + problem);
                    }
                } else {
                    done.accept(value);
                }
            });
        });
    }

    private void visibleResultStatus(final String message) {
        if (collectionResults != null && collectionResults.getVisibility() == View.VISIBLE) {
            collectionStatus.setText(message);
        } else {
            resultsStatus.setText(message);
        }
    }

    private LinearLayout column() {
        final LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(final String text, final int size) {
        final TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setPadding(0, dp(8), 0, dp(8));
        return label;
    }

    private Button button(final String text, final Runnable click) {
        final Button result = new Button(this);
        result.setText(text);
        result.setMinHeight(dp(48));
        result.setOnClickListener(view -> click.run());
        return result;
    }

    private int dp(final int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override protected void onStart() {
        super.onStart();
        readerForeground = true;
    }

    @Override protected void onStop() {
        readerForeground = false;
        readerSession++;
        dismissReaderChrome();
        dismissLibraryQuestionDialog();
        // A typed but unsaved personal thought must not remain in a dialog after backgrounding.
        clearAnnotationDraft();
        // Question results are transient: do not restore a potentially sensitive prompt.
        if (questionMode) {
            questionMode = false;
            questionEvidence = null;
            questionPage = Collections.emptyList();
            activeEvidenceQuestion = "";
            if (query != null) query.setText("");
            results.clear();
            resultAdapter.clear();
            previousPassages.setEnabled(false);
            nextPassages.setEnabled(false);
            evidenceWorksheetButton.setEnabled(false);
            resultsStatus.setText("Подбор вопроса очищен при уходе в фон. Повторите поиск.");
        }
        if (collectionQuestionMode) {
            collectionQuestionMode = false;
            collectionQuestionHits.clear();
            collectionAdapter.clear();
            activeLibraryEvidenceQuestion = "";
            if (collectionQuery != null) collectionQuery.setText("");
            refreshCollectionTools();
            collectionStatus.setText("Вопрос по библиотеке очищен при уходе в фон.");
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        readerForeground = false;
        readerSession++;
        dismissReaderChrome();
        dismissLibraryQuestionDialog();
        ++generation;
        clearAnnotationDraft();
        clearPendingCitation();
        worker.shutdownNow();
        super.onDestroy();
    }
}
