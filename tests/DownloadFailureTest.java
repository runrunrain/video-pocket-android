package com.dot.videopocket;

import java.io.IOException;
import java.net.*;

final class DownloadFailureTest {
    static void check(String text,String expected){
        if(!text.contains(expected)||text.contains("secret"))throw new AssertionError(text);
    }
    public static void main(String[] args)throws Exception{
        check(DownloadFailure.describe(new UnknownHostException("secret")),"DNS");
        check(DownloadFailure.describe(new SocketTimeoutException("secret")),"超时");
        check(DownloadFailure.describe(new IOException("secret")),"失败");
        check(DownloadFailure.describe(new HlsCache.TooLarge()),"缓存上限");
        check(DownloadFailure.http(302),"重定向");
        check(DownloadFailure.http(401),"身份验证");
        check(DownloadFailure.http(404),"404");
        check(DownloadFailure.http(429),"并发");
        URI u=URI.create("https://example.org/playlist.m3u8?key=secret");
        try{ClearHls.variants(u,"<html>secret</html>");throw new AssertionError();}
        catch(DownloadFailure e){check(e.getMessage(),"#EXTM3U");}
        try{ClearHls.variants(u,"#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"secret\"\n");throw new AssertionError();}
        catch(DownloadFailure e){check(e.getMessage(),"密钥");}
        System.out.println("Download failure diagnostics passed");
    }
}
