/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

/** Shared Markdown remains the default. Private encrypted notes are opt-in. */
public final class KnowledgeNotesMode {
    private static final String PREFS = "dpks_notes_mode_v1";
    private static final String PRIVATE = "private_encrypted";

    private KnowledgeNotesMode() { }

    public static boolean isPrivate(final Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(PRIVATE, false);
    }

    public static void setPrivate(final Context context, final boolean value) {
        if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PRIVATE, value).commit()) {
            throw new IllegalStateException("Cannot persist private-notes mode");
        }
    }
}
