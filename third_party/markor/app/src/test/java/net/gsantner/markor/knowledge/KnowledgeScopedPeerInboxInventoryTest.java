package net.gsantner.markor.knowledge;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import static org.junit.Assert.*;

public class KnowledgeScopedPeerInboxInventoryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void recordInOtherScopeBlocksNewKey() throws Exception {
        File base = temp.newFolder("inbox").getCanonicalFile();
        String a = new String(new char[64]).replace('\0', 'a');
        String b = new String(new char[64]).replace('\0', 'b');
        File first = new File(base, a + "_SCOPED");
        File other = new File(base, b + "_LEGACY_BOUND");
        assertTrue(first.mkdir());
        assertTrue(other.mkdir());
        assertFalse(KnowledgeScopedPeerInbox.hasStoredRecords(base));
        File record = new File(other, KnowledgeScopedPeerInbox.recordName(a, b));
        assertTrue(record.createNewFile());
        assertTrue(KnowledgeScopedPeerInbox.hasStoredRecords(base));
        assertTrue(record.delete());
        assertFalse(KnowledgeScopedPeerInbox.hasStoredRecords(base));
    }
}
