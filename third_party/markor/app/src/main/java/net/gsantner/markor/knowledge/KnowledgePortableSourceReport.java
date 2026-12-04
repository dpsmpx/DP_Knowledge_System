/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/** Counts only; exact archive revision comparison is not a truth verdict. */
final class KnowledgePortableSourceReport {
    final int total, matching, changed, missing, unverified, nonVault;

    private KnowledgePortableSourceReport(final int total, final int matching, final int changed,
            final int missing, final int unverified, final int nonVault) {
        this.total = total;
        this.matching = matching;
        this.changed = changed;
        this.missing = missing;
        this.unverified = unverified;
        this.nonVault = nonVault;
    }

    static String manifest(final KnowledgeMigrationPackage.Verified verified)
            throws JSONException, IOException {
        return manifest(verified, () -> true);
    }

    static String manifest(final KnowledgeMigrationPackage.Verified verified,
            final KnowledgeWorkspaceOperations.Access access) throws JSONException, IOException {
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        final JSONArray manifest = new JSONArray();
        for (KnowledgeMigrationPackage.Entry entry : verified.entries) {
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            if (!entry.path.startsWith("notebook/")) continue;
            manifest.put(new JSONObject().put("path", entry.path.substring("notebook/".length()))
                    .put("sha256", entry.sha256));
        }
        final String text = manifest.toString();
        KnowledgeWorkspaceOperations.requireReadAccess(access);
        return text;
    }

    static KnowledgePortableSourceReport parse(final JSONObject result) throws JSONException, IOException {
        if (!"dpksys.portable_sources.v1".equals(result.getString("protocol"))) {
            throw new IOException("Unsupported portable source report");
        }
        final int total = count(result, "source_references");
        final int matching = count(result, "matching"), changed = count(result, "changed"),
                missing = count(result, "missing"), unverified = count(result, "unverified"),
                nonVault = count(result, "non_vault");
        if ((long) matching + changed + missing + unverified + nonVault != total) {
            throw new IOException("Invalid portable source counts");
        }
        return new KnowledgePortableSourceReport(total, matching, changed, missing, unverified, nonVault);
    }

    private static int count(final JSONObject result, final String key) throws JSONException, IOException {
        final Object value = result.get(key);
        if (!(value instanceof Integer) || (Integer) value < 0 || (Integer) value > 200000) {
            throw new IOException("Invalid portable source count");
        }
        return (Integer) value;
    }

    void requireUnchanged(final KnowledgePortableSourceReport current) throws IOException {
        if (current == null || total != current.total || matching != current.matching
                || changed != current.changed || missing != current.missing
                || unverified != current.unverified || nonVault != current.nonVault) {
            throw new IOException("Portable source report changed");
        }
    }
}
