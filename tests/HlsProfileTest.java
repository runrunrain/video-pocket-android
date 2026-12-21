package com.dot.videopocket;

import java.io.*;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public final class HlsProfileTest {
    private static int count;
    private static void check(boolean ok,String reason){count++;if(!ok)throw new AssertionError(reason);}
    private static String header(List<String[]> headers,String name){
        for(String[] h:headers)if(h[0].equalsIgnoreCase(name))return h[1];
        return null;
    }
    private static List<String> names(List<String[]> headers){List<String> out=new ArrayList<>();for(String[] h:headers)out.add(h[0]);return out;}

    public static void main(String[] args)throws Exception{
        URI cdn=URI.create("https://cdn.example.net/hls/seg-1.ts"),same=URI.create("https://site.example.org/seg.ts"),
            sibling=URI.create("https://www.site.example.org/seg.ts");
        String origin="https://site.example.org/",page="https://site.example.org/watch?episode=7#t=30s";

        // Same-origin, same-site and cross-site must agree with the Referer and Origin the server also sees.
        check(HlsProfile.fetchSite(cdn,origin).equals("cross-site"),"cdn is cross-site");
        check(HlsProfile.fetchSite(same,origin).equals("same-origin"),"same host is same-origin");
        check(HlsProfile.fetchSite(sibling,origin).equals("same-site"),"sibling subdomain is same-site");
        check(HlsProfile.fetchSite(URI.create("https://1.2.3.4/x.ts"),"https://1.2.3.5/").equals("cross-site"),"IP literals compare whole");
        check(HlsProfile.fetchSite(cdn,null).equals("cross-site"),"no origin is cross-site");

        // The default: an Android browser whose UA platform, client hints and TLS stack agree with the device.
        HlsProfile full=HlsProfile.FULL;
        check(HlsProfile.parse(null)==full&&HlsProfile.parse("bogus")==full&&HlsProfile.parse("FULL")==full,"full disguise is the default");
        check(full.id==HlsProfile.Id.FULL&&HlsProfile.Id.values()[0]==HlsProfile.Id.FULL,"listed first");
        check(full.cookies&&full.thinkTime&&full.fullReferer&&full.keepAlive&&full.cors&&full.chromeTls,"full layers");
        check(full.userAgent.equals(HlsProfile.CHROME_ANDROID.userAgent)&&full.pacing==HlsProfile.Pacing.BUFFERED&&full.bufferSeconds==30,
            "built on the Android Chrome identity");
        List<String[]> h=full.headers(cdn,page,origin,false,null,"sid=abc; _ga=1");
        check(names(h).equals(Arrays.asList("User-Agent","Accept","Accept-Language","Sec-Fetch-Site","Sec-Fetch-Mode","Sec-Fetch-Dest",
            "Referer","Accept-Encoding","Origin","Cookie","sec-ch-ua","sec-ch-ua-mobile","sec-ch-ua-platform")),"full header order "+names(h));
        check("sid=abc; _ga=1".equals(header(h,"Cookie")),"session cookies attach");
        check(origin.equals(header(h,"Referer"))&&"https://site.example.org".equals(header(h,"Origin")),"cross-origin keeps origin-only referer");
        check(header(h,"User-Agent").contains("Android 14")&&"\"Android\"".equals(header(h,"sec-ch-ua-platform"))
            &&"?1".equals(header(h,"sec-ch-ua-mobile")),"platform hints agree with the device");
        check("gzip, deflate".equals(header(h,"Accept-Encoding"))&&header(h,"Range")==null&&header(h,"Authorization")==null,
            "no br, no range, no credentials");
        check(header(full.headers(cdn,page,origin,false,null,null),"Cookie")==null,"no session, no cookie header");
        check(header(full.headers(cdn,page,origin,false,null,""),"Cookie")==null,"empty session, no cookie header");
        // Default referrer policy: same-origin requests carry the full page URL, without the fragment.
        h=full.headers(same,page,origin,true,null,"sid=abc");
        check("https://site.example.org/watch?episode=7".equals(header(h,"Referer"))&&header(h,"Origin")==null
            &&"same-origin".equals(header(h,"Sec-Fetch-Site")),"same-origin full referer without fragment");
        check(header(full.headers(same,null,origin,true,null,null),"Referer").equals(origin),"without a page the origin is used");
        h=full.headers(sibling,page,origin,true,null,null);
        check(origin.equals(header(h,"Referer"))&&header(h,"Origin")!=null&&"same-site".equals(header(h,"Sec-Fetch-Site")),
            "same-site still sends origin-only referer and Origin");
        // Think time exists only for the default profile and stays inside its bounds.
        Random r=new Random(3);
        long hop=full.hopDelayMillis(r),startup=full.startupDelayMillis(r),gap=full.gapDelayMillis(r);
        check(hop>=HlsProfile.HOP_MIN&&hop<HlsProfile.HOP_MAX,"hop think time "+hop);
        check(startup>=HlsProfile.STARTUP_MIN&&startup<HlsProfile.STARTUP_MAX,"startup think time "+startup);
        check(gap>=HlsProfile.GAP_MIN&&gap<HlsProfile.GAP_MAX,"gap think time "+gap);
        check(full.withBufferSeconds(2).cookies&&full.withBufferSeconds(2).thinkTime&&full.withBufferSeconds(2).fullReferer
            &&full.withBufferSeconds(2).bufferSeconds==2,"copies keep the full layers");
        for(int i=0;i<300;i++){
            check(full.hopDelayMillis(r)>=HlsProfile.HOP_MIN&&full.hopDelayMillis(r)<HlsProfile.HOP_MAX,"hop bounds");
            check(full.startupDelayMillis(r)>=HlsProfile.STARTUP_MIN&&full.startupDelayMillis(r)<HlsProfile.STARTUP_MAX,"startup bounds");
            check(full.gapDelayMillis(r)>=HlsProfile.GAP_MIN&&full.gapDelayMillis(r)<HlsProfile.GAP_MAX,"gap bounds");
        }

        // hls.js in desktop Chrome, cross-origin segment
        HlsProfile chrome=HlsProfile.CHROME_DESKTOP;
        h=chrome.headers(cdn,null,origin,false,null,null);
        check(names(h).equals(Arrays.asList("User-Agent","Accept","Accept-Language","Sec-Fetch-Site","Sec-Fetch-Mode",
            "Sec-Fetch-Dest","Referer","Accept-Encoding","Origin","sec-ch-ua","sec-ch-ua-mobile","sec-ch-ua-platform")),
            "chrome header order "+names(h));
        check(header(h,"User-Agent").contains("Chrome/124")&&header(h,"User-Agent").contains("Windows NT 10.0"),"chrome identity");
        check("*/*".equals(header(h,"Accept")),"accept anything");
        check("cross-site".equals(header(h,"Sec-Fetch-Site"))&&"cors".equals(header(h,"Sec-Fetch-Mode"))
            &&"empty".equals(header(h,"Sec-Fetch-Dest")),"xhr fetch metadata");
        check(origin.equals(header(h,"Referer"))&&"https://site.example.org".equals(header(h,"Origin")),"referer and origin agree");
        check("gzip, deflate".equals(header(h,"Accept-Encoding"))&&header(h,"Accept-Language").startsWith("zh-CN"),"encodings and language");
        check("?0".equals(header(h,"sec-ch-ua-mobile"))&&"\"Windows\"".equals(header(h,"sec-ch-ua-platform")),"client hints");
        check(header(h,"Range")==null&&header(h,"Cookie")==null&&header(h,"Authorization")==null,"no range, cookies or credentials");
        check(header(chrome.headers(cdn,page,origin,false,null,"sid=abc"),"Cookie")==null,"plain browser profiles never carry cookies");
        check(!chrome.cookies&&!chrome.thinkTime&&!chrome.fullReferer&&chrome.hopDelayMillis(r)==0&&chrome.startupDelayMillis(r)==0
            &&chrome.gapDelayMillis(r)==0,"no think time outside the default");
        h=chrome.headers(same,page,origin,false,null,null);
        check(header(h,"Origin")==null&&"same-origin".equals(header(h,"Sec-Fetch-Site"))&&origin.equals(header(h,"Referer")),
            "plain chrome keeps origin-only referer even when given the page");
        h=chrome.headers(sibling,null,origin,true,null,null);
        check(header(h,"Origin")!=null&&"same-site".equals(header(h,"Sec-Fetch-Site")),"same-site still sends Origin");
        h=HlsProfile.CHROME_ANDROID.headers(cdn,null,origin,true,null,null);
        check(header(h,"User-Agent").contains("Android 14")&&"?1".equals(header(h,"sec-ch-ua-mobile"))
            &&"\"Android\"".equals(header(h,"sec-ch-ua-platform")),"android hints");
        check(header(h,"Range")==null,"no range on playlists");

        // Native iOS HLS: Range on media, no-cors metadata, two-byte probe first
        HlsProfile safari=HlsProfile.SAFARI_IOS;
        check("bytes=0-".equals(safari.range(false))&&safari.range(true)==null,"safari ranges media only");
        check(safari.probesFirstMedia()&&!chrome.probesFirstMedia()&&!HlsProfile.EXO_PLAYER.probesFirstMedia()&&!full.probesFirstMedia(),
            "only native media probes");
        h=safari.headers(cdn,null,origin,false,"bytes=0-1",null);
        check("Range".equals(h.get(0)[0])&&"bytes=0-1".equals(h.get(0)[1]),"probe range leads");
        check("video".equals(header(h,"Sec-Fetch-Dest"))&&"no-cors".equals(header(h,"Sec-Fetch-Mode")),"native media fetch metadata");
        check(header(h,"Origin")==null&&header(h,"sec-ch-ua")==null,"safari sends neither Origin nor client hints");
        check(header(h,"User-Agent").contains("iPhone")&&"zh-CN,zh-Hans;q=0.9".equals(header(h,"Accept-Language")),"safari identity");
        check(header(h,"Referer").equals(origin),"safari refers the page origin");

        // The legacy shape stays exactly as before, and ExoPlayer adds nothing a browser would send.
        h=HlsProfile.APP.headers(cdn,page,origin,true,null,"sid=abc");
        check(names(h).equals(Arrays.asList("User-Agent","Accept-Encoding","Referer"))&&"gzip".equals(header(h,"Accept-Encoding")),
            "app playlist shape "+names(h));
        check("identity".equals(header(HlsProfile.APP.headers(cdn,page,origin,false,null,null),"Accept-Encoding")),"app segment identity");
        check("VideoPocket-Android-HLS".equals(header(h,"User-Agent"))&&header(h,"Cookie")==null,"app identifier without cookies");
        h=HlsProfile.EXO_PLAYER.headers(cdn,page,origin,false,null,null);
        check(names(h).equals(Arrays.asList("User-Agent","Accept-Encoding","Referer"))&&header(h,"User-Agent").startsWith("ExoPlayerLib/")
            &&"gzip".equals(header(h,"Accept-Encoding")),"exoplayer shape");
        check(HlsProfile.APP.pacing==HlsProfile.Pacing.BURST&&!HlsProfile.APP.keepAlive&&HlsProfile.APP.tls()==null,"app defaults");
        check(HlsProfile.EXO_PLAYER.keepAlive&&HlsProfile.EXO_PLAYER.tls()==null,"exo keeps connections on platform TLS");
        check(chrome.keepAlive&&chrome.tls()!=null&&HlsProfile.CHROME_ANDROID.tls()!=null&&full.tls()!=null,
            "chrome profiles keep connections and retune TLS");
        check(safari.keepAlive&&safari.tls()==null,"safari keeps connections on platform TLS, since Apple's stack is not Chrome's");
        for(HlsProfile p:profiles()){
            check(header(p.headers(cdn,page,origin,true,null,null),"Cookie")==null&&header(p.headers(cdn,page,origin,true,null,null),"Authorization")==null,
                "no cookies or credentials without a session: "+p.id);
            check(header(p.headers(cdn,page,origin,false,p.range(false),null),"User-Agent")!=null,"every profile identifies itself: "+p.id);
        }

        // Pacing: fill the buffer back to back, then one request per played segment, with jitter.
        double[] flat={5,5,5,5,5,5,5,5,5,5};
        check(HlsProfile.APP.waitMillis(9,flat,new Random(1))==0,"burst never waits");
        int ahead=(int)Math.round(30/5.0);
        for(int i=0;i<10;i++){
            long wait=full.waitMillis(i,flat,new Random(i));
            if(i<ahead)check(wait==0,"prefetch segment "+i+" runs back to back");
            else check(wait>=4500&&wait<=5500,"steady state follows the played segment: "+wait);
        }
        double[] mixed={2,8,2,8,2,8,2,8,2,8,2,8};
        HlsProfile exo=HlsProfile.EXO_PLAYER;
        ahead=(int)Math.round(50/5.0);
        long first=exo.waitMillis(ahead,mixed,new Random(1)),second=exo.waitMillis(ahead+1,mixed,new Random(1));
        check(first>=1800&&first<=2200&&second>=7200&&second<=8800,"paced waits follow each played segment: "+first+"/"+second);
        long varied=0;Random r2=new Random(42);
        for(int i=0;i<200;i++)varied+=Math.abs(chrome.waitMillis(ahead+5,mixed,r2)-2000);
        check(varied>0,"intervals carry jitter");
        check(chrome.waitMillis(0,new double[0],r2)==0&&chrome.waitMillis(-1,mixed,r2)==0,"nothing to wait for");

        // TLS: Chrome's protocol and cipher order, limited to what the platform supports.
        SSLSocketFactory factory=full.tls();
        try(Socket s=factory.createSocket()){
            check(s instanceof SSLSocket,"tuned socket");
            SSLSocket ssl=(SSLSocket)s;
            check(Arrays.equals(ssl.getEnabledProtocols(),HlsProfile.retain(HlsProfile.CHROME_PROTOCOLS,ssl.getSupportedProtocols())),
                "protocols follow chrome order "+Arrays.toString(ssl.getEnabledProtocols()));
            String[] expected=HlsProfile.retain(HlsProfile.CHROME_SUITES,ssl.getSupportedCipherSuites());
            check(expected.length>0&&Arrays.equals(ssl.getEnabledCipherSuites(),expected),"cipher suites follow chrome order");
            check(expected[0].equals("TLS_AES_128_GCM_SHA256")&&expected[1].equals("TLS_AES_256_GCM_SHA384")
                &&expected[2].equals("TLS_CHACHA20_POLY1305_SHA256"),"TLS 1.3 suites lead");
        }
        check(Arrays.equals(HlsProfile.retain(new String[]{"b","x","a"},new String[]{"a","b","c"}),new String[]{"b","a"}),
            "retain keeps the preferred order and drops unknown names");

        // Deflate answers: zlib wrapped, raw, oversized and garbage.
        byte[] text=new byte[64*1024];Arrays.fill(text,(byte)'#');
        ByteArrayOutputStream zlib=new ByteArrayOutputStream();
        try(DeflaterOutputStream out=new DeflaterOutputStream(zlib)){out.write(text);}
        check(Arrays.equals(HlsCache.inflate(zlib.toByteArray(),1<<20),text),"zlib deflate");
        Deflater deflater=new Deflater();deflater.setInput(text);deflater.finish();
        ByteArrayOutputStream bare=new ByteArrayOutputStream();byte[] buf=new byte[1024];
        while(!deflater.finished()){int n=deflater.deflate(buf);bare.write(buf,0,n);}
        deflater.end();
        check(Arrays.equals(HlsCache.inflate(bare.toByteArray(),1<<20),text),"raw deflate");
        byte[] big=new byte[600*1024];Arrays.fill(big,(byte)'x');
        ByteArrayOutputStream bigZipped=new ByteArrayOutputStream();
        try(DeflaterOutputStream out=new DeflaterOutputStream(bigZipped)){out.write(big);}
        try{HlsCache.inflate(bigZipped.toByteArray(),512*1024);throw new AssertionError("unbounded inflate");}
        catch(DownloadFailure e){check(e.getMessage().contains("512 KiB"),e.getMessage());}
        try{HlsCache.inflate(new byte[]{1,2,3,4,5},1<<20);throw new AssertionError("garbage deflate");}
        catch(IOException expected){}

        check(HlsProfile.parse("SAFARI_IOS")==safari&&HlsProfile.parse("CHROME_DESKTOP")==chrome&&HlsProfile.parse("APP")==HlsProfile.APP,
            "names round trip");
        check(HlsProfile.Id.values().length==6,"six selectable profiles");
        System.out.println(count+" HLS client profile checks passed");
    }
    private static List<HlsProfile> profiles(){
        List<HlsProfile> out=new ArrayList<>();
        for(HlsProfile.Id id:HlsProfile.Id.values())out.add(HlsProfile.of(id));
        return out;
    }
}
