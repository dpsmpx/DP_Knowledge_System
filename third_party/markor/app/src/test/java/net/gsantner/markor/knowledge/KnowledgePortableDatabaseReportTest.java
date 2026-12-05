/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class KnowledgePortableDatabaseReportTest {
    private final List<KnowledgeMigrationPackage.Entry> entries = new ArrayList<>();
    private final List<KnowledgePortableDatabasePlan.Family> families = new ArrayList<>();

    private void add(String base, long bytes, KnowledgePortableDatabasePlan.Status status, String... suffixes) {
        List<String> paths = new ArrayList<>();
        for (String suffix : suffixes) {
            String path = base + suffix;
            paths.add(path);
            entries.add(new KnowledgeMigrationPackage.Entry(path, "open", bytes,
                    new String(new char[64]).replace((char) 0, 'a')));
        }
        families.add(new KnowledgePortableDatabasePlan.Family(base, paths, status));
    }

    private KnowledgePortableDatabaseReport run(KnowledgeWorkspaceOperations.Access access,
            KnowledgePortableDatabaseReport.Diagnostic check) throws IOException {
        return run(0, access, check);
    }

    private KnowledgePortableDatabaseReport run(int start, KnowledgeWorkspaceOperations.Access access,
            KnowledgePortableDatabaseReport.Diagnostic check) throws IOException {
        return KnowledgePortableDatabaseReport.summarize(new KnowledgeMigrationPackage.Verified(
                new File("unused"), entries, 0, KnowledgeMigrationPackage.WORKSPACE_FORMAT), families, start, access, check);
    }

    @Test public void countsRefusalsUnsupportedAndBudgetWithoutAuthorizingInstall() throws Exception {
        for (int i = 0; i < 5; i++)
            add("files/db" + i, 512, KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED, "");
        add("databases/large.db", KnowledgePortableDatabaseOffline.MAX_BYTES,
                KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED, "");
        add("files/rollback", 512, KnowledgePortableDatabasePlan.Status.RECOVERY_REQUIRED, "", "-journal");
        add("nobackup/knowledge_index_v1.sqlite", 512, KnowledgePortableDatabasePlan.Status.DERIVED, "");
        int[] calls = {0};
        KnowledgePortableDatabaseReport report = run(() -> true, family -> {
            calls[0]++;
            if (calls[0] == 2) throw new IOException("synthetic refusal");
            return calls[0] != 3;
        });
        assertEquals(4, calls[0]); assertEquals(2, report.passed); assertEquals(2, report.failed);
        assertEquals(0, report.budget); assertEquals(0, report.unsupported); assertEquals(0, report.derived);
        assertEquals(0, report.start); assertEquals(4, report.next); assertTrue(report.hasMore());
        KnowledgePortableDatabaseReport second = run(report.next, () -> true, family -> {
            assertEquals("files/db4", family.base);
            return true;
        });
        assertEquals(1, second.passed); assertEquals(5, second.next); assertTrue(second.hasMore());
        KnowledgePortableDatabaseReport third = run(second.next, () -> true, family -> {
            assertEquals("databases/large.db", family.base);
            return true;
        });
        assertEquals(1, third.passed); assertEquals(1, third.unsupported);
        assertEquals(1, third.derived); assertEquals(8, third.next); assertFalse(third.hasMore());
        KnowledgePortableDatabaseReport aggregate = report.append(second).append(third);
        assertEquals(0, aggregate.start); assertEquals(8, aggregate.next);
        assertEquals(4, aggregate.passed); assertEquals(2, aggregate.failed);
        assertEquals(1, aggregate.unsupported); assertEquals(1, aggregate.derived);
        assertEquals(0, aggregate.budget); assertFalse(aggregate.hasMore());
        assertEquals(2, report.passed); // prior pages remain immutable
        for (KnowledgePortableDatabaseReport invalid : Arrays.asList(report, third, null)) {
            try { report.append(invalid); fail("Noncontiguous page accepted"); }
            catch (IOException expected) { }
        }
        try { aggregate.append(third); fail("Completed report accepted another page"); }
        catch (IOException expected) { }
    }

    @Test public void isolatedWorkReleasesMonitorAndRechecksBeforeDelivery() throws Exception {
        int[] checks = {0};
        String result = KnowledgePortableDatabaseReport.outsideWorkspaceLock(
                () -> { assertTrue(KnowledgeWorkspaceOperations.isHeldByCurrentThread()); checks[0]++; },
                () -> {
                    assertFalse(KnowledgeWorkspaceOperations.isHeldByCurrentThread());
                    assertEquals(1, checks[0]);
                    return "synthetic";
                },
                () -> { assertTrue(KnowledgeWorkspaceOperations.isHeldByCurrentThread()); checks[0]++; });
        assertEquals("synthetic", result);
        assertEquals(2, checks[0]);
        try {
            KnowledgePortableDatabaseReport.outsideWorkspaceLock(() -> {}, () -> true,
                    () -> { throw new IOException("Pending marker changed"); });
            fail("Stale result delivered");
        } catch (IOException expected) { }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            try {
                KnowledgePortableDatabaseReport.outsideWorkspaceLock(() -> {}, () -> {
                    fail("Inherited monitor accepted"); return true;
                }, () -> {});
                fail("Inherited monitor accepted");
            } catch (IOException expected) { }
        }
    }

    @Test public void aggregateRejectsChangedFamilyCount() throws Exception {
        for (int i = 0; i < 5; i++)
            add("files/db" + i, 512, KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED, "");
        KnowledgePortableDatabaseReport first = run(() -> true, family -> true);
        add("files/extra", 512, KnowledgePortableDatabasePlan.Status.OFFLINE_CHECK_REQUIRED, "");
        KnowledgePortableDatabaseReport changed = run(first.next, () -> true, family -> true);
        try { first.append(changed); fail("Changed inventory count accepted"); }
        catch (IOException expected) { }
    }

    @Test public void walCountsAllFamilyBytesAndCancellationAborts() throws Exception {
        add("files/large", KnowledgePortableDatabaseOffline.MAX_BYTES / 2 + 1,
                KnowledgePortableDatabasePlan.Status.RECOVERY_REQUIRED, "", "-wal");
        add("files/small", 512, KnowledgePortableDatabasePlan.Status.RECOVERY_REQUIRED, "", "-wal", "-shm");
        KnowledgePortableDatabaseReport report = run(() -> true, family -> {
            assertEquals("files/small", family.base);
            return true;
        });
        assertEquals(1, report.passed); assertEquals(1, report.budget);
        assertEquals(2, report.next); assertFalse(report.hasMore());
        for (int invalid : new int[]{-1, 3}) {
            try { run(invalid, () -> true, family -> { fail("Invalid cursor reached inspector"); return true; });
                fail("Invalid cursor accepted");
            } catch (IOException expected) { }
        }
        final boolean[] allowed = {true};
        try {
            run(() -> allowed[0], family -> { allowed[0] = false; throw new IOException("cancelled"); });
            fail("Expired report accepted");
        } catch (IOException expected) { }
    }
}
