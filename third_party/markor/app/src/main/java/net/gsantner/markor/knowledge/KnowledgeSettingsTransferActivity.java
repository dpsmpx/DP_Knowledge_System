/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import net.gsantner.markor.activity.MarkorBaseActivity;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Password-free portable transfer of two audited, nonsecret UI preferences. */
public final class KnowledgeSettingsTransferActivity extends MarkorBaseActivity {
    private static final int EXPORT = 7111;
    private static final int IMPORT = 7112;

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int padding = (int) (20 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        final TextView details = new TextView(this);
        details.setText("Обмен только проверенными настройками оформления: язык интерфейса "
                + "и размер шрифта редактора. Пароли, токены, пути, разрешения, режим "
                + "хранения и блокировка приложения НЕ экспортируются и НЕ импортируются. "
                + "Файл JSON открыт, поэтому никаких секретов в нём нет.");
        content.addView(details);
        final Button export = new Button(this);
        export.setText("Экспорт безопасных настроек (JSON)");
        export.setOnClickListener(view -> {
            final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, "dpks-ui-settings.json");
            startActivityForResult(intent, EXPORT);
        });
        content.addView(export);
        final Button importButton = new Button(this);
        importButton.setText("Импорт безопасных настроек (JSON)");
        importButton.setOnClickListener(view -> {
            final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json");
            startActivityForResult(intent, IMPORT);
        });
        content.addView(importButton);
        setContentView(content);
    }

    @Override
    protected void onActivityResult(final int requestCode, final int resultCode,
                                    @Nullable final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == EXPORT) {
            try {
                final byte[] bytes = KnowledgeSafeSettings.exportJson(this);
                try (OutputStream output = getContentResolver().openOutputStream(data.getData(), "w")) {
                    if (output == null) throw new IOException("SAF output unavailable");
                    output.write(bytes);
                    output.flush();
                }
                info("Настройки оформления экспортированы без пароля");
            } catch (Exception failure) {
                info("Ошибка экспорта; файл может быть неполным");
            }
        } else if (requestCode == IMPORT) {
            try {
                final byte[] bytes;
                try (InputStream input = getContentResolver().openInputStream(data.getData())) {
                    if (input == null) throw new IOException("SAF input unavailable");
                    bytes = KnowledgePrivateNotesStore.readBounded(input, KnowledgeSafeSettings.MAX_BYTES);
                }
                final KnowledgeSafeSettings.Selection selected = KnowledgeSafeSettings.validate(bytes);
                new AlertDialog.Builder(this)
                        .setTitle("Импорт настроек оформления")
                        .setMessage("Язык: " + (selected.language.isEmpty()
                                ? "системный" : selected.language)
                                + "\nРазмер шрифта: " + selected.fontSize
                                + "\n\nПрименить только эти два параметра?")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton("Применить", (dialog, which) -> {
                            KnowledgeSafeSettings.apply(this, selected);
                            info("Настройки применены. Язык может измениться после перезапуска.");
                        }).show();
            } catch (Exception failure) {
                info("Некорректный или неподдерживаемый файл настроек");
            }
        }
    }

    private void info(final String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
