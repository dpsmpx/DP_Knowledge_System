/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.nio.ByteBuffer;
import java.util.Locale;

/** Conservative v2 policy. A valid authenticated value is not automatically
 * portable. Unknown preference groups and keys remain archived, not applied.
 * Raw databases and sidecars are deferred even if their bytes match. */
final class KnowledgePortableRestorePolicy {
    private KnowledgePortableRestorePolicy() { }

    static boolean portablePreference(final String group, final String key,
            final String type, final Object value) {
        if (!"app".equals(group) || key == null) return false;
        switch (key) {
            case "pref_key__is_render_rtl":
            case "pref_key__is_highlighting_activated":
            case "pref_key__is_dynamic_highlighting_activated":
            case "pref_key__ui_flat_top_bottom_bars":
            case "pref_key__main_bottom_bar_show_tab_titles":
            case "pref_key__file_browser_show_dividers":
            case "pref_key__editor_markdown_bigger_headings_3":
            case "pref_key__markdown_render_math":
            case "pref_key__markdown_newline_newparagraph":
            case "pref_key__editor_enable_line_breaking":
            case "pref_key__enable_line_numbers":
            case "pref_key__editor_tab_to_indent":
                return "bool".equals(type) && value instanceof Boolean;
            case "pref_key__editor_font_size":
                return boundedInt(type, value, 6, 96);
            case "pref_key__view_font_size":
                return boundedInt(type, value, 6, 96) || boundedInt(type, value, -1, -1);
            case "pref_key__editor_line_spacing":
                return boundedInt(type, value, 50, 300);
            case "pref_key__tab_width_v2":
                return boundedInt(type, value, 1, 16);
            case "pref_key__basic_color_scheme__bg_light":
            case "pref_key__basic_color_scheme__fg_light":
            case "pref_key__basic_color_scheme__bg_dark":
            case "pref_key__basic_color_scheme__fg_dark":
                return "int".equals(type) && value instanceof Integer;
            default:
                return false;
        }
    }

    private static boolean boundedInt(final String type, final Object value,
            final int min, final int max) {
        return "int".equals(type) && value instanceof Integer
                && (Integer) value >= min && (Integer) value <= max;
    }

    /** SQLite file format sections 4 and 5. A recognizable prefix is
     * enough to withhold a private file, never to approve recovery.
     * Require the WAL format version as well as the four-byte magic. */
    static boolean sqliteJournalHeader(byte[] prefix, int count) {
        if (count < 8) return false;
        final ByteBuffer header = ByteBuffer.wrap(prefix);
        final int magic = header.getInt();
        final int next = header.getInt();
        if (magic == 0x377f0682 || magic == 0x377f0683) return next == 3007000;
        return magic == 0xd9d505f9 && next == 0x20a163d7;
    }

    /** Filename heuristic for private payloads, plus the entire database
     * category. Not a complete detector of arbitrary embedded DB formats. */
    static boolean deferredDatabase(final String path) {
        final String lower = path.toLowerCase(Locale.ROOT);
        if (lower.startsWith("databases/")) return true;
        if (!(lower.startsWith("files/") || lower.startsWith("nobackup/")
                || lower.startsWith("external/") || lower.startsWith("trained/"))) return false;
        final String name = lower.substring(lower.lastIndexOf('/') + 1);
        return name.endsWith(".db") || name.endsWith(".sqlite") || name.endsWith(".sqlite3")
                || name.endsWith("-wal") || name.endsWith("-shm") || name.endsWith("-journal");
    }
}
