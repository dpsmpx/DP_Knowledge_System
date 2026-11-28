/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class KnowledgeGitHubUpdatesTest {
    private static final String TAG = "knowledge-update-46-aaaaaaaaaa";
    private static final String APK = "dpks-46-signed.apk";
    private static final String SHA = repeat('b', 64);
    private static final String COMMIT = repeat('a', 40);
    private static final long BYTES = 5_000_000L;

    @Test
    public void acceptsSignedDpksReleaseWithMatchingManifest() throws Exception {
        final KnowledgeGitHubUpdates.Available update = KnowledgeGitHubUpdates.parseRelease(
                release(), metadata());
        assertEquals(26_000_046, update.versionCode);
        assertEquals(APK, update.apkName);
        assertEquals(BYTES, update.bytes);
        assertEquals(SHA, update.sha256);
        assertEquals(TAG, update.tag);
    }

    @Test
    public void refusesCrossRepositoryAndHttpDownloads() throws Exception {
        for (final String url : new String[]{
                "http://github.com/dpsmpx/DP_Knowledge_System/releases/download/"
                        + TAG + "/" + APK,
                "https://evil.example/dpsmpx/DP_Knowledge_System/releases/download/"
                        + TAG + "/" + APK,
                "https://github.com/other/project/releases/download/" + TAG + "/" + APK,
                "https://github.com/dpsmpx/DP_Knowledge_System/releases/download/"
                        + TAG + "/evil.apk",
        }) {
            try {
                KnowledgeGitHubUpdates.validateReleaseUrl(url, TAG, APK);
                fail("Untrusted APK URL accepted: " + url);
            } catch (IOException expected) { /* Refuse untrusted URL. */ }
        }
    }

    @Test
    public void refusesTamperedDigestWrongPackageAndUnboundCommit() throws Exception {
        final JSONObject mismatchDigest = release();
        mismatchDigest.getJSONArray("assets").getJSONObject(0)
                .put("digest", "sha256:" + repeat('c', 64));
        rejected(mismatchDigest, metadata());

        rejected(release(), metadata().put("packageId", "net.gsantner.markor"));
        rejected(release(), metadata().put("commit", repeat('c', 40)));
        rejected(release(), metadata().put("sha256", repeat('c', 64)));
        rejected(release(), metadata().put("versionCode", 0));
    }

    @Test
    public void refusesUnsignedMissingAssetsAndDuplicateApk() throws Exception {
        final JSONObject noSidecar = release();
        noSidecar.getJSONArray("assets").remove(1);
        rejected(noSidecar, metadata());

        final JSONObject duplicated = release();
        duplicated.getJSONArray("assets").put(new JSONObject(
                duplicated.getJSONArray("assets").getJSONObject(0).toString()));
        rejected(duplicated, metadata());

        rejected(release().put("draft", true), metadata());
    }

    private static void rejected(final JSONObject release, final JSONObject metadata)
            throws Exception {
        try {
            KnowledgeGitHubUpdates.parseRelease(release, metadata);
            fail("Unsafe GitHub Release was accepted");
        } catch (IOException expected) { /* Strict metadata verification. */ }
    }

    private static JSONObject release() throws Exception {
        final String base = "https://github.com/dpsmpx/DP_Knowledge_System/releases/download/"
                + TAG + "/";
        final JSONArray assets = new JSONArray()
                .put(new JSONObject().put("name", APK).put("size", BYTES)
                        .put("digest", "sha256:" + SHA)
                        .put("browser_download_url", base + APK))
                .put(new JSONObject().put("name", APK + ".sha256").put("size", 85)
                        .put("browser_download_url", base + APK + ".sha256"));
        return new JSONObject().put("tag_name", TAG).put("target_commitish", COMMIT)
                .put("draft", false).put("prerelease", true).put("assets", assets);
    }

    private static JSONObject metadata() throws Exception {
        return new JSONObject().put("format", "dpks-github-update-v1")
                .put("packageId", "com.dpsmpx.dpks")
                .put("versionCode", 26_000_046).put("versionName", "2026.10.0-1838")
                .put("apk", APK).put("sha256", SHA).put("bytes", BYTES)
                .put("commit", COMMIT);
    }

    private static String repeat(final char ch, final int length) {
        final char[] out = new char[length];
        java.util.Arrays.fill(out, ch);
        return new String(out);
    }
}
