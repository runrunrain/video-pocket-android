package com.dot.videopocket;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure trust and ordering rules; no Android classes are needed to exercise them. */
final class UpdatePolicy {
    static final String OWNER = "runrunrain";
    static final String REPO = "video-pocket-android";
    static final String REPOSITORY = OWNER + "/" + REPO;
    static final String PACKAGE = "com.dot.videopocket.app";
    static final String API = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
    static final long MAX_APK_BYTES = 160L * 1024 * 1024;
    static final int MAX_META_BYTES = 8192;
    static final String APK_MIME = "application/vnd.android.package-archive";
    private static final Pattern TAG = Pattern.compile("v(?:0|[1-9][0-9]{0,8})[.](?:0|[1-9][0-9]{0,8})[.](?:0|[1-9][0-9]{0,8})");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern STAGED_FILE = Pattern.compile("update-[0-9a-f]{64}[.]apk");

    private UpdatePolicy() { }

    static boolean stableTag(String tag) { return tag != null && TAG.matcher(tag).matches(); }
    static boolean digest(String hash) { return hash != null && SHA.matcher(hash).matches(); }
    static boolean stagedFile(String filename) {
        return filename != null && STAGED_FILE.matcher(filename).matches();
    }
    static boolean isUpgrade(long currentCode, long candidateCode) {
        return currentCode > 0 && candidateCode > currentCode && candidateCode <= 2100000000L;
    }
    static String apkAsset(String tag) { return "VideoPocket-" + tag + ".apk"; }

    static String assetUrl(String tag, String asset) {
        if (!stableTag(tag) || !("update.json".equals(asset) || apkAsset(tag).equals(asset))) {
            throw new IllegalArgumentException("Invalid release asset");
        }
        return "https://github.com/" + REPOSITORY + "/releases/download/" + tag + "/" + asset;
    }
    static boolean allowedAssetUrl(String s, String tag, String asset) {
        return allowedInitial(s, tag, asset) || allowedCdn(s);
    }
    static boolean allowedInitial(String s, String tag, String asset) {
        try { return assetUrl(tag, asset).equals(s); } catch (IllegalArgumentException bad) { return false; }
    }
    static boolean allowedTransition(String from, String to, String tag, String asset) {
        return allowedAssetUrl(from, tag, asset) && allowedCdn(to);
    }
    private static boolean allowedCdn(String s) {
        if (s == null || s.length() > 8192) return false;
        try {
            URI u = new URI(s);
            String h = u.getHost();
            if (!"https".equals(u.getScheme()) || h == null || u.getPort() != -1 ||
                u.getRawUserInfo() != null || u.getRawFragment() != null) return false;
            String host = h.toLowerCase(Locale.ROOT);
            String path = u.getRawPath();
            return ("release-assets.githubusercontent.com".equals(host) || "objects.githubusercontent.com".equals(host))
                && path != null && path.startsWith("/github-production-release-asset");
        } catch (java.net.URISyntaxException | IllegalArgumentException bad) {
            return false;
        }
    }
    static int compareStable(String left, String right) {
        if (!stableTag(left) || !stableTag(right)) throw new IllegalArgumentException("Invalid tag");
        String[] a = left.substring(1).split("[.]"), b = right.substring(1).split("[.]");
        for (int i = 0; i < 3; i++) {
            int cmp = Integer.compare(Integer.parseInt(a[i]), Integer.parseInt(b[i]));
            if (cmp != 0) return cmp;
        }
        return 0;
    }
}
