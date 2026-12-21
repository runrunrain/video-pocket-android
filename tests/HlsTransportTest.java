package com.dot.videopocket;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.Certificate;
import java.util.*;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

public final class HlsTransportTest {
    private static final URI ROOT=URI.create("https://video.example.org/master.m3u8");
    private static final String CDN="https://cdn.example.org/stream/";
    /** A CDN on an unrelated registrable domain, so Sec-Fetch-Site must read cross-site. */
    private static final String EDGE="https://media.example-cdn.net/";
    private static final String MASTER="#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\n";
    private static final String MEDIA="#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n#EXTINF:5,\nseg.ts?q=a%2Bb\n#EXT-X-ENDLIST\n";
    private static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}

    private static class Reply extends HttpsURLConnection {
        final int code;
        final byte[] body;
        final String location,encoding;
        boolean closed;
        Reply(String url,int code,String location,byte[] body,String encoding)throws IOException{
            super(new URL(url));this.code=code;this.location=location;this.body=body;this.encoding=encoding;
        }
        @Override public int getResponseCode()throws IOException{
            check(!getInstanceFollowRedirects(),"validate each redirect");
            check("VideoPocket-Android-HLS".equals(getRequestProperty("User-Agent")),"application identifier");
            check("https://site.example.org/".equals(getRequestProperty("Referer")),"origin only");
            check(getRequestProperty("Cookie")==null&&getRequestProperty("Authorization")==null,"no credentials");
            if(code==-1)throw new SocketTimeoutException();
            return code;
        }
        @Override public String getHeaderField(String key){return "Location".equals(key)?location:null;}
        @Override public String getContentEncoding(){return encoding;}
        @Override public long getContentLengthLong(){return body.length;}
        @Override public InputStream getInputStream(){return new ByteArrayInputStream(body);}
        @Override public void connect(){}
        @Override public void disconnect(){closed=true;}
        @Override public boolean usingProxy(){return false;}
        @Override public String getCipherSuite(){return null;}
        @Override public Certificate[] getLocalCertificates(){return null;}
        @Override public Certificate[] getServerCertificates(){return null;}
    }
    private final Queue<Reply> replies=new ArrayDeque<>();
    /** Records the properties the transport set, in call order, and answers from a script. */
    private static class Peer extends HttpsURLConnection {
        final int code;
        final byte[] body;
        final Map<String,String> response=new HashMap<>();
        final List<String> asked=new ArrayList<>();
        boolean closed;
        Peer(String url,int code,byte[] body,String... responseHeaders)throws IOException{
            super(new URL(url));this.code=code;this.body=body;
            for(int i=0;i<responseHeaders.length;i+=2)response.put(responseHeaders[i],responseHeaders[i+1]);
        }
        @Override public void setRequestProperty(String key,String value){asked.add(key);super.setRequestProperty(key,value);}
        @Override public int getResponseCode()throws IOException{if(code==-1)throw new SocketTimeoutException();return code;}
        @Override public String getHeaderField(String key){return response.get(key);}
        @Override public String getContentEncoding(){return response.get("Content-Encoding");}
        @Override public long getContentLengthLong(){return body.length;}
        @Override public InputStream getInputStream(){return new ByteArrayInputStream(body);}
        @Override public void connect(){}
        @Override public void disconnect(){closed=true;}
        @Override public boolean usingProxy(){return false;}
        @Override public String getCipherSuite(){return null;}
        @Override public Certificate[] getLocalCertificates(){return null;}
        @Override public Certificate[] getServerCertificates(){return null;}
    }
    private final List<Peer> seen=new ArrayList<>();
    private HlsCache scripted(HlsProfile profile,Queue<Peer> peers){
        return new HlsCache("https://site.example.org/watch",profile,uri->{
            Peer next=peers.remove();
            check(next.getURL().toString().equals(uri.toString()),"unexpected request "+uri);
            seen.add(next);return next;
        });
    }
    private static final String MEDIA_PLAIN=MEDIA.replace("seg.ts?q=a%2Bb","one.ts");
    private static byte[] transport(int packets){byte[] ts=new byte[188*packets];for(int i=0;i<ts.length;i+=188)ts[i]=0x47;return ts;}
    /** hls.js in Chrome: CORS headers, a deflate playlist, no Range, and the connection kept for the next resource. */
    private void chrome()throws IOException{
        Queue<Peer> peers=new ArrayDeque<>();
        HlsCache cache=scripted(HlsProfile.CHROME_DESKTOP,peers);
        ByteArrayOutputStream zipped=new ByteArrayOutputStream();
        try(DeflaterOutputStream out=new DeflaterOutputStream(zipped)){out.write(MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8));}
        peers.add(new Peer(EDGE+"media.m3u8",200,zipped.toByteArray(),"Content-Encoding","deflate"));
        HlsCache.Playlist media=cache.playlist(URI.create(EDGE+"media.m3u8"),Collections.emptySet(),()->false);
        check(media.plan.segments.size()==1&&media.plan.durations.length==1&&media.plan.durations[0]==5&&media.plan.durationSeconds==5,
            "deflate playlist parsed with per-segment durations");
        Peer playlist=seen.get(0);
        check("gzip, deflate".equals(playlist.getRequestProperty("Accept-Encoding")),"browser encodings");
        check("cross-site".equals(playlist.getRequestProperty("Sec-Fetch-Site"))&&"cors".equals(playlist.getRequestProperty("Sec-Fetch-Mode")),
            "fetch metadata matches the CDN host");
        check("https://site.example.org".equals(playlist.getRequestProperty("Origin"))&&"https://site.example.org/".equals(playlist.getRequestProperty("Referer")),
            "origin and referer");
        check(playlist.getRequestProperty("Range")==null&&playlist.getRequestProperty("Cookie")==null,"no range or cookie");
        check(!playlist.closed,"a consumed connection returns to the pool");
        byte[] ts=transport(2);
        Peer segment=new Peer(EDGE+"one.ts",200,ts);
        peers.add(segment);
        File file=File.createTempFile("hls-chrome-",".ts");
        try{
            cache.download(media.plan,file,ts.length,()->false,p->check(p==100,"progress"));
            check(Arrays.equals(ts,Files.readAllBytes(file.toPath())),"segment copied");
            check(!segment.closed&&!playlist.closed,"kept alive across resources");
            check("empty".equals(segment.getRequestProperty("Sec-Fetch-Dest"))&&"cors".equals(segment.getRequestProperty("Sec-Fetch-Mode"))
                &&"gzip, deflate".equals(segment.getRequestProperty("Accept-Encoding")),"segment request is xhr-shaped");
            check(segment.getRequestProperty("Referer").equals("https://site.example.org/"),"segment referer");
        }finally{Files.deleteIfExists(file.toPath());}
        check(peers.isEmpty(),"all replies consumed");
    }
    /** Safari: a two-byte Range probe, then a 206 for bytes=0-, with no-cors metadata and no Origin. */
    private void safari()throws IOException{
        seen.clear();
        Queue<Peer> peers=new ArrayDeque<>();
        HlsCache cache=scripted(HlsProfile.SAFARI_IOS,peers);
        peers.add(new Peer(EDGE+"media.m3u8",200,MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8)));
        HlsCache.Playlist media=cache.playlist(URI.create(EDGE+"media.m3u8"),Collections.emptySet(),()->false);
        byte[] ts=transport(2);
        peers.add(new Peer(EDGE+"one.ts",206,new byte[]{0x47,0x00},"Content-Range","bytes 0-1/376"));
        peers.add(new Peer(EDGE+"one.ts",206,ts,"Content-Range","bytes 0-375/376"));
        File file=File.createTempFile("hls-safari-",".ts");
        try{
            cache.download(media.plan,file,ts.length,()->false,p->{});
            check(Arrays.equals(ts,Files.readAllBytes(file.toPath())),"safari segment copied from the 206");
            check(seen.size()==3,"playlist, probe, then load");
            Peer probe=seen.get(1),load=seen.get(2);
            check("bytes=0-1".equals(probe.getRequestProperty("Range"))&&"video".equals(probe.getRequestProperty("Sec-Fetch-Dest"))
                &&"no-cors".equals(probe.getRequestProperty("Sec-Fetch-Mode")),"probe shape");
            check("bytes=0-".equals(load.getRequestProperty("Range")),"full range after the probe");
            check(probe.getRequestProperty("Origin")==null&&probe.getRequestProperty("sec-ch-ua")==null,"native media sends no Origin or hints");
            for(Peer p:seen)check(!p.closed,"safari keeps the connection: "+p.getURL());
        }finally{Files.deleteIfExists(file.toPath());}
        // A server that ignores Range does not serve native media the way Safari expects; fail closed either way.
        seen.clear();
        peers.add(new Peer(EDGE+"media.m3u8",200,MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8)));
        HlsCache retry=scripted(HlsProfile.SAFARI_IOS,peers);
        retry.playlist(URI.create(EDGE+"media.m3u8"),Collections.emptySet(),()->false);
        peers.add(new Peer(EDGE+"one.ts",200,ts));
        try{retry.download(media.plan,file,ts.length,()->false,p->{});throw new AssertionError("probe accepted 200");}
        catch(DownloadFailure e){check(e.getMessage().contains("HTTP 200"),e.getMessage());}
        seen.clear();
        peers.add(new Peer(EDGE+"media.m3u8",200,MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8)));
        HlsCache offset=scripted(HlsProfile.SAFARI_IOS,peers);
        offset.playlist(URI.create(EDGE+"media.m3u8"),Collections.emptySet(),()->false);
        peers.add(new Peer(EDGE+"one.ts",206,new byte[]{0x00,0x47},"Content-Range","bytes 5-6/376"));
        try{offset.download(media.plan,file,ts.length,()->false,p->{});throw new AssertionError("probe accepted an offset range");}
        catch(DownloadFailure e){check(e.getMessage().contains("206"),e.getMessage());}
        Files.deleteIfExists(file.toPath());
        // The legacy profile never asks for a range, so a partial answer is an error there too.
        Queue<Peer> app=new ArrayDeque<>();
        app.add(new Peer(EDGE+"media.m3u8",206,MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8),"Content-Range","bytes 0-99/100"));
        HlsCache legacy=new HlsCache("https://site.example.org/watch",uri->app.remove());
        try{legacy.playlist(URI.create(EDGE+"media.m3u8"),Collections.emptySet(),()->false);throw new AssertionError("accepted 206");}
        catch(DownloadFailure e){check(e.getMessage().contains("206"),e.getMessage());}
        System.out.println("HLS browser profiles: header sets, connection reuse, deflate, Range probe and 206 handling passed");
    }
    /** A buffered player fetches its first segments back to back, then one per played segment. */
    private void paced()throws IOException{
        StringBuilder text=new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n");
        for(int i=0;i<6;i++)text.append("#EXTINF:0.02,\nseg-").append(i).append(".ts\n");
        text.append("#EXT-X-ENDLIST\n");
        Queue<Peer> peers=new ArrayDeque<>();
        seen.clear();
        HlsCache cache=scripted(HlsProfile.CHROME_DESKTOP.withBufferSeconds(0.03),peers);
        peers.add(new Peer(EDGE+"media.m3u8",200,text.toString().getBytes(StandardCharsets.UTF_8)));
        HlsCache.Playlist media=cache.playlist(URI.create(EDGE+"media.m3u8"),Collections.emptySet(),()->false);
        check(media.plan.segments.size()==6&&media.plan.durations.length==6,"six segments with durations");
        List<Long> arrivals=new ArrayList<>();
        long[] start={0};
        byte[] ts=transport(1);
        for(int i=0;i<6;i++){
            final int index=i;
            peers.add(new Peer(EDGE+"seg-"+i+".ts",200,ts){
                @Override public InputStream getInputStream(){
                    if(start[0]==0)start[0]=System.nanoTime();
                    arrivals.add(System.nanoTime()-start[0]);return super.getInputStream();
                }
            });
        }
        File file=File.createTempFile("hls-paced-",".ts");
        try{
            long began=System.nanoTime();
            cache.download(media.plan,file,ts.length*6,()->false,p->{});
            long elapsed=System.nanoTime()-began;
            check(arrivals.size()==6&&Files.size(file.toPath())==ts.length*6,"all segments arrived");
            // Two segments fill the 30 ms buffer at once; the remaining four wait about 20 ms each, never less.
            check(arrivals.get(1)<TimeUnit.MILLISECONDS.toNanos(18),"buffer fill is back to back: "+arrivals.get(1));
            check(elapsed>=TimeUnit.MILLISECONDS.toNanos(4*18),"paced to playback speed: "+elapsed);
            check(elapsed<TimeUnit.MILLISECONDS.toNanos(4000),"did not hit the deadline");
        }finally{Files.deleteIfExists(file.toPath());}
        System.out.println("HLS paced download follows the buffer then the played segments ("+TimeUnit.NANOSECONDS.toMillis(arrivals.get(5))+" ms for six 20 ms segments)");
    }
    /** The default profile: an Android browser session, cookies resolved per effective URL, think time before and between requests. */
    private void full()throws IOException{
        String edge="https://media.example-cdn.net/",mirrored="https://media2.example-cdn.net/x/";
        Queue<Peer> peers=new ArrayDeque<>();seen.clear();
        Map<String,Integer> lookups=new HashMap<>();
        HlsCache.CookieSource session=uri->{
            lookups.merge(uri.getHost(),1,Integer::sum);
            return uri.getHost().startsWith("media2")?"sid=b2; consent=1":"sid=a1";
        };
        HlsCache cache=new HlsCache("https://site.example.org/watch?episode=7",HlsProfile.FULL,uri->{
            Peer next=peers.remove();
            check(next.getURL().toString().equals(uri.toString()),"unexpected request "+uri);
            seen.add(next);return next;
        },session);
        peers.add(new Peer(edge+"media.m3u8",302,new byte[0],"Location",mirrored+"media.m3u8"));
        peers.add(new Peer(mirrored+"media.m3u8",200,MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8)));
        long began=System.nanoTime();
        HlsCache.Playlist media=cache.playlist(URI.create(edge+"media.m3u8"),Collections.emptySet(),()->false);
        Peer redirect=seen.get(0),playlist=seen.get(1);
        check("sid=a1".equals(redirect.getRequestProperty("Cookie"))&&"sid=b2; consent=1".equals(playlist.getRequestProperty("Cookie")),
            "cookies follow the effective URL of each hop");
        check(redirect.getRequestProperty("User-Agent").contains("Android 14")&&"cross-site".equals(redirect.getRequestProperty("Sec-Fetch-Site"))
            &&"https://site.example.org/".equals(redirect.getRequestProperty("Referer"))&&"https://site.example.org".equals(redirect.getRequestProperty("Origin")),
            "android browser identity off-origin");
        check(!redirect.closed&&!playlist.closed,"drained redirect and playlist connections stay reusable");
        byte[] ts=transport(2);
        Peer segment=new Peer(mirrored+"one.ts",200,ts);
        peers.add(segment);
        File file=File.createTempFile("hls-full-",".ts");
        try{
            cache.download(media.plan,file,ts.length,()->false,p->{});
            check(Arrays.equals(ts,Files.readAllBytes(file.toPath())),"segment copied");
            check("sid=b2; consent=1".equals(segment.getRequestProperty("Cookie"))&&!segment.closed,
                "segment carries the session and keeps the connection");
            check(lookups.get("media.example-cdn.net")==1&&lookups.get("media2.example-cdn.net")==2,"one cookie lookup per request");
            check(System.nanoTime()-began>=TimeUnit.MILLISECONDS.toNanos(72),"playlist hop and startup think time elapsed");
        }finally{Files.deleteIfExists(file.toPath());}
        // The same page served from its own host receives the full page URL as Referer and still no Origin.
        Queue<Peer> own=new ArrayDeque<>();List<Peer> firstPartySeen=new ArrayList<>();
        own.add(new Peer("https://site.example.org/media.m3u8",200,MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8)));
        HlsCache firstParty=new HlsCache("https://site.example.org/watch?episode=7",HlsProfile.FULL,uri->{Peer p=own.remove();firstPartySeen.add(p);return p;},uri->"sid=a1");
        firstParty.playlist(URI.create("https://site.example.org/media.m3u8"),Collections.emptySet(),()->false);
        Peer local=firstPartySeen.get(0);
        check("https://site.example.org/watch?episode=7".equals(local.getRequestProperty("Referer"))&&local.getRequestProperty("Origin")==null
            &&"same-origin".equals(local.getRequestProperty("Sec-Fetch-Site"))&&"sid=a1".equals(local.getRequestProperty("Cookie")),
            "first-party requests carry the full page URL as referer");
        // Without a session the default profile sends the same browser request minus the Cookie header.
        Queue<Peer> none=new ArrayDeque<>();List<Peer> anonymous=new ArrayList<>();
        none.add(new Peer(edge+"media.m3u8",200,MEDIA_PLAIN.getBytes(StandardCharsets.UTF_8)));
        HlsCache signedOut=new HlsCache("https://site.example.org/watch",HlsProfile.FULL,uri->{Peer p=none.remove();anonymous.add(p);return p;},uri->null);
        signedOut.playlist(URI.create(edge+"media.m3u8"),Collections.emptySet(),()->false);
        check(anonymous.get(0).getRequestProperty("Cookie")==null&&anonymous.get(0).getRequestProperty("User-Agent").contains("Android 14"),
            "no session, no cookie, same identity");
        System.out.println("HLS full disguise: per-hop session cookies, drained redirects, think time and first-party referer passed");
    }
    private final HlsCache source=new HlsCache("https://site.example.org/play?private=123",uri->{
        Reply next=replies.remove();
        check(next.getURL().toString().equals(uri.toString()),"unexpected request "+uri);
        return next;
    });
    private void add(String url,int code,String target,String text)throws IOException{
        replies.add(new Reply(url,code,target,text.getBytes(StandardCharsets.UTF_8),null));
    }
    private void reject(int code,String target,String expected)throws IOException{
        add(ROOT.toString(),code,target,"");
        try{source.playlist(ROOT,Collections.emptySet(),()->false);throw new AssertionError("accepted "+code);}
        catch(DownloadFailure e){check(e.getMessage().contains(expected),e.getMessage());}
        check(replies.isEmpty(),"unconsumed response");
    }
    private void run()throws IOException{
        add(ROOT.toString(),302,CDN+"master.m3u8?key=x","");
        add(CDN+"master.m3u8?key=x",200,null,MASTER+"720/index.m3u8\n");
        add(CDN+"720/index.m3u8",-1,null,"");
        add(CDN+"720/index.m3u8",200,null,MASTER+"../final.m3u8\n");
        ByteArrayOutputStream zipped=new ByteArrayOutputStream();
        try(GZIPOutputStream out=new GZIPOutputStream(zipped)){out.write(MEDIA.getBytes(StandardCharsets.UTF_8));}
        replies.add(new Reply(CDN+"final.m3u8",200,null,zipped.toByteArray(),"gzip"));
        Set<URI> path=new HashSet<>();
        HlsCache.Playlist root=source.playlist(ROOT,path,()->false);
        path.add(root.url);
        HlsCache.Playlist child=source.playlist(root.variants.get(0).uri,path,()->false);
        path.add(child.url);
        HlsCache.Playlist media=source.playlist(child.variants.get(0).uri,path,()->false);
        check(media.plan.segments.size()==1,"TS playlist");
        String segment=CDN+"seg.ts?q=a%2Bb";
        add(segment,307,"files/one.ts","");
        add(CDN+"files/one.ts",503,null,"");
        byte[] ts=new byte[188*4];
        for(int i=0;i<ts.length;i+=188)ts[i]=0x47;
        Reply last=new Reply(CDN+"files/one.ts",200,null,ts,null);
        replies.add(last);
        File file=File.createTempFile("hls-transport-",".ts");
        try{
            source.download(media.plan,file,ts.length,()->false,p->check(p==100,"progress"));
            check(Arrays.equals(ts,Files.readAllBytes(file.toPath())),"single clean copy");
            check(last.closed&&replies.isEmpty(),"completion");
        }finally{Files.deleteIfExists(file.toPath());}
        reject(302,"http://cdn.example.org/unsafe","HTTPS");
        reject(302,"https://127.0.0.1/file","HTTPS");
        reject(302,ROOT.toString(),"循环");
        for(int status:new int[]{401,403,404,429})reject(status,null,"HTTP "+status);
        try{source.playlist(ROOT,Collections.singleton(ROOT),()->false);throw new AssertionError("cycle");}
        catch(DownloadFailure expected){check(expected.getMessage().contains("循环"),"cycle reason");}
        try{source.playlist(ROOT,path,()->true);throw new AssertionError("cancelled");}
        catch(InterruptedIOException expected){}
        System.out.println("HLS playlist, redirects, nested quality, gzip, retry, denial and cancellation passed");
    }
    private void resume()throws Exception{
        File folder=Files.createTempDirectory("vp-resume").toFile();
        File part=new File(folder,"a.part"),marker=new File(folder,"a.cursor"),job=new File(folder,"a.job");
        try{
            String page="https://site.example.org/watch";
            URI first=ROOT.resolve("first.ts"),second=ROOT.resolve("second.ts");
            byte[] bytes=transport(5);
            ClearHls.Plan plan=new ClearHls.Plan(null,ClearHls.TS,Arrays.asList(1d,1d),Arrays.asList(first,second));
            new PendingHls(ROOT,plan,"720p","demo",page,"episode","APP",bytes.length*2).save(job);
            HlsCache cache=new HlsCache(page,request->new Reply(request.toString(),200,null,bytes,null){
                @Override public InputStream getInputStream(){
                    return new ByteArrayInputStream(bytes,0,request.equals(second)?600:bytes.length);
                }
            });
            long[] received={0};
            try{
                cache.download(plan,part,bytes.length*2,()->false,n->{},marker,n->received[0]+=n);
                throw new AssertionError("short response accepted");
            }catch(EOFException expected){}
            check(received[0]==bytes.length+600,"actual partial download speed counter");
            check(part.length()>bytes.length,"incomplete segment written");
            check(SegmentCursor.load(marker,part,2).count==1,"only first segment committed");
            PendingHls restored=PendingHls.load(job);
            HlsCache fresh=new HlsCache(restored.page,url->{
                check(second.equals(url),"already completed segment was requested");
                return new Reply(url.toString(),200,null,bytes,null);
            });
            fresh.download(restored.plan,part,restored.limit,()->false,n->{},marker,n->received[0]+=n);
            ByteArrayOutputStream expected=new ByteArrayOutputStream();
            expected.write(bytes);expected.write(bytes);
            check(Arrays.equals(expected.toByteArray(),Files.readAllBytes(part.toPath())),"exact output after restart");
            check(received[0]==bytes.length*2+600,"network counter excludes disk");
            check(SegmentCursor.load(marker,part,2).count==2,"complete checkpoint");
            System.out.println("HLS mid-segment interruption, restart and byte accounting passed");
        }finally{
            for(File f:folder.listFiles())Files.delete(f.toPath());
            Files.delete(folder.toPath());
        }
    }
    public static void main(String[] args)throws Exception{
        // The JDK drops Origin unless this is set before HttpURLConnection initialises; Android never restricts it.
        System.setProperty("sun.net.http.allowRestrictedHeaders","true");
        HlsTransportTest t=new HlsTransportTest();
        t.resume();t.run();t.chrome();t.safari();t.paced();t.full();
    }
}
