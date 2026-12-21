package com.dot.videopocket;

import java.io.IOException;
import java.net.URI;
import java.util.List;

public final class ClearHlsTest {
    private static final URI BASE=URI.create("https://video.example.com/vod/index.m3u8");
    private static final String HEADER="#EXTM3U\n#EXT-X-VERSION:7\n";
    private static final String MEDIA=HEADER+
        "#EXT-X-TARGETDURATION:3\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n"+
        "#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2.8,\nsegment0.m4s\n#EXTINF:1.1,\nsegment1.m4s?version=2\n#EXT-X-ENDLIST\n";
    private static final String MASTER=HEADER+
        "#EXT-X-INDEPENDENT-SEGMENTS\n"+
        "#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"avc1.64001F,mp4a.40.2\",RESOLUTION=1280x720,CLOSED-CAPTIONS=NONE\n720/index.m3u8\n"+
        "#EXT-X-STREAM-INF:BANDWIDTH=500000\n360/index.m3u8\n";

    @FunctionalInterface private interface Operation {void run() throws IOException;}
    private static int checks;

    private static void check(boolean assertion,String name){
        if(!assertion)throw new AssertionError(name);
        checks++;
    }

    private static void rejects(Operation action,String name){
        try{action.run();}
        catch(IOException expected){checks++;return;}
        throw new AssertionError("Expected rejection: "+name);
    }

    public static void main(String[] args) throws IOException{
        check(ClearHls.isManifest(BASE,null),"recognized extension");
        check(ClearHls.isManifest(BASE.resolve("other"),"Application/Vnd.Apple.MpegURL; charset=utf-8"),"recognized MIME");
        check(ClearHls.isManifest(BASE.resolve("STREAM.M3U8?quality=4"),null),"uppercase extension");
        check(!ClearHls.isManifest(BASE.resolve("video.mp4"),"video/mp4"),"ordinary file");
        check(!ClearHls.isManifest(URI.create("http://video.example.com/hls.m3u8"),null),"plain http");
        check(!ClearHls.isManifest(URI.create("https://doubleclick.net/hls.m3u8"),null),"blocked domain");

        check(ClearHls.reference(BASE,"?quality=720").equals(BASE.resolve("/vod/index.m3u8?quality=720")),"query only");
        check(ClearHls.reference(BASE,"../clip/init.mp4").equals(BASE.resolve("/clip/init.mp4")),"relative path");
        check(ClearHls.reference(BASE,"https://VIDEO.example.com:443/vod/s.m4s").getPort()==443,"same default port");
        check(ClearHls.reference(BASE,"//cdn.video.example.com/segment.m4s").equals(URI.create("https://cdn.video.example.com/segment.m4s")),"segment host may differ from playlist host");
        rejects(()->ClearHls.reference(BASE,"https://video.example.com:444/segment.m4s"),"other port");
        rejects(()->ClearHls.reference(BASE,"http://video.example.com/segment.m4s"),"non HTTPS reference");
        rejects(()->ClearHls.reference(BASE,"//127.0.0.1/segment.m4s"),"literal IP reference");
        rejects(()->ClearHls.reference(BASE,"//ads.doubleclick.net/segment.m4s"),"ad host reference");
        rejects(()->ClearHls.reference(BASE,"https://user@video.example.com/segment.m4s"),"user information");
        rejects(()->ClearHls.reference(BASE,"#local"),"fragment");
        rejects(()->ClearHls.reference(BASE,"segment as text.m4s"),"invalid URI");
        rejects(()->ClearHls.reference(BASE,""),"empty URI");

        List<ClearHls.Variant> variants=ClearHls.variants(BASE,MASTER);
        check(variants.size()==2,"two variants");
        check(variants.get(0).uri.equals(BASE.resolve("720/index.m3u8")),"relative variant");
        check(variants.get(0).label.startsWith("720p"),"declared quality");
        check(variants.get(1).label.equals("500 kbps"),"no invented resolution");
        check(variants.get(0).bandwidth==1000000&&variants.get(1).bandwidth==500000,"declared bandwidth");
        check(ClearHls.variants(BASE,MASTER.replace("BANDWIDTH=500000","BANDWIDTH=500000,PROGRAM-ID=1,FRAME-RATE=29.970,SCORE=1.0,VIDEO-RANGE=SDR")).get(1).label.equals("500 kbps"),"legacy program id, frame rate, score and video range");
        check(ClearHls.variants(BASE,MASTER.replace("720/index.m3u8","https://cdn.example.org/720/index.m3u8")).size()==2,"variant host may differ");
        rejects(()->ClearHls.variants(BASE,MASTER.replace("BANDWIDTH=500000","BANDWIDTH=500000,VIDEO-RANGE=HLG10")),"unknown video range");
        rejects(()->ClearHls.variants(BASE,MASTER.replace("BANDWIDTH=500000","BANDWIDTH=500000,SCORE=-1")),"negative score");
        check(ClearHls.variants(BASE,MEDIA).isEmpty(),"media is not a multivariant");
        ClearHls.Plan plan=ClearHls.media(BASE,MEDIA.replace("\n","\r\n"));
        check(plan.initialization.equals(BASE.resolve("init.mp4")),"initialization path");
        check(plan.segments.size()==2,"two segments");
        check(plan.segments.get(0).equals(BASE.resolve("segment0.m4s")),"segment order");
        check(plan.segments.get(1).equals(BASE.resolve("segment1.m4s?version=2")),"segment query");
        check(ClearHls.media(BASE,MEDIA.replace("#EXT-X-PLAYLIST-TYPE:VOD\n","# example comment\n")).segments.size()==2,"completed implicit VOD");

        rejects(()->ClearHls.variants(BASE,MASTER.replace("BANDWIDTH=1000000","BANDWIDTH=0")),"zero bandwidth");
        rejects(()->ClearHls.variants(BASE,MASTER.replace("BANDWIDTH=1000000","BANDWIDTH=1000000,BANDWIDTH=1000001")),"duplicate attributes");
        rejects(()->ClearHls.variants(BASE,MASTER.replace("CLOSED-CAPTIONS=NONE","AUDIO=\"alternative\"")),"alternate audio");
        rejects(()->ClearHls.variants(BASE,MASTER.replace("CLOSED-CAPTIONS=NONE","HDCP-LEVEL=TYPE-0")),"protected variant");
        rejects(()->ClearHls.variants(BASE,MASTER.replace("360/index.m3u8","720/index.m3u8")),"duplicate variant");
        rejects(()->ClearHls.variants(BASE,MASTER.replace("360/index.m3u8","")),"missing variant URI");
        rejects(()->ClearHls.variants(BASE,MASTER+"#EXT-X-SESSION-KEY:METHOD=NONE\n"),"session key rejected");
        rejects(()->ClearHls.variants(BASE,MASTER+MEDIA),"mixed media and variants");
        rejects(()->ClearHls.media(BASE,MASTER),"media parser rejects master");
        rejects(()->ClearHls.variants(BASE,MEDIA.replace("#EXT-X-ENDLIST\n","")),"inspection rejects live media");

        for(String tag:new String[]{
            "#EXT-X-KEY:METHOD=NONE", "#EXT-X-KEY:METHOD=AES-128,URI=\"key\"",
            "#EXT-X-DISCONTINUITY", "#EXT-X-DISCONTINUITY-SEQUENCE:0", "#EXT-X-BYTERANGE:24@0",
            "#EXT-X-DEFINE:NAME=\"hello\",VALUE=\"example.com\"","#EXT-X-GAP",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"alternate\"", "#EXT-X-I-FRAMES-ONLY", "#EXT-X-PART:DURATION=0.4"
        })rejects(()->ClearHls.media(BASE,MEDIA.replace("#EXTINF:1.1,",tag+"\n#EXTINF:1.1,")),tag);
        check(ClearHls.media(BASE,MEDIA.replace("MEDIA-SEQUENCE:0","MEDIA-SEQUENCE:7")).segments.size()==2,"sequence number of a finished VOD");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("MEDIA-SEQUENCE:0","MEDIA-SEQUENCE:-1")),"negative sequence");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("TYPE:VOD","TYPE:EVENT")),"explicit event");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("#EXT-X-MAP:URI=\"init.mp4\"\n","")),"missing map");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("URI=\"init.mp4\"","URI=\"init.mp4\",BYTERANGE=\"10@12\"")),"byte-range map");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("#EXTINF:1.1,","#EXT-X-MAP:URI=\"init2.mp4\"\n#EXTINF:1.1,")),"changed map");
        check(ClearHls.media(BASE,MEDIA.replace("init.mp4","https://elsewhere.example/init.mp4")).initialization.equals(URI.create("https://elsewhere.example/init.mp4")),"initialization host may differ");
        check(ClearHls.media(BASE,MEDIA.replace("segment0.m4s","https://elsewhere.example/segment.m4s")).segments.get(0).equals(URI.create("https://elsewhere.example/segment.m4s")),"segment host may differ");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("segment0.m4s","http://elsewhere.example/segment.m4s")),"non HTTPS segment");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("segment1.m4s?version=2","segment0.m4s")),"repeated segment");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("segment0.m4s","init.mp4")),"map must be separate");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("#EXTINF:2.8,","#EXTINF:5.1,")),"duration exceeding target");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("#EXTINF:2.8,","#EXTINF:-2,")),"negative duration");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("#EXTINF:2.8,","#EXTINF:2.8")),"malformed duration");
        rejects(()->ClearHls.media(BASE,MEDIA+"other.m4s\n"),"trailing media after ENDLIST");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("#EXTM3U","#EXTXYZZ")),"wrong format");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("VERSION:7","VERSION:2")),"missing fMP4 protocol level");
        check(ClearHls.media(BASE,MEDIA.replace("VERSION:7","VERSION:8")).segments.size()==2,"higher version with supported features");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("VERSION:7","VERSION:100")),"invalid protocol level");
        rejects(()->ClearHls.media(BASE,MEDIA.replace("segment0.m4s","segment0.m4s\u0000")),"control character");

        // MPEG-TS VOD as shipped by large tube sites: one master per quality, TS segments, no map.
        URI TS_BASE=URI.create("https://media.example.com/hls/720/master.m3u8?validfrom=1&hash=x");
        String TS_MASTER="#EXTM3U\n#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=1921966,RESOLUTION=1280x720,FRAME-RATE=29.970,CODECS=\"avc1.640020,mp4a.40.2\"\nindex-v1-a1.m3u8?token=y\n";
        String TS_MEDIA="#EXTM3U\n#EXT-X-TARGETDURATION:9\n#EXT-X-ALLOW-CACHE:YES\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-VERSION:3\n#EXT-X-MEDIA-SEQUENCE:1\n"+
            "#EXTINF:8.542,\nseg-1-v1-a1.ts?validto=2\n#EXTINF:8.542,\nseg-3-v1-a1.ts\n#EXTINF:7.040,\nseg-108-v1-a1.ts\n#EXT-X-ENDLIST\n";
        List<ClearHls.Variant> tsVariants=ClearHls.variants(TS_BASE,TS_MASTER);
        check(tsVariants.size()==1&&tsVariants.get(0).uri.equals(TS_BASE.resolve("index-v1-a1.m3u8?token=y")),"TS master variant");
        check(tsVariants.get(0).label.equals("720p · 1921 kbps"),"TS master quality label: "+tsVariants.get(0).label);
        check(tsVariants.get(0).bandwidth==1921966,"TS master bandwidth");
        ClearHls.Plan ts=ClearHls.media(TS_BASE.resolve("index-v1-a1.m3u8?token=y"),TS_MEDIA);
        check(ts.initialization==null&&ts.container.equals(ClearHls.TS),"TS plan has no initialization file");
        check(Math.abs(ts.durationSeconds-24.124)<1e-9,"TS duration: "+ts.durationSeconds);
        check(ts.segments.size()==3&&ts.segments.get(1).equals(TS_BASE.resolve("seg-3-v1-a1.ts")),"TS segment order");
        check(ts.segments.get(0).equals(TS_BASE.resolve("seg-1-v1-a1.ts?validto=2")),"TS segment query kept");
        check(ClearHls.media(TS_BASE,TS_MEDIA.replace("#EXT-X-VERSION:3\n","")).container.equals(ClearHls.TS),"TS without protocol level");
        check(ClearHls.media(TS_BASE,TS_MEDIA.replace("#EXT-X-ALLOW-CACHE:YES\n","#EXT-X-ALLOW-CACHE:NO\n")).segments.size()==3,"cache flag off");
        check(ClearHls.media(TS_BASE,TS_MEDIA.replace("VERSION:3","VERSION:6")).container.equals(ClearHls.TS),"TS version 6");
        check(ClearHls.media(TS_BASE,"\uFEFF"+TS_MEDIA.replace("#EXTINF:7.040,","#EXT-X-PROGRAM-DATE-TIME:2025-01-01T00:00:00Z\n#EXTINF:7.040, \n#EXT-X-BITRATE:2000")).segments.size()==3,"BOM, timestamps and bitrate");
        check(ClearHls.variants(BASE,MASTER+"#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"preview.m3u8\"\n").size()==2,"ignore preview playlist");
        rejects(()->ClearHls.media(TS_BASE,TS_MEDIA.replace("ALLOW-CACHE:YES","ALLOW-CACHE:MAYBE")),"invalid cache flag");
        rejects(()->ClearHls.media(TS_BASE,TS_MEDIA.replace("#EXTINF:8.542,","#EXT-X-DISCONTINUITY\n#EXTINF:8.542,")),"TS discontinuity");
        rejects(()->ClearHls.media(TS_BASE,TS_MEDIA.replace("#EXTINF:8.542,","#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:8.542,")),"TS with key");
        rejects(()->ClearHls.media(TS_BASE,TS_MEDIA.replace("#EXT-X-ENDLIST\n","")),"TS inspection rejects live media");
        rejects(()->ClearHls.media(TS_BASE,TS_MEDIA.replace("#EXT-X-TARGETDURATION:9\n","")),"TS without target duration");
        rejects(()->ClearHls.media(TS_BASE,TS_MEDIA.replace("#EXTINF:8.542,","#EXTINF:9.6,")),"TS duration exceeding target");
        rejects(()->ClearHls.media(TS_BASE,TS_MEDIA.replace("seg-3-v1-a1.ts","seg-1-v1-a1.ts?validto=2")),"TS repeated segment");
        rejects(()->ClearHls.variants(TS_BASE,TS_MASTER.replace("PROGRAM-ID=1,","PATHWAY-ID=\"a\",")),"content steering attribute");
        System.out.println("ClearHlsTest: "+checks+" passed");
    }
}
