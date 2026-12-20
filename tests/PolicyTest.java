package com.dot.videopocket;

public final class PolicyTest {
    static int passed;
    static void check(boolean expected,boolean actual,String name) {
        if (expected!=actual)throw new AssertionError(name+" expected "+expected+", got "+actual);
        passed++;
    }
    public static void main(String[] args){
        for (String valid : new String[]{"https://example.org/","https://videos.example.org:443/a","HTTPS://example.org"})
            check(true,Policy.https(valid)!=null,valid);
        for (String invalid : new String[]{null,"http://example.org","https://user@example.org","https://127.0.0.1","https://example.org:8080","https://localhost","https://example.org.","javascript:alert(1)","file:///tmp/foo","https://example.org\\@evil.org","https://a..org"})
            check(false,Policy.https(invalid)!=null,invalid);
        check(true,Policy.within("player.example.org","example.org"),"subdomain");
        check(false,Policy.within("example.org.evil.org","example.org"),"suffix impersonation");
        check(false,Policy.within("evil-example.org","example.org"),"no label match");
        check(true,Policy.isAd("Ads.DoubleClick.Net"),"ad domain");
        check(false,Policy.isAd("notdoubleclick.net"),"no ad false positive");
        check(true,Policy.isDirectVideo(Policy.https("https://example.org/watch/720.MP4?x=3"),null),"selected quality from explicit file");
        check(true,Policy.isDirectVideo(Policy.https("https://example.org/file"),"video/webm; charset=binary"),"typed official file");
        check(false,Policy.isDirectVideo(Policy.https("https://example.org/a.m3u8"),"application/vnd.apple.mpegurl"),"no stream extraction");
        check(false,Policy.isDirectVideo(Policy.https("https://example.org/watch"),"text/html"),"not a video");
        check(false,Policy.isDirectVideo(Policy.https("https://ads.doubleclick.net/a.mp4"),"video/mp4"),"not an ad file");
        check(true,Policy.safeName(Policy.https("https://example.org/%E8%A7%86%E9%A2%91.webm"),null).equals("__.webm"),"sanitize filename");
        System.out.println(passed+" policy checks passed");
    }
}
