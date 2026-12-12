/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import net.gsantner.markor.R;
import net.gsantner.markor.model.AppSettings;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/** Explicit allowlist: no passwords, model paths, URIs, tokens, or lock state. */
public final class KnowledgeSafeSettings {
    private static final String FORMAT = "dpks-safe-ui-settings-v1";
    public static final int MAX_BYTES = 4096;

    private KnowledgeSafeSettings() { }

    public static byte[] exportJson(final Context context) throws JSONException, IOException {
        final AppSettings settings = AppSettings.get(context);
        return encode(settings.getFontSize(), settings.getLanguage());
    }

    static byte[] encode(final int fontSize, final String language) throws JSONException, IOException {
        final JSONObject data = new JSONObject();
        data.put("format", FORMAT);
        data.put("editorFontSize", fontSize);
        data.put("language", language);
        final byte[] result = data.toString(2).getBytes(StandardCharsets.UTF_8);
        // Export can only contain the two explicitly reviewed UI properties.
        validate(result);
        return result;
    }

    public static Selection validate(final byte[] data) throws IOException {
        if (data == null || data.length == 0 || data.length > MAX_BYTES) {
            throw new IOException("Invalid settings size");
        }
        KnowledgeNotesArchive.ensureUtf8(data);
        try {
            final JSONObject object = new JSONObject(new String(data, StandardCharsets.UTF_8));
            if (!FORMAT.equals(object.get("format"))) {
                throw new IOException("Unsupported settings version");
            }
            final Iterator<String> fields = object.keys();
            while (fields.hasNext()) {
                final String field = fields.next();
                if (!"format".equals(field) && !"editorFontSize".equals(field)
                        && !"language".equals(field)) {
                    throw new IOException("Unknown settings field");
                }
            }
            // JSONObject.getInt/getString coerce strings, fractions and nulls on Android.
            final Object fontSize = object.get("editorFontSize");
            final Object rawLanguage = object.get("language");
            if (!KnowledgePortableRestorePolicy.portablePreference(
                    "app", "pref_key__editor_font_size", "int", fontSize)
                    || !(rawLanguage instanceof String)) {
                throw new IOException("Invalid UI settings types or font size");
            }
            final String language = (String) rawLanguage;
            if (language.length() > 32
                    || !language.matches("(?:|[a-z]{2,3}(?:[-_][A-Za-z0-9]{2,8}){0,3})")) {
                throw new IOException("Invalid UI settings values");
            }
            return new Selection((Integer) fontSize, language);
        } catch (JSONException failure) {
            throw new IOException("Malformed UI settings", failure);
        }
    }

    public static void apply(final Context context, final Selection settings) {
        final AppSettings app = AppSettings.get(context);
        app.getDefaultPreferencesEditor()
                .putInt(app.rstr(R.string.pref_key__editor_font_size), settings.fontSize)
                .putString(app.rstr(R.string.pref_key__language), settings.language)
                .apply();
    }

    public static final class Selection {
        public final int fontSize;
        public final String language;

        Selection(final int fontSize, final String language) {
            this.fontSize = fontSize;
            this.language = language;
        }
    }
}
