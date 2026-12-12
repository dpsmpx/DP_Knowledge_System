/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class KnowledgeSettingsPortabilityTest {
    private static final String FONT = "pref_key__editor_font_size";
    private static final String VIEW = "pref_key__view_font_size";
    private static final String TABS = "pref_key__tab_width_v2";
    private static final String SPACING = "pref_key__editor_line_spacing";

    @Test public void twoFieldTransferRoundTripsEveryEditorSliderPosition() throws Exception {
        for (int size = 5; size <= 36; size++) {
            for (String language : new String[]{"", "ru", "pt-BR"}) {
                byte[] bytes = KnowledgeSafeSettings.encode(size, language);
                assertEquals(3, new JSONObject(new String(bytes, StandardCharsets.UTF_8)).length());
                KnowledgeSafeSettings.Selection selected = KnowledgeSafeSettings.validate(bytes);
                assertEquals(size, selected.fontSize);
                assertEquals(language, selected.language);
            }
        }
    }

    @Test public void twoFieldTransferRejectsCoercionAndUnknownKeys() throws Exception {
        JSONObject good = new JSONObject(new String(KnowledgeSafeSettings.encode(15, "ru"),
                StandardCharsets.UTF_8));
        for (Object bad : new Object[]{4, 37, "15", 15.5, true, JSONObject.NULL, 4294967311L}) {
            good.put("editorFontSize", bad);
            assertThrows(IOException.class, () -> KnowledgeSafeSettings.validate(bytes(good)));
        }
        good.put("editorFontSize", 15);
        for (Object bad : new Object[]{true, 42, JSONObject.NULL, "not/a/language"}) {
            good.put("language", bad);
            assertThrows(IOException.class, () -> KnowledgeSafeSettings.validate(bytes(good)));
        }
        good.put("language", "ru").put("path", "omitted");
        assertThrows(IOException.class, () -> KnowledgeSafeSettings.validate(bytes(good)));
    }

    private static byte[] bytes(JSONObject json) {
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static KnowledgePortableSettingsPlan plan(Map<String, Object> input) throws Exception {
        JSONObject app = new JSONObject();
        for (Map.Entry<String, Object> item : input.entrySet()) {
            app.put(item.getKey(), new JSONObject()
                    .put("type", item.getValue() instanceof Boolean ? "bool" : "int")
                    .put("value", item.getValue()));
        }
        JSONObject root = new JSONObject().put("format", "dpks-preferences-v1")
                .put("groups", new JSONObject().put("app", app));
        return KnowledgePortableSettingsPlan.compare(
                KnowledgeMigrationPreferences.validatePortable(bytes(root)), Collections.emptyMap(),
                new String(new char[64]).replace((char) 0, 'a'));
    }

    @Test public void v2DefersOutOfRangeValuesWithoutClampingOrBlockingOtherChoices() throws Exception {
        Map<String, Object> values = new HashMap<>();
        values.put(FONT, 37);
        values.put(VIEW, -2);
        values.put(SPACING, 251);
        values.put(TABS, 13);
        String color = "pref_key__basic_color_scheme__bg_light";
        values.put(color, -999);
        KnowledgePortableSettingsPlan plan = plan(values);
        assertEquals(4, plan.deferred);
        assertEquals(1, plan.missing);
        assertEquals(Collections.singletonMap(color, -999),
                KnowledgePortableSettingsApply.selectedValues(plan, Collections.singleton(color)));
        assertThrows(IOException.class, () ->
                KnowledgePortableSettingsApply.selectedValues(plan, values.keySet()));
    }

    @Test public void allTwentyKeysSurviveProjectionAndExplicitSelection() throws Exception {
        Map<String, Object> values = new HashMap<>();
        for (String suffix : new String[]{"is_render_rtl", "is_highlighting_activated",
                "is_dynamic_highlighting_activated", "ui_flat_top_bottom_bars",
                "main_bottom_bar_show_tab_titles", "file_browser_show_dividers",
                "editor_markdown_bigger_headings_3", "markdown_render_math",
                "markdown_newline_newparagraph", "editor_enable_line_breaking",
                "enable_line_numbers", "editor_tab_to_indent"}) {
            values.put("pref_key__" + suffix, false);
        }
        values.put("pref_key__basic_color_scheme__bg_light", -999);
        values.put("pref_key__basic_color_scheme__fg_light", Integer.MIN_VALUE);
        values.put("pref_key__basic_color_scheme__bg_dark", 0);
        values.put("pref_key__basic_color_scheme__fg_dark", Integer.MAX_VALUE);
        for (int[] limits : new int[][]{{5, -1, 50, 1}, {36, 36, 250, 12}, {6, 0, 100, 4}, {7, 1, 100, 4}}) {
            values.put(FONT, limits[0]);
            values.put(VIEW, limits[1]);
            values.put(SPACING, limits[2]);
            values.put(TABS, limits[3]);
            KnowledgePortableSettingsPlan plan = plan(values);
            assertEquals(20, plan.missing);
            assertEquals(0, plan.deferred);
            assertEquals(values, KnowledgePortableSettingsApply.selectedValues(plan, values.keySet()));
        }
    }
}
