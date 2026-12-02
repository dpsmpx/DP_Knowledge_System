/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.UUID;

import static androidx.test.platform.app.InstrumentationRegistry.getInstrumentation;
import static org.junit.Assert.*;

/** Exercises actual Android SQLite FTS4 with disposable data only. */
@RunWith(AndroidJUnit4.class)
public final class KnowledgeFtsIntegrityInstrumentedTest {
    @Test public void detectsInconsistentFtsContentDespiteMatchingRowCount() {
        final Context context = getInstrumentation().getTargetContext();
        final File sandbox = new File(context.getCacheDir(), "dpks-device-qa-" + UUID.randomUUID());
        assertTrue(sandbox.mkdir());
        final File file = new File(sandbox, "qa-index.sqlite");
        try {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                db.execSQL("CREATE VIRTUAL TABLE documents_fts USING fts4(path, title, body, tokenize=unicode61)");
                db.execSQL("INSERT INTO documents_fts(path,title,body) VALUES(?,?,?)",
                        new Object[]{"qa.md", "Synthetic", "amber otter"});
            }
            final KnowledgeLocalIndex index = new KnowledgeLocalIndex(file);
            assertTrue(index.syntheticFtsIntegrityCheck());
            // Only corrupt this fixture's FTS4 shadow content, not a real index.
            // The inverted terms still describe the old content.
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getAbsolutePath(),
                    null, SQLiteDatabase.OPEN_READWRITE)) {
                db.execSQL("UPDATE documents_fts_content SET c2body='violet fox'");
                try (Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM documents_fts", null)) {
                    assertTrue(cursor.moveToFirst());
                    assertEquals(1, cursor.getInt(0));
                }
            }
            assertFalse(index.syntheticFtsIntegrityCheck());
        } finally {
            SQLiteDatabase.deleteDatabase(file);
            assertTrue(sandbox.delete());
        }
    }

    @Test public void rejectsNormalIndexAndNonQaPathBeforeOpening() {
        final Context context = getInstrumentation().getTargetContext();
        assertRejected(new KnowledgeLocalIndex(context));
        final File unrelated = new File(context.getCacheDir(), "not-a-qa-" + UUID.randomUUID());
        assertFalse(unrelated.exists());
        assertRejected(new KnowledgeLocalIndex(new File(unrelated, "qa-index.sqlite")));
        assertFalse(unrelated.exists());
    }

    private static void assertRejected(final KnowledgeLocalIndex index) {
        try {
            index.syntheticFtsIntegrityCheck();
            fail("Expected synthetic-only guard");
        } catch (IllegalStateException expected) {
            assertEquals("Read/write QA check requires synthetic database", expected.getMessage());
        }
    }
}
