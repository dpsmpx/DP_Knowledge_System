/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class KnowledgePortableDatabaseSchemaTest {
    private KnowledgePortableDatabaseSchema.Fingerprint fingerprint(long app, long version, String sql) throws Exception {
        KnowledgePortableDatabaseSchema.Accumulator acc = new KnowledgePortableDatabaseSchema.Accumulator(app, version);
        acc.add("table", "demo", "demo", sql);
        acc.add("index", "sqlite_autoindex_demo_1", "demo", null);
        return acc.finish();
    }

    @Test public void exactDdlAndVersionBinding() throws Exception {
        String sql = "CREATE TABLE demo(id INTEGER PRIMARY KEY)";
        KnowledgePortableDatabaseSchema.Fingerprint original = fingerprint(1, 2, sql);
        assertEquals(2, original.objects);
        assertTrue(original.sha256.matches("[0-9a-f]{64}"));
        assertTrue(original.exactMatch(fingerprint(1, 2, sql)));
        assertFalse(original.exactMatch(fingerprint(1, 3, sql)));
        assertFalse(original.exactMatch(fingerprint(2, 2, sql)));
        assertFalse(original.exactMatch(fingerprint(1, 2, sql + " ")));
        assertFalse(original.exactMatch(null));
    }

    @Test public void nullAndEmptySqlAreDifferentAndLimitsFailClosed() throws Exception {
        assertFalse(fingerprint(0, 0, null).exactMatch(fingerprint(0, 0, "")));
        KnowledgePortableDatabaseSchema.Accumulator acc = new KnowledgePortableDatabaseSchema.Accumulator(0, 0);
        for (int i = 0; i < KnowledgePortableDatabaseSchema.MAX_OBJECTS; i++)
            acc.add("table", "t" + i, "t" + i, null);
        try { acc.add("table", "overflow", "overflow", null); fail("Object limit bypassed"); }
        catch (IOException expected) { }
        KnowledgePortableDatabaseSchema.Accumulator huge = new KnowledgePortableDatabaseSchema.Accumulator(0, 0);
        try {
            huge.add("table", "t", "t", new String(new char[KnowledgePortableDatabaseSchema.MAX_SCHEMA_BYTES]));
            fail("Schema size limit bypassed");
        } catch (IOException expected) { }
    }

    @Test public void noUnknownDatabaseCanBeInstalled() {
        for (String suffix : new String[]{"", "-wal", "-shm", "-journal"})
            assertEquals(KnowledgePortableDatabaseSchema.InstallPolicy.REBUILD_DERIVED,
                    KnowledgePortableDatabaseSchema.installPolicy("nobackup/knowledge_index_v1.sqlite" + suffix));
        for (String path : new String[]{"databases/demo.db", "files/unknown", "nobackup/custom.sqlite", null})
            assertEquals(KnowledgePortableDatabaseSchema.InstallPolicy.DEFER_UNREGISTERED,
                    KnowledgePortableDatabaseSchema.installPolicy(path));
    }
}
