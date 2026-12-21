package com.dot.videopocket;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deliberately narrow RFC 8216 reader for an already exposed, clear, complete VOD.
 * Two containers are supported: fMP4 with one initialization file, and MPEG-TS
 * segments that concatenate into one continuous transport stream. Both must be
 * unencrypted, finished (#EXT-X-ENDLIST) and free of discontinuities.
 */
final class ClearHls {
    static final String FMP4="fmp4", TS="ts";
    static final int MAX_MANIFEST_BYTES=512*1024;
    static final int MAX_SEGMENTS=4096;
    private static final int MAX_VARIANTS=24;
    private static final Pattern ATTRIBUTE=Pattern.compile("([A-Z0-9-]+)=(\"[^\"\\r\\n]*\"|[^,\\s\"]+)");
    private static final Pattern INTEGER=Pattern.compile("[0-9]{1,19}");
    private static final Pattern DECIMAL=Pattern.compile("[0-9]{1,10}(?:\\.[0-9]{1,10})?");
    private static final Pattern RESOLUTION=Pattern.compile("([1-9][0-9]{0,4})x([1-9][0-9]{0,4})");
    private static final Set<String> VARIANT_ATTRIBUTES=new HashSet<>(Arrays.asList(
        "BANDWIDTH","AVERAGE-BANDWIDTH","CODECS","RESOLUTION","FRAME-RATE","HDCP-LEVEL","CLOSED-CAPTIONS",
        "PROGRAM-ID","SCORE","VIDEO-RANGE"
    ));
    private static final Set<String> VIDEO_RANGES=new HashSet<>(Arrays.asList("SDR","PQ","HLG"));

    private ClearHls(){}

    static final class Variant {
        final URI uri;
        final String label;
        /** Peak bits per second declared by the master playlist. */
        final long bandwidth;
        Variant(URI uri,String label,long bandwidth){this.uri=uri;this.label=label;this.bandwidth=bandwidth;}
    }

    static final class Plan {
        /** Initialization file for fMP4, null for MPEG-TS. */
        final URI initialization;
        /** Either {@link #FMP4} or {@link #TS}. */
        final String container;
        /** Sum of the segment durations in seconds. */
        final double durationSeconds;
        final List<URI> segments;
        /** Duration of each entry in {@link #segments}, from its #EXTINF, for playback pacing. */
        final double[] durations;
        Plan(URI initialization,String container,List<Double> durations,List<URI> segments){
            this.initialization=initialization;this.container=container;
            this.segments=Collections.unmodifiableList(new ArrayList<>(segments));
            this.durations=new double[durations.size()];
            double total=0;
            for(int i=0;i<this.durations.length;i++){total+=durations.get(i);this.durations[i]=durations.get(i);}
            durationSeconds=total;
        }
    }

    static boolean isManifest(URI uri,String mime){
        if(!isAllowed(uri))return false;
        String type=mime==null?"":mime.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
        return uri.getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8")
            ||"application/vnd.apple.mpegurl".equals(type)||"application/x-mpegurl".equals(type);
    }

    /** Resolves a playlist reference. Segments and variants may live on another public HTTPS host. */
    static URI reference(URI base,String raw) throws IOException {
        if(!isAllowed(base)||raw==null||raw.isEmpty()||raw.length()>8192||!raw.equals(raw.trim()))
            throw unsupported("Invalid playlist reference");
        URI resolved;
        try{
            // URI.resolve("?query") loses the last path element on Java's resolver.
            if(raw.charAt(0)=='?'){
                String b=base.toString();
                int q=b.indexOf('?');
                resolved=URI.create((q<0?b:b.substring(0,q))+raw);
            }else resolved=base.resolve(URI.create(raw)).normalize();
        }catch(IllegalArgumentException e){
            throw unsupported("Invalid playlist reference");
        }
        if(!isAllowed(resolved))
            throw unsupported("Playlist reference must be a public HTTPS URL");
        return resolved;
    }

    static List<Variant> variants(URI uri,String text) throws IOException {
        List<String> rows=lines(uri,text);
        boolean master=false;
        for(String line:rows)if(line.startsWith("#EXT-X-STREAM-INF:")){master=true;break;}
        if(!master){parseMedia(uri,rows);return Collections.emptyList();}
        List<Variant> result=new ArrayList<>();
        Set<URI> seen=new HashSet<>();
        Set<String> tags=new HashSet<>();
        Variant pending=null;
        for(String line:rows){
            if(pending!=null){
                if(line.startsWith("#"))throw unsupported("Variant URI is missing");
                URI next=reference(uri,line);
                if(uri.equals(next)||!seen.add(next)||result.size()==MAX_VARIANTS)
                    throw unsupported("Repeated or excessive variant URIs");
                result.add(new Variant(next,pending.label,pending.bandwidth));
                pending=null;
                continue;
            }
            if(line.startsWith("#EXT-X-STREAM-INF:")){
                Map<String,String> data=attributes(value(line));
                pending=new Variant(null,quality(data),Long.parseLong(data.get("BANDWIDTH")));
            }else if(line.startsWith("#EXT-X-VERSION:")){
                unique(tags,"version");
                parseInteger(value(line),1,99);
            }else if(line.equals("#EXT-X-INDEPENDENT-SEGMENTS"))unique(tags,"independent");
            else if(line.startsWith("#EXT-X-I-FRAME-STREAM-INF:")||line.startsWith("#EXT-X-SESSION-DATA:")){
                // Optional preview and descriptive metadata. Never fetch these references.
                continue;
            }
            else throw unsupported("Unsupported master playlist");
        }
        if(pending!=null||result.isEmpty())throw unsupported("Variant URI is missing");
        return Collections.unmodifiableList(result);
    }

    static Plan media(URI uri,String text) throws IOException {
        return parseMedia(uri,lines(uri,text));
    }

    private static Plan parseMedia(URI uri,List<String> rows) throws IOException {
        URI init=null;
        boolean end=false;
        int target=0,version=0;
        double duration=0;
        Set<String> tags=new HashSet<>();
        List<URI> segments=new ArrayList<>();
        List<Double> durations=new ArrayList<>();
        Set<URI> seen=new HashSet<>();
        for(String line:rows){
            if(end)throw unsupported("Unexpected content after end of VOD");
            if(duration>0){
                if(line.startsWith("#"))throw unsupported("Segment URI is missing");
                URI segment=reference(uri,line);
                if(segments.size()==MAX_SEGMENTS||!seen.add(segment)||segment.equals(init)||segment.equals(uri))
                    throw unsupported("Repeated or excessive segment URIs");
                segments.add(segment);
                durations.add(duration);
                duration=0;
                continue;
            }
            if(line.equals("#EXT-X-ENDLIST"))end=true;
            else if(line.startsWith("#EXT-X-VERSION:")){
                unique(tags,"version");
                version=(int)parseInteger(value(line),1,99);
            }else if(line.equals("#EXT-X-INDEPENDENT-SEGMENTS"))unique(tags,"independent");
            else if(line.startsWith("#EXT-X-TARGETDURATION:")){
                unique(tags,"target duration");
                target=(int)parseInteger(value(line),1,86400);
            }else if(line.startsWith("#EXT-X-MEDIA-SEQUENCE:")){
                // The first segment's number; completeness comes from #EXT-X-ENDLIST below.
                unique(tags,"media sequence");
                parseInteger(value(line),0,Long.MAX_VALUE);
            }else if(line.startsWith("#EXT-X-PLAYLIST-TYPE:")){
                unique(tags,"playlist type");
                if(!value(line).equals("VOD"))throw unsupported("Only VOD is supported");
            }else if(line.startsWith("#EXT-X-ALLOW-CACHE:")){
                unique(tags,"allow cache");
                String flag=value(line);
                if(!flag.equals("YES")&&!flag.equals("NO"))throw unsupported("Invalid cache flag");
            }else if(line.startsWith("#EXT-X-MAP:")){
                Map<String,String> map=attributes(value(line));
                if(init!=null||!segments.isEmpty()||map.size()!=1||!map.containsKey("URI"))
                    throw unsupported("Expected one full initialization file");
                init=reference(uri,unquote(map.get("URI")));
                if(init.equals(uri))throw unsupported("Invalid initialization file");
            }else if(line.startsWith("#EXTINF:")){
                if(target==0)throw unsupported("Missing target duration");
                String payload=value(line);
                int comma=payload.indexOf(',');
                if(comma<1)throw unsupported("Malformed segment duration");
                duration=positiveDecimal(payload.substring(0,comma));
                if(Math.round(duration)>target)throw unsupported("Segment exceeds target duration");
            }else throw unsupported("Unsupported media playlist");
        }
        if(!end||segments.isEmpty()||duration>0)
            throw unsupported("Expected a complete VOD playlist");
        if(init==null){
            // The version alone doesn't identify a container. Still verify TS packet sync on download.
            for(URI segment:segments){
                String path=segment.getPath().toLowerCase(Locale.ROOT);
                if(path.endsWith(".m4s")||path.endsWith(".cmfv")||path.endsWith(".cmfa"))
                    throw unsupported("Missing initialization map");
            }
            return new Plan(null,TS,durations,segments);
        }
        if(version<6)throw unsupported("Expected the fMP4 protocol level");
        return new Plan(init,FMP4,durations,segments);
    }

    private static boolean isAllowed(URI uri){
        return uri!=null&&uri.getRawFragment()==null&&Policy.https(uri.toString())!=null
            &&!Policy.isAd(uri.getHost());
    }

    private static List<String> lines(URI uri,String text) throws IOException{
        if(!isAllowed(uri)||text==null||text.length()>MAX_MANIFEST_BYTES)
            throw unsupported("Invalid playlist");
        if(text.startsWith("\uFEFF"))text=text.substring(1);
        String[] raw=text.split("\\r?\\n",-1);
        if(raw.length==0||!raw[0].equals("#EXTM3U"))throw unsupported("Missing HLS header");
        List<String> result=new ArrayList<>();
        for(int i=1;i<raw.length;i++){
            String line=raw[i];
            int last=line.length();
            while(last>0&&(line.charAt(last-1)==' '||line.charAt(last-1)=='\t'))last--;
            line=line.substring(0,last);
            if(line.isEmpty())continue;
            if(!line.equals(line.trim())||line.length()>8192)throw unsupported("Invalid playlist line");
            for(int j=0;j<line.length();j++)if(Character.isISOControl(line.charAt(j)))
                throw unsupported("Invalid playlist character");
            if(line.charAt(0)=='#'&&!line.regionMatches(true,0,"#EXT",0,4))continue;
            // Reject content protection before resolving its URI, including METHOD=NONE.
            if(line.regionMatches(true,0,"#EXT-X-KEY",0,10)
                ||line.regionMatches(true,0,"#EXT-X-SESSION-KEY",0,18))
                throw unsupported("Key tags are not supported");
            // Presentation hints do not change which bytes make up a complete offline file.
            if(line.startsWith("#EXT-X-PROGRAM-DATE-TIME:")||line.startsWith("#EXT-X-START:")
                    ||line.startsWith("#EXT-X-BITRATE:"))continue;
            result.add(line);
        }
        return result;
    }

    private static String quality(Map<String,String> data) throws IOException {
        if(!VARIANT_ATTRIBUTES.containsAll(data.keySet()))throw unsupported("Alternate or unknown rendition");
        if(data.containsKey("CLOSED-CAPTIONS")&&!"NONE".equals(data.get("CLOSED-CAPTIONS")))
            throw unsupported("Alternate captions are not supported");
        if(data.containsKey("HDCP-LEVEL")&&!"NONE".equals(data.get("HDCP-LEVEL")))
            throw unsupported("Protected variant");
        if(data.containsKey("VIDEO-RANGE")&&!VIDEO_RANGES.contains(data.get("VIDEO-RANGE")))
            throw unsupported("Unknown video range");
        if(data.containsKey("PROGRAM-ID"))parseInteger(data.get("PROGRAM-ID"),1,Long.MAX_VALUE);
        if(data.containsKey("SCORE"))nonNegativeDecimal(data.get("SCORE"));
        long bandwidth=parseInteger(data.get("BANDWIDTH"),1,Long.MAX_VALUE);
        if(data.containsKey("AVERAGE-BANDWIDTH"))
            parseInteger(data.get("AVERAGE-BANDWIDTH"),1,bandwidth);
        if(data.containsKey("CODECS")&&unquote(data.get("CODECS")).isEmpty())
            throw unsupported("Missing codecs");
        if(data.containsKey("FRAME-RATE"))positiveDecimal(data.get("FRAME-RATE"));
        String bitrate=bandwidth>=1000?(bandwidth/1000)+" kbps":bandwidth+" bps";
        String display=data.get("RESOLUTION");
        if(display==null)return bitrate;
        Matcher resolution=RESOLUTION.matcher(display);
        if(!resolution.matches())throw unsupported("Invalid resolution");
        return resolution.group(2)+"p · "+bitrate;
    }

    private static Map<String,String> attributes(String text) throws IOException{
        Map<String,String> result=new HashMap<>();
        Matcher matcher=ATTRIBUTE.matcher(text);
        int cursor=0;
        while(cursor<text.length()){
            matcher.region(cursor,text.length());
            if(!matcher.lookingAt()||result.put(matcher.group(1),matcher.group(2))!=null)
                throw unsupported("Malformed or repeated playlist attributes");
            cursor=matcher.end();
            if(cursor==text.length())return result;
            if(text.charAt(cursor++)!=','||cursor==text.length())
                throw unsupported("Malformed playlist attributes");
        }
        throw unsupported("Missing playlist attributes");
    }

    private static String unquote(String text) throws IOException {
        if(text.length()<2||text.charAt(0)!='"'||text.charAt(text.length()-1)!='"')
            throw unsupported("Expected a quoted attribute");
        return text.substring(1,text.length()-1);
    }

    private static String value(String line){return line.substring(line.indexOf(':')+1);}

    private static long parseInteger(String raw,long min,long max) throws IOException{
        if(raw!=null&&INTEGER.matcher(raw).matches())try{
            long number=Long.parseLong(raw);
            if(number>=min&&number<=max)return number;
        }catch(NumberFormatException ignored){}
        throw unsupported("Invalid playlist integer");
    }

    private static double positiveDecimal(String raw) throws IOException {
        if(raw!=null&&DECIMAL.matcher(raw).matches()){
            double number=Double.parseDouble(raw);
            if(number>0)return number;
        }
        throw unsupported("Invalid playlist decimal");
    }

    private static double nonNegativeDecimal(String raw) throws IOException {
        if(raw!=null&&DECIMAL.matcher(raw).matches())return Double.parseDouble(raw);
        throw unsupported("Invalid playlist decimal");
    }

    private static void unique(Set<String> tags,String tag) throws IOException{
        if(!tags.add(tag))throw unsupported("Repeated playlist tag");
    }

    private static IOException unsupported(String message){return DownloadFailure.playlist(message);}
}
