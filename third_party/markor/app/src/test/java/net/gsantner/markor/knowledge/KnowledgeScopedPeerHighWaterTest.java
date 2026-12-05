/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;

public class KnowledgeScopedPeerHighWaterTest {
    private static String hash(char c) {
        char[] chars = new char[64]; Arrays.fill(chars, c); return new String(chars);
    }
    @Test public void rejectsAncestorsButNotForksOrOtherScopes() throws Exception {
        String scope = hash('a') + "_SCOPED", other = hash('b') + "_SCOPED";
        String signer = KnowledgeScopedPeerHighWater.signer(scope, hash('c'));
        String foreign = KnowledgeScopedPeerHighWater.signer(other, hash('c'));
        assertNotEquals(signer, foreign);
        Map<String, Set<String>> history = new HashMap<>();
        KnowledgeScopedPeerHighWater.recordAncestors(history, signer, new String[]{hash('1'), hash('2'), hash('3')});
        history = KnowledgeScopedPeerHighWater.decode(KnowledgeScopedPeerHighWater.encode(history));
        try { KnowledgeScopedPeerHighWater.recordAncestors(history, signer, new String[]{hash('1'), hash('2')}); fail("Rollback accepted"); }
        catch (IOException expected) { }
        KnowledgeScopedPeerHighWater.recordAncestors(history, signer, new String[]{hash('1'), hash('4')});
        KnowledgeScopedPeerHighWater.recordAncestors(history, signer, new String[]{hash('1'), hash('4')});
        KnowledgeScopedPeerHighWater.recordAncestors(history, foreign, new String[]{hash('1'), hash('2')});
        String record = KnowledgeScopedPeerInbox.recordName(hash('c'), "J:" + hash('3'));
        assertFalse(Arrays.equals(KnowledgeScopedPeerInbox.aad(scope, record), KnowledgeScopedPeerInbox.aad(other, record)));
        assertFalse(Arrays.equals(KnowledgeScopedPeerInbox.aad(scope, record),
                KnowledgeScopedPeerInbox.aad(scope, KnowledgeScopedPeerInbox.recordName(hash('c'), "J:" + hash('4')))));
    }
}
