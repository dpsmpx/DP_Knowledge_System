/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import net.gsantner.markor.BuildConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Explicit, user-initiated GitHub Release updater. Only versioned signed DPKS
 * APK assets with matching release metadata are accepted. Android also verifies
 * the installed signing identity before replacing an existing package.
 */
public final class KnowledgeGitHubUpdates {
    public static final String RELEASES_URL =
            "https://api.github.com/repos/dpsmpx/DP_Knowledge_System/releases?per_page=30";
    public static final String PACKAGE_ID = "com.dpsmpx.dpks";
    private static final String FORMAT = "dpks-github-update-v1";
    private static final String MANIFEST = "dpks-update.json";
    private static final String DOWNLOAD_ROOT =
            "/dpsmpx/DP_Knowledge_System/releases/download/";
    private static final long MAX_APK_BYTES = 512L * 1024 * 1024;
    private static final int MAX_RELEASES_BYTES = 2 * 1024 * 1024;
    private static final int MAX_METADATA_BYTES = 32 * 1024;
    private static final int BUFFER = 64 * 1024;

    public interface Progress { void onBytes(long downloaded, long expected); }

    public static final class Available {
        public final String tag;
        public final String versionName;
        public final int versionCode;
        public final String apkName;
        public final String apkUrl;
        public final String sha256;
        public final long bytes;
        public final boolean prerelease;

        private Available(final String tag, final String versionName, final int versionCode,
                          final String apkName, final String apkUrl, final String sha256,
                          final long bytes, final boolean prerelease) {
            this.tag = tag;
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.sha256 = sha256;
            this.bytes = bytes;
            this.prerelease = prerelease;
        }
    }

    private KnowledgeGitHubUpdates() { }

    public static boolean isDpks() {
        return PACKAGE_ID.equals(BuildConfig.APPLICATION_ID);
    }

    /** Fetch all newer eligible releases; do not rely on /latest (omits prereleases). */
    public static Available check() throws IOException, JSONException {
        final JSONArray releases = new JSONArray(new String(
                readSmall(RELEASES_URL, MAX_RELEASES_BYTES), StandardCharsets.UTF_8));
        Available newest = null;
        for (int i = 0; i < releases.length(); i++) {
            checkCancelled();
            final JSONObject release = releases.getJSONObject(i);
            final String tag = release.optString("tag_name", "");
            if (release.optBoolean("draft", false) || !tag.matches("knowledge-update-[0-9]+-[0-9a-f]{10}")) {
                continue;
            }
            final JSONArray assets = release.getJSONArray("assets");
            String metadataUrl = null;
            for (int a = 0; a < assets.length(); a++) {
                final JSONObject asset = assets.getJSONObject(a);
                if (MANIFEST.equals(asset.optString("name", ""))) {
                    if (metadataUrl != null) {
                        throw new IOException("Repeated release update manifest");
                    }
                    metadataUrl = asset.getString("browser_download_url");
                    validateReleaseUrl(metadataUrl, tag, MANIFEST);
                }
            }
            if (metadataUrl == null) continue; // Older releases lack update metadata.
            final JSONObject metadata = new JSONObject(new String(
                    readSmall(metadataUrl, MAX_METADATA_BYTES), StandardCharsets.UTF_8));
            final Available candidate = parseRelease(release, metadata);
            if (candidate.versionCode > BuildConfig.VERSION_CODE
                    && (newest == null || candidate.versionCode > newest.versionCode)) {
                newest = candidate;
            }
        }
        return newest;
    }

    /** Package-private for deterministic tests without network or Android state. */
    static Available parseRelease(final JSONObject release, final JSONObject metadata)
            throws IOException, JSONException {
        final String tag = release.getString("tag_name");
        if (release.optBoolean("draft", false)
                || !tag.matches("knowledge-update-[0-9]+-[0-9a-f]{10}")) {
            throw new IOException("Not a signed DPKS update release");
        }
        if (!FORMAT.equals(metadata.getString("format"))
                || !PACKAGE_ID.equals(metadata.getString("packageId"))) {
            throw new IOException("Wrong release manifest format or package");
        }
        final int code = metadata.getInt("versionCode");
        final String version = metadata.getString("versionName");
        final String apk = metadata.getString("apk");
        final String sha = metadata.getString("sha256");
        final long bytes = metadata.getLong("bytes");
        final String commit = metadata.getString("commit");
        if (code <= 0 || !version.matches("[A-Za-z0-9._-]{1,70}")
                || !apk.matches("dpks-[0-9]+-signed\\.apk")
                || !sha.matches("[0-9a-f]{64}") || bytes < 1024
                || bytes > MAX_APK_BYTES || !commit.matches("[0-9a-f]{40}")
                || !commit.substring(0, 10).equals(tag.substring(tag.lastIndexOf('-') + 1))) {
            throw new IOException("Invalid DPKS update metadata");
        }
        final String target = release.optString("target_commitish", "");
        if (target.matches("[0-9a-f]{40}") && !target.equals(commit)) {
            throw new IOException("Release commit does not match signed APK manifest");
        }
        final JSONArray assets = release.getJSONArray("assets");
        JSONObject apkAsset = null;
        boolean checksumSidecar = false;
        for (int i = 0; i < assets.length(); i++) {
            final JSONObject asset = assets.getJSONObject(i);
            final String name = asset.getString("name");
            if (apk.equals(name)) {
                if (apkAsset != null) throw new IOException("Repeated update APK asset");
                apkAsset = asset;
            }
            if ((apk + ".sha256").equals(name)) checksumSidecar = true;
        }
        if (apkAsset == null || !checksumSidecar || apkAsset.getLong("size") != bytes) {
            throw new IOException("Missing signed APK, SHA-256 sidecar or size mismatch");
        }
        final String githubDigest = apkAsset.optString("digest", "");
        if (!githubDigest.isEmpty() && !githubDigest.equals("sha256:" + sha)) {
            throw new IOException("GitHub asset digest differs from manifest");
        }
        final String url = apkAsset.getString("browser_download_url");
        validateReleaseUrl(url, tag, apk);
        return new Available(tag, version, code, apk, url, sha, bytes,
                release.optBoolean("prerelease", false));
    }

    static void validateReleaseUrl(final String address, final String tag, final String name)
            throws IOException {
        final URL url = new URL(address);
        if (!"https".equalsIgnoreCase(url.getProtocol())
                || !"github.com".equalsIgnoreCase(url.getHost())
                || url.getUserInfo() != null || url.getPort() != -1
                || url.getQuery() != null || url.getRef() != null
                || !url.getPath().equals(DOWNLOAD_ROOT + tag + "/" + name)) {
            throw new IOException("Update must come from the DPKS GitHub release");
        }
    }

    public static File downloadAndVerify(final Context context, final Available available,
                                         final Progress progress) throws Exception {
        if (!isDpks()) throw new IOException("Updater is only available in DPKS");
        validateReleaseUrl(available.apkUrl, available.tag, available.apkName);
        final File dir = new File(context.getCacheDir(), "dpks-updates");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create update cache");
        final File target = File.createTempFile("dpks-update-", ".apk", dir);
        boolean complete = false;
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long written = 0;
            final HttpURLConnection connection = connect(available.apkUrl);
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(target)) {
                final byte[] buffer = new byte[BUFFER];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkCancelled();
                    if (count > available.bytes - written || count > MAX_APK_BYTES - written) {
                        throw new IOException("Update download exceeds release manifest size");
                    }
                    output.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    written += count;
                    if (progress != null) progress.onBytes(written, available.bytes);
                }
                output.getFD().sync();
            } finally {
                connection.disconnect();
            }
            if (written != available.bytes || !hex(digest.digest()).equals(available.sha256)) {
                throw new IOException("Downloaded APK failed SHA-256 verification");
            }
            verifyApk(context, target, available);
            complete = true;
            return target;
        } finally {
            if (!complete) target.delete(); // Only our fresh private cache file.
        }
    }

    private static void verifyApk(final Context context, final File apk,
                                  final Available available) throws Exception {
        final PackageManager pm = context.getPackageManager();
        final int flags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        final PackageInfo installed = pm.getPackageInfo(context.getPackageName(), flags);
        final PackageInfo incoming = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (incoming == null || !PACKAGE_ID.equals(incoming.packageName)
                || !PACKAGE_ID.equals(installed.packageName)
                || code(incoming) != available.versionCode
                || code(incoming) <= code(installed)) {
            throw new IOException("APK package or version is incompatible with this installation");
        }
        final Signature[] oldSignatures = signatures(installed);
        final Signature[] newSignatures = signatures(incoming);
        if (oldSignatures == null || newSignatures == null
                || oldSignatures.length == 0 || oldSignatures.length != newSignatures.length) {
            throw new IOException("Cannot verify APK signing certificate");
        }
        for (final Signature expected : oldSignatures) {
            boolean matching = false;
            for (final Signature incomingSignature : newSignatures) {
                if (expected.equals(incomingSignature)) { matching = true; break; }
            }
            if (!matching) throw new IOException("APK signed with a different certificate");
        }
    }

    private static long code(final PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static Signature[] signatures(final PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            return info.signingInfo.getApkContentsSigners();
        }
        return info.signatures;
    }

    private static byte[] readSmall(final String url, final int bound) throws IOException {
        final HttpURLConnection connection = connect(url);
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            final byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled();
                if (count > bound - output.size()) throw new IOException("GitHub response too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection connect(final String address) throws IOException {
        URL current = new URL(address);
        for (int redirects = 0; redirects <= 5; redirects++) {
            checkCancelled();
            if (!"https".equalsIgnoreCase(current.getProtocol())
                    || !allowedHost(current.getHost()) || current.getUserInfo() != null) {
                throw new IOException("Unsafe update URL");
            }
            final HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12_000);
            connection.setReadTimeout(30_000);
            connection.setRequestProperty("User-Agent", "DP-Knowledge-System-Android");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            final int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_OK) return connection;
            if (status == 301 || status == 302 || status == 303
                    || status == 307 || status == 308) {
                final String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null) throw new IOException("GitHub redirect has no location");
                current = new URL(current, location);
            } else {
                connection.disconnect();
                throw new IOException("GitHub update request failed with HTTP " + status);
            }
        }
        throw new IOException("Too many GitHub redirects");
    }

    private static boolean allowedHost(final String host) {
        final String h = host.toLowerCase(Locale.ROOT);
        return h.equals("github.com") || h.equals("api.github.com")
                || h.endsWith(".githubusercontent.com")
                || h.endsWith(".blob.core.windows.net");
    }

    private static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("Update operation cancelled");
        }
    }

    private static String hex(final byte[] bytes) {
        final char[] digits = "0123456789abcdef".toCharArray();
        final char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            out[i * 2] = digits[(bytes[i] >>> 4) & 15];
            out[i * 2 + 1] = digits[bytes[i] & 15];
        }
        return new String(out);
    }
}
