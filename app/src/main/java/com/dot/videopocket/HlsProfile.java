package com.dot.videopocket;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * How the HLS transport presents itself to a server: the request header set and its order, connection
 * reuse, TLS protocol and cipher suite selection, request think time and segment pacing. A profile only
 * changes what the server sees; it never changes which resources are fetched or how they are validated.
 */
final class HlsProfile {
    enum Id {
        FULL("完全伪装（默认）","Chrome 安卓 · 完整头、连接复用、会话 Cookie、调度延迟、按缓冲节奏"),
        APP("应用标识","VideoPocket-Android-HLS · 全速下载，不带 Cookie"),
        EXO_PLAYER("ExoPlayer 播放器","Android 媒体库请求头 · 按缓冲节奏，不带 Cookie"),
        CHROME_DESKTOP("Chrome 桌面版","hls.js 请求头 · 按缓冲节奏，不带 Cookie"),
        CHROME_ANDROID("Chrome 安卓版","hls.js 请求头 · 按缓冲节奏，不带 Cookie"),
        SAFARI_IOS("Safari iOS","原生 HLS 媒体请求 · 按缓冲节奏，不带 Cookie");
        final String label,detail;
        Id(String label,String detail){this.label=label;this.detail=detail;}
    }
    enum Pacing { BURST, BUFFERED }

    /** Browsers also list br and zstd; this client only decodes gzip and deflate, so it must not claim them. */
    static final String BROWSER_ENCODING="gzip, deflate";
    /** Chrome's ClientHello preference order. Names a platform lacks are skipped when applied. */
    static final String[] CHROME_SUITES={
        "TLS_AES_128_GCM_SHA256","TLS_AES_256_GCM_SHA384","TLS_CHACHA20_POLY1305_SHA256",
        "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256","TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
        "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384","TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384",
        "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256","TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256",
        "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA","TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA",
        "TLS_RSA_WITH_AES_128_GCM_SHA256","TLS_RSA_WITH_AES_256_GCM_SHA384",
        "TLS_RSA_WITH_AES_128_CBC_SHA","TLS_RSA_WITH_AES_256_CBC_SHA"};
    static final String[] CHROME_PROTOCOLS={"TLSv1.3","TLSv1.2"};
    /** Think time between a player's steps, in milliseconds: playlist hops, first media request, buffer-fill gaps. */
    static final long HOP_MIN=20,HOP_MAX=80,STARTUP_MIN=60,STARTUP_MAX=240,GAP_MIN=5,GAP_MAX=30;

    static final HlsProfile APP=new HlsProfile(Id.APP,"VideoPocket-Android-HLS",Pacing.BURST,0,false,false,false,false,false,
        null,null,null,null,null,false,false,false);
    static final HlsProfile EXO_PLAYER=new HlsProfile(Id.EXO_PLAYER,
        "ExoPlayerLib/2.19.1 (Linux;Android 14) Pixel 8 Build/UQ1A.240205.004",
        Pacing.BUFFERED,50,true,false,false,false,false,"gzip",null,null,null,null,false,false,false);
    static final HlsProfile CHROME_DESKTOP=cors(Id.CHROME_DESKTOP,
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        "zh-CN,zh;q=0.9,en;q=0.8","\"Chromium\";v=\"124\", \"Google Chrome\";v=\"124\", \"Not-A.Brand\";v=\"99\"","?0","\"Windows\"");
    static final HlsProfile CHROME_ANDROID=cors(Id.CHROME_ANDROID,
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36",
        "zh-CN,zh;q=0.9,en;q=0.8","\"Chromium\";v=\"124\", \"Google Chrome\";v=\"124\", \"Not-A.Brand\";v=\"99\"","?1","\"Android\"");
    static final HlsProfile SAFARI_IOS=new HlsProfile(Id.SAFARI_IOS,
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1",
        Pacing.BUFFERED,20,true,true,true,false,false,BROWSER_ENCODING,"zh-CN,zh-Hans;q=0.9",null,null,null,false,false,false);
    /** The most coherent identity on this device: an Android browser whose TLS stack, UA platform and client hints agree. */
    static final HlsProfile FULL=new HlsProfile(Id.FULL,CHROME_ANDROID.userAgent,Pacing.BUFFERED,30,true,true,false,true,true,
        BROWSER_ENCODING,CHROME_ANDROID.acceptLanguage,CHROME_ANDROID.clientHints,CHROME_ANDROID.mobileHint,
        CHROME_ANDROID.platformHint,true,true,true);

    final Id id;
    final String userAgent;
    final Pacing pacing;
    /** Seconds of media a player keeps buffered ahead before it throttles to playback speed. */
    final double bufferSeconds;
    /** Return a finished connection to the pool instead of closing it after every resource. */
    final boolean keepAlive;
    /** Browser-shaped requests: Accept, Accept-Language and Sec-Fetch-* headers. */
    final boolean browser;
    /** A native {@code <video>} load: Range on media, Sec-Fetch-Dest: video, Sec-Fetch-Mode: no-cors, and a two-byte probe. */
    final boolean nativeMedia;
    /** hls.js style CORS requests send Origin off-origin and declare Sec-Fetch-Mode: cors. */
    final boolean cors;
    /** Apply the Chrome protocol and cipher suite order to every TLS socket. */
    final boolean chromeTls;
    /** null keeps the legacy gzip-playlist / identity-segment pair. */
    final String acceptEncoding,acceptLanguage,clientHints,mobileHint,platformHint;
    final double jitter;
    /** Attach the web session's cookies for each requested URL, as the browser itself would. */
    final boolean cookies;
    /** Random think time between playlist hops, before the first media request and between buffer-fill requests. */
    final boolean thinkTime;
    /** Under the default strict-origin-when-cross-origin policy a same-origin request carries the full page URL. */
    final boolean fullReferer;

    private HlsProfile(Id id,String userAgent,Pacing pacing,double bufferSeconds,boolean keepAlive,boolean browser,
                       boolean nativeMedia,boolean cors,boolean chromeTls,String acceptEncoding,String acceptLanguage,
                       String clientHints,String mobileHint,String platformHint,boolean cookies,boolean thinkTime,
                       boolean fullReferer){
        this.id=id;this.userAgent=userAgent;this.pacing=pacing;this.bufferSeconds=bufferSeconds;this.keepAlive=keepAlive;
        this.browser=browser;this.nativeMedia=nativeMedia;this.cors=cors;this.chromeTls=chromeTls;
        this.acceptEncoding=acceptEncoding;this.acceptLanguage=acceptLanguage;this.clientHints=clientHints;
        this.mobileHint=mobileHint;this.platformHint=platformHint;jitter=pacing==Pacing.BUFFERED?0.1:0;
        this.cookies=cookies;this.thinkTime=thinkTime;this.fullReferer=fullReferer;
    }
    private static HlsProfile cors(Id id,String agent,String language,String hints,String mobile,String platform){
        return new HlsProfile(id,agent,Pacing.BUFFERED,30,true,true,false,true,true,BROWSER_ENCODING,language,hints,mobile,platform,
            false,false,false);
    }

    /** The same profile with a different buffer target. Pacing tests use it to keep waits short. */
    HlsProfile withBufferSeconds(double seconds){
        return new HlsProfile(id,userAgent,pacing,seconds,keepAlive,browser,nativeMedia,cors,chromeTls,acceptEncoding,
            acceptLanguage,clientHints,mobileHint,platformHint,cookies,thinkTime,fullReferer);
    }

    static HlsProfile parse(String name){
        if(name!=null)for(Id id:Id.values())if(id.name().equals(name))return of(id);
        return FULL;
    }
    static HlsProfile of(Id id){
        switch(id){
            case APP:return APP;
            case EXO_PLAYER:return EXO_PLAYER;
            case CHROME_DESKTOP:return CHROME_DESKTOP;
            case CHROME_ANDROID:return CHROME_ANDROID;
            case SAFARI_IOS:return SAFARI_IOS;
            default:return FULL;
        }
    }

    /** The Range a profile requests on its own; a probe may override it with {@code bytes=0-1}. */
    String range(boolean playlist){return nativeMedia&&!playlist?"bytes=0-":null;}
    /** Native media stacks test the first media resource with a two-byte range before loading it. */
    boolean probesFirstMedia(){return nativeMedia;}

    /** Think time before a playlist request, before the first media request and between two buffer-fill requests. */
    long hopDelayMillis(Random random){return thinkTime?between(HOP_MIN,HOP_MAX,random):0;}
    long startupDelayMillis(Random random){return thinkTime?between(STARTUP_MIN,STARTUP_MAX,random):0;}
    long gapDelayMillis(Random random){return thinkTime?between(GAP_MIN,GAP_MAX,random):0;}
    private static long between(long min,long max,Random random){return min+(long)((max-min)*random.nextDouble());}

    /**
     * Ordered request headers for one resource. {@code cookie} is whatever the session holds for
     * {@code target}; the Referer is the page URL only when the page and resource share an origin.
     */
    List<String[]> headers(URI target,String page,String origin,boolean playlist,String range,String cookie){
        List<String[]> out=new ArrayList<>();
        if(range!=null)out.add(new String[]{"Range",range});
        out.add(new String[]{"User-Agent",userAgent});
        if(!browser){
            out.add(new String[]{"Accept-Encoding",acceptEncoding!=null?acceptEncoding:playlist?"gzip":"identity"});
            if(origin!=null)out.add(new String[]{"Referer",origin});
            return out;
        }
        String site=fetchSite(target,origin);
        // strict-origin-when-cross-origin: the full page URL, minus any fragment, only for same-origin requests.
        String referer=fullReferer&&page!=null&&site.equals("same-origin")?(page.indexOf('#')<0?page:page.substring(0,page.indexOf('#'))):origin;
        out.add(new String[]{"Accept","*/*"});
        out.add(new String[]{"Accept-Language",acceptLanguage});
        out.add(new String[]{"Sec-Fetch-Site",site});
        out.add(new String[]{"Sec-Fetch-Mode",nativeMedia?"no-cors":"cors"});
        out.add(new String[]{"Sec-Fetch-Dest",nativeMedia?"video":"empty"});
        if(referer!=null)out.add(new String[]{"Referer",referer});
        out.add(new String[]{"Accept-Encoding",acceptEncoding});
        if(cors&&origin!=null&&!site.equals("same-origin"))out.add(new String[]{"Origin",origin.substring(0,origin.length()-1)});
        if(cookies&&cookie!=null&&!cookie.isEmpty())out.add(new String[]{"Cookie",cookie});
        if(clientHints!=null){
            out.add(new String[]{"sec-ch-ua",clientHints});
            if(mobileHint!=null)out.add(new String[]{"sec-ch-ua-mobile",mobileHint});
            if(platformHint!=null)out.add(new String[]{"sec-ch-ua-platform",platformHint});
        }
        return out;
    }

    /** Equal hosts are same-origin; equal registrable domains (last two labels) are same-site; else cross-site. */
    static String fetchSite(URI target,String origin){
        if(origin==null)return "cross-site";
        String a=target.getHost(),b=URI.create(origin).getHost();
        if(a==null||b==null)return "cross-site";
        a=a.toLowerCase(Locale.ROOT);b=b.toLowerCase(Locale.ROOT);
        if(a.equals(b))return "same-origin";
        return siteKey(a).equals(siteKey(b))?"same-site":"cross-site";
    }
    private static String siteKey(String host){
        if(host.matches("[0-9.]+")||host.contains(":"))return host;
        String[] parts=host.split("\\.");
        return String.join(".",parts.length>2?Arrays.copyOfRange(parts,parts.length-2,parts.length):parts);
    }

    /**
     * Milliseconds to wait before segment {@code index}. A player that keeps {@code ahead} segments
     * buffered fetches the first {@code ahead} back to back, then one per played segment, with
     * {@link #jitter} relative noise so intervals never look machine-regular.
     */
    long waitMillis(int index,double[] durations,Random random){
        if(pacing!=Pacing.BUFFERED||index<=0||durations.length==0)return 0;
        double average=0;
        for(double d:durations)average+=d;
        average/=durations.length;
        int ahead=Math.max(1,(int)Math.round(bufferSeconds/Math.max(0.001,average)));
        if(index<ahead)return 0;
        double base=durations[Math.min(index-ahead,durations.length-1)];
        return (long)(base*1000*(1+jitter*(2*random.nextDouble()-1)));
    }

    /** A factory applying the Chrome protocol and cipher order to every socket; null keeps platform defaults. */
    SSLSocketFactory tls(){
        if(!chromeTls)return null;
        final SSLSocketFactory base;
        try{base=SSLContext.getDefault().getSocketFactory();}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException("Default TLS context unavailable",e);}
        return new SSLSocketFactory(){
            private Socket tune(Socket s){
                if(s instanceof SSLSocket){
                    SSLSocket ssl=(SSLSocket)s;
                    String[] protocols=retain(CHROME_PROTOCOLS,ssl.getSupportedProtocols());
                    String[] suites=retain(CHROME_SUITES,ssl.getSupportedCipherSuites());
                    if(protocols.length>0)ssl.setEnabledProtocols(protocols);
                    if(suites.length>0)ssl.setEnabledCipherSuites(suites);
                }
                return s;
            }
            @Override public Socket createSocket(Socket s,String host,int port,boolean close)throws IOException{return tune(base.createSocket(s,host,port,close));}
            @Override public Socket createSocket(String host,int port)throws IOException{return tune(base.createSocket(host,port));}
            @Override public Socket createSocket(String host,int port,InetAddress local,int localPort)throws IOException{return tune(base.createSocket(host,port,local,localPort));}
            @Override public Socket createSocket(InetAddress host,int port)throws IOException{return tune(base.createSocket(host,port));}
            @Override public Socket createSocket(InetAddress host,int port,InetAddress local,int localPort)throws IOException{return tune(base.createSocket(host,port,local,localPort));}
            @Override public Socket createSocket()throws IOException{return tune(base.createSocket());}
            @Override public String[] getDefaultCipherSuites(){return base.getDefaultCipherSuites();}
            @Override public String[] getSupportedCipherSuites(){return base.getSupportedCipherSuites();}
        };
    }
    /** Keeps the preferred order and drops names the platform does not support. */
    static String[] retain(String[] preferred,String[] supported){
        Set<String> ok=new HashSet<>(Arrays.asList(supported));
        List<String> out=new ArrayList<>();
        for(String p:preferred)if(ok.remove(p))out.add(p);
        return out.toArray(new String[0]);
    }
}
