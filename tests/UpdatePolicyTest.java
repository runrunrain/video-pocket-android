package com.dot.videopocket;

final class UpdatePolicyTest {
    private static int n;
    static void check(boolean outcome, String label) {
        if (!outcome) throw new AssertionError(label);
        n++;
    }
    public static void main(String[] args) {
        check(UpdateFailure.http(403, "0", null).getMessage().contains("频繁"), "rate limit");
        check(UpdateFailure.http(403, "1", null).getMessage().contains("拒绝"), "access denied");
        check(UpdateFailure.http(429, null, null).getMessage().contains("频繁"), "too many requests");
        check(UpdateFailure.http(404, null, null).getMessage().contains("404"), "missing release");
        check(UpdateFailure.describe(new java.net.SocketTimeoutException(), "").contains("超时"), "timeout");
        check(UpdateFailure.describe(new java.net.UnknownHostException(), "").contains("DNS"), "dns");
        check(UpdateFailure.describe(new javax.net.ssl.SSLException("secret"), "").contains("安全连接"), "tls");
        check(UpdateFailure.describe(new java.io.IOException("secret"), "fallback").equals("fallback"), "private details");
        for (String good : new String[]{"v0.2.0", "v1.0.0", "v10.99.100"}) {
            check(UpdatePolicy.stableTag(good), "accepted stable " + good);
        }
        for (String bad : new String[]{null, "v01.0.0", "0.2.0", "v1.0", "v1.0.0-beta", "v1.0.0+build", "v9999999999.1.0", "v1.0.0\n"}) {
            check(!UpdatePolicy.stableTag(bad), "rejected malformed " + bad);
        }
        check(UpdatePolicy.compareStable("v1.10.0", "v1.9.9") > 0, "numeric stable ordering");
        check(UpdatePolicy.compareStable("v2.0.0", "v2.0.0") == 0, "same stable version");
        check(UpdatePolicy.compareStable("v1.99.0", "v2.0.0") < 0, "older stable version");
        check(UpdatePolicy.isUpgrade(1, 2), "upgrade");
        check(!UpdatePolicy.isUpgrade(1, 1), "equal version code");
        check(!UpdatePolicy.isUpgrade(2, 1), "downgrade");
        check(!UpdatePolicy.isUpgrade(0, 1), "invalid installed code");
        check(!UpdatePolicy.isUpgrade(1, 2100000001L), "code bound");
        String tag = "v0.2.0", apk = "VideoPocket-v0.2.0.apk";
        String src = UpdatePolicy.assetUrl(tag, apk);
        check(src.equals("https://github.com/" + UpdatePolicy.REPOSITORY + "/releases/download/v0.2.0/VideoPocket-v0.2.0.apk"), "exact repository asset");
        check(UpdatePolicy.allowedInitial(src, tag, apk), "trusted initial link");
        check(UpdatePolicy.allowedInitial(UpdatePolicy.assetUrl(tag, "update.json"), tag, "update.json"), "trusted metadata link");
        check(!UpdatePolicy.allowedInitial(src.replace(UpdatePolicy.OWNER + "/", "evil/"), tag, apk), "foreign owner");
        check(!UpdatePolicy.allowedInitial(src.replace("v0.2.0", "v0.3.0"), tag, apk), "different release");
        check(!UpdatePolicy.allowedInitial(src + "?x=1", tag, apk), "unexpected initial query");
        check(!UpdatePolicy.allowedInitial(src.replace("https://", "http://"), tag, apk), "bad initial scheme");
        String cdn = "https://release-assets.githubusercontent.com/github-production-release-asset-2e65be/1234/hash?x=fictitious";
        String alt = cdn.replace("release-assets.", "objects.");
        check(UpdatePolicy.allowedTransition(src, cdn, tag, apk), "GitHub CDN redirect");
        check(UpdatePolicy.allowedTransition(cdn, alt, tag, apk), "known secondary CDN");
        check(!UpdatePolicy.allowedTransition(cdn, src, tag, apk), "no return from CDN to GitHub link");
        check(!UpdatePolicy.allowedTransition("https://evil.test/" , cdn, tag, apk), "untrusted source cannot enter trusted redirect");
        for (String evil : new String[]{null, cdn.replace("https:", "http:"), cdn.replace(".githubusercontent.com", ".githubusercontent.com.evil.test"), cdn.replace("release-assets.", "raw."), cdn.replace("release-assets.", "attacker@release-assets."), cdn.replace(".com/", ".com:444/"), cdn.replace("github-production-release-asset-2e65be", "assets"), cdn+"#fragment"}) {
            check(!UpdatePolicy.allowedTransition(src, evil, tag, apk), "reject noncanonical redirect " + evil);
        }
        String hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        check(UpdatePolicy.digest(hash), "lowercase digest");
        check(!UpdatePolicy.digest(hash.toUpperCase(java.util.Locale.ROOT)), "not canonical hex");
        check(!UpdatePolicy.digest(hash.substring(1)), "not 64 hex byte characters");
        check(UpdatePolicy.stagedFile("update-" + hash + ".apk"), "specific staged file");
        check(!UpdatePolicy.stagedFile("../update-" + hash + ".apk"), "not path traversal");
        check(!UpdatePolicy.stagedFile("download-42.part.apk"), "partial never grantable");
        check(!UpdatePolicy.stagedFile("secret.apk"), "no arbitrary APK path");
        System.out.println(n+" updater policy checks passed");
    }
}
