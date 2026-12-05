/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import net.gsantner.markor.R;
import java.util.Locale;

/** Presentation only: does not expand the restore allowlist. */
final class KnowledgePortableSettingsLabels {
    private KnowledgePortableSettingsLabels() { }

    static String label(Context context, String key) {
        final int id;
        switch (key) {
            case "pref_key__is_render_rtl": id = R.string.knowledge_restore_label_rtl; break;
            case "pref_key__is_highlighting_activated": id = R.string.knowledge_restore_label_highlight; break;
            case "pref_key__is_dynamic_highlighting_activated": id = R.string.knowledge_restore_label_dynamic_highlight; break;
            case "pref_key__ui_flat_top_bottom_bars": id = R.string.knowledge_restore_label_flat_bars; break;
            case "pref_key__main_bottom_bar_show_tab_titles": id = R.string.knowledge_restore_label_tab_titles; break;
            case "pref_key__file_browser_show_dividers": id = R.string.knowledge_restore_label_dividers; break;
            case "pref_key__editor_markdown_bigger_headings_3": id = R.string.knowledge_restore_label_headings; break;
            case "pref_key__markdown_render_math": id = R.string.knowledge_restore_label_math; break;
            case "pref_key__markdown_newline_newparagraph": id = R.string.knowledge_restore_label_newline; break;
            case "pref_key__editor_enable_line_breaking": id = R.string.knowledge_restore_label_wrap; break;
            case "pref_key__enable_line_numbers": id = R.string.knowledge_restore_label_line_numbers; break;
            case "pref_key__editor_tab_to_indent": id = R.string.knowledge_restore_label_indent; break;
            case "pref_key__editor_font_size": id = R.string.knowledge_restore_label_editor_font; break;
            case "pref_key__view_font_size": id = R.string.knowledge_restore_label_view_font; break;
            case "pref_key__editor_line_spacing": id = R.string.knowledge_restore_label_spacing; break;
            case "pref_key__tab_width_v2": id = R.string.knowledge_restore_label_tab_width; break;
            case "pref_key__basic_color_scheme__bg_light": id = R.string.knowledge_restore_label_light_bg; break;
            case "pref_key__basic_color_scheme__fg_light": id = R.string.knowledge_restore_label_light_fg; break;
            case "pref_key__basic_color_scheme__bg_dark": id = R.string.knowledge_restore_label_dark_bg; break;
            case "pref_key__basic_color_scheme__fg_dark": id = R.string.knowledge_restore_label_dark_fg; break;
            default: id = R.string.knowledge_restore_label_unknown;
        }
        return context.getString(id);
    }

    static String value(Context context, String key, Object value) {
        if (value instanceof Boolean) return context.getString((Boolean) value
                ? R.string.knowledge_restore_value_on : R.string.knowledge_restore_value_off);
        if (value instanceof Integer) {
            final int number = (Integer) value;
            if (key.startsWith("pref_key__basic_color_scheme__")) {
                return String.format(Locale.ROOT, "#%08X", number);
            }
            if ("pref_key__view_font_size".equals(key) && number == -1) {
                return context.getString(R.string.knowledge_restore_value_same_editor);
            }
            if ("pref_key__editor_line_spacing".equals(key)) {
                return context.getString(R.string.knowledge_restore_value_percent, number);
            }
            return String.valueOf(number);
        }
        return context.getString(R.string.knowledge_portable_settings_unset);
    }
}
