package com.dot.videopocket;

import java.net.URI;

/** Pure URL and source trust checks, plus the actual script consumed by the optional Node fixture. */
public final class BrowserActionsTest {
    private static int checks;
    public static void main(String[] args) {
        if (args.length == 1 && "--emit-offline-script".equals(args[0])) {
            System.out.print(OfflinePageProtocol.script("https://example.org","https://example.org/api/offline/42","qa-ticket"));
            return;
        }
        if (args.length == 1 && "--emit-script".equals(args[0])) {
            System.out.print(BrowserActionPolicy.inspectScript(0.25f, 0.5f));
            return;
        }
        if (args.length == 1 && "--emit-page-script".equals(args[0])) {
            System.out.print(BrowserActionPolicy.inspectScript(-1f, -1f));
            return;
        }
        URL("https://example.org/", "HTTPS://EXAMPLE.ORG:443");
        URL("https://example.org/a%2Fb?q=%2f#tab", "HTTPS://EXAMPLE.ORG:443/a%2Fb?q=%2f#tab");
        URL("https://example.org/collection?item=123", "https://example.org/collection?item=123");
        URL(null, "https://user@example.org/");
        URL(null, "https://ads.doubleclick.net/watch");
        URL(null, "http://example.org/");
        URL(null, "javascript:alert(1)");
        URL(null, null);
        media("video/mp4", "https://example.org/movie.mp4?exp=100", "");
        media("video/mp4", "HTTPS://example.org/download/360p.mp4?file=%2F", "application/octet-stream");
        media("video/webm", "https://example.org/download/720p.WEBM", "Application/Octet-Stream");
        media(null, "https://example.org/media", "application/octet-stream");
        media("video/webm", "https://cdn.example.org/series/file.WEBM#t=10", "");
        media("video/mp4", "https://example.org/media/123?auth=temporary", "video/mp4; codecs=avc1");
        media("video/webm", "https://example.org/public/media?id=42", " Video/WebM ");
        media(null, "https://example.org/media", "");
        media(null, "https://example.org/media.m3u8", "video/mp4");
        media(null, "https://example.org/media.mpd", "video/mp4");
        media(null, "https://example.org/media.m4s", "video/mp4");
        media(null, "https://example.org/media", "application/x-mpegURL");
        media(null, "https://example.org/video.mp4", "application/vnd.apple.mpegurl");
        media(null, "https://example.org/video.mp4", "video/webm");
        media(null, "https://example.org/login", "text/html");
        media(null, "https://ad.doubleclick.net/example.mp4", "video/mp4");
        media(null, "blob:https://example.org/video.mp4", "video/mp4");
        media(null, "http://example.org/example.mp4", "video/mp4");
        media(null, "https://example.org:8888/example.mp4", "video/mp4");
        media(null, "file:///video.mp4", "video/mp4");
        eq("https://example.org/video.mp4?t=2", BrowserActionPolicy.media("https://example.org/video.mp4?t=2#t=3", "").toString());
        eq("https://example.org/a%2Fb.mp4?value=%2f", BrowserActionPolicy.media("HTTPS://example.org/a%2Fb.mp4?value=%2f", "").toString());
        eq(URI.create("https://example.org/public/a.m3u8?q=%2f"),
            BrowserActionPolicy.playlist("HTTPS://example.org/public/a.m3u8?q=%2f#position",""));
        eq(URI.create("https://example.org/public/index"),
            BrowserActionPolicy.playlist("https://example.org/public/index","application/x-mpegurl"));
        eq(null,BrowserActionPolicy.playlist("https://example.org/public/video.mpd","application/dash+xml"));
        eq(null,BrowserActionPolicy.playlist("blob:https://example.org/public/index","application/x-mpegurl"));
        eq(null,BrowserActionPolicy.playlist("https://ads.doubleclick.net/ad.m3u8",""));
        eq("你好 720p", BrowserActionPolicy.label("  你好\n\u202e720p "));
        eq("", BrowserActionPolicy.label(null));
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 100; i++) longName.append("🎬");
        String clean = BrowserActionPolicy.label(longName.toString());
        eq(80, clean.codePointCount(0, clean.length()));
        eq("null", BrowserActionPolicy.inspectScript(Float.NaN, 0.2f));
        eq("null", BrowserActionPolicy.inspectScript(1.2f, 0.2f));
        eq("null", BrowserActionPolicy.inspectScript(0.5f, -0.1f));
        eq("null", BrowserActionPolicy.inspectScript(-0.5f, 0.5f));
        eq("null", BrowserActionPolicy.inspectScript(Float.NEGATIVE_INFINITY, 0.5f));
        String page = BrowserActionPolicy.inspectScript(-1f, -1f);
        ok(!page.contains("elementFromPoint") && !page.contains("visualViewport"), "page-wide script has no hit testing");
        ok(page.contains("flashvars_") && page.contains("document.querySelectorAll('video')"), "page-wide script uses the player and its definitions");
        String js = BrowserActionPolicy.inspectScript(0.25f, 0.5f);
        ok(js.contains("document.elementFromPoint"), "localized hit testing");
        ok(js.indexOf("add(v.currentSrc") < js.indexOf("all.forEach"), "actual selected source first");
        ok(!js.contains("fetch(") && !js.contains("XMLHttpRequest") && !js.contains("contentWindow"), "no network probes or iframe traversal");
        ok(js.contains("flashvars_") && js.contains("mediaDefinitions"), "reads the player definitions the page already loaded");
        ok(js.contains("og:title"), "page title for the catalog");
        ok(js.contains("document.querySelectorAll('video')"), "falls back to the visible player");
        System.out.println(checks + " browser action checks passed");
    }
    private static void URL(String want, String raw) { eq(want, BrowserActionPolicy.bookmarkUrl(raw)); }
    private static void media(String mime, String url, String declared) {
        URI chosen = BrowserActionPolicy.media(url, declared);
        eq(mime, chosen == null ? null : BrowserActionPolicy.format(chosen, declared));
    }
    private static void eq(Object want, Object got) {
        ok(java.util.Objects.equals(want, got), "expected=" + want + ", got=" + got);
    }
    private static void ok(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
}
