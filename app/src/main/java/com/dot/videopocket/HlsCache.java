package com.dot.videopocket;

import java.io.*;
import java.net.URI;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.zip.DataFormatException;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import javax.net.ssl.HttpsURLConnection;

/**
 * Fetches only explicit, validated HTTPS resources; no keys and no page scripts.
 * Sends the page origin as Referer because many CDNs only serve segments to player requests.
 * {@link HlsProfile} decides what else the server sees: header set and order, connection reuse,
 * TLS configuration, think time and the pace at which segments are requested; the default
 * profile also attaches the web session's cookies for each requested URL.
 */
final class HlsCache {
    private static final int PLAYLIST_LIMIT=512*1024;
    private static final int PART_LIMIT=32*1024*1024;
    private static final int TOTAL_SECONDS=3600;

    interface Connector { HttpsURLConnection open(URI uri)throws IOException; }
    /** The web session's cookies for one URL, exactly as the browser would attach them. */
    interface CookieSource { String cookie(URI uri)throws IOException; }
    private final Connector connector;
    final HlsProfile profile;
    final String origin,page;
    private final javax.net.ssl.SSLSocketFactory tls;
    private final CookieSource cookies;
    Random random=new Random();
    HlsCache(String page){this(page,HlsProfile.parse(null));}
    HlsCache(String page,HlsProfile profile){this(page,profile,uri->(HttpsURLConnection)uri.toURL().openConnection(),null);}
    HlsCache(String page,Connector connector){this(page,HlsProfile.APP,connector,null);}
    HlsCache(String page,HlsProfile profile,Connector connector){this(page,profile,connector,null);}
    HlsCache(String page,HlsProfile profile,Connector connector,CookieSource cookies){
        this.connector=connector;
        this.profile=profile;
        this.cookies=cookies;
        this.origin=refererOrigin(page);
        URI u=Policy.https(page);
        this.page=u==null||Policy.isAd(u.getHost())?null:u.getRawFragment()==null?page:page.substring(0,page.indexOf('#'));
        this.tls=profile.tls();
    }

    /** Keep the effective URL, including any CDN redirect, as the base for relative paths. */
    static final class Playlist {
        final URI url;
        final List<ClearHls.Variant> variants;
        final ClearHls.Plan plan;
        Playlist(URI url,String text)throws IOException{
            this.url=url;
            variants=ClearHls.variants(url,text);
            plan=variants.isEmpty()?ClearHls.media(url,text):null;
        }
    }
    Playlist playlist(URI uri,Set<URI> ancestors,BooleanSupplier cancel)throws IOException{
        if(ancestors.size()>=5||ancestors.contains(uri))throw new DownloadFailure("播放清单循环引用或嵌套过深");
        Deadline deadline=new Deadline(cancel,50);
        // A player parses what it received before asking for the next playlist.
        pause(profile.hopDelayMillis(random),deadline);
        return fetch(uri,PLAYLIST_LIMIT,deadline,(url,in)->{
            if(ancestors.contains(url))throw new DownloadFailure("跳转后重复引用上级清单");
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            byte[] bytes=new byte[8192];
            for(int n;(n=in.read(bytes))!=-1;)data.write(bytes,0,n);
            String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data.toByteArray())).toString();
            return new Playlist(url,text);
        });
    }

    void download(ClearHls.Plan plan,File output,long limit,BooleanSupplier cancel,IntConsumer progress) throws IOException{
        download(plan,output,limit,cancel,progress,null,n->{});
    }

    void download(ClearHls.Plan plan,File output,long limit,BooleanSupplier cancel,IntConsumer progress,
                  File marker,java.util.function.LongConsumer received)throws IOException{
        // A paced download runs at playback speed, so its deadline follows the media length.
        int budget=profile.pacing==HlsProfile.Pacing.BURST?TOTAL_SECONDS
            :(int)Math.max(TOTAL_SECONDS,Math.ceil(plan.durationSeconds)+900);
        Deadline deadline=new Deadline(cancel,budget);
        deadline.received=received;
        SegmentCursor cursor=SegmentCursor.load(marker,output,plan.segments.size());
        if(cursor.bytes>limit)throw new TooLarge();
        try(FileOutputStream file=new FileOutputStream(output,true)){
            file.getChannel().truncate(cursor.bytes);
            file.getChannel().position(cursor.bytes);
            Budget bytes=new Budget(limit-cursor.bytes);
            boolean probe=profile.probesFirstMedia(),first=true;
            String range=profile.range(false);
            if(plan.initialization!=null&&cursor.bytes==0){
                if(first){pause(profile.startupDelayMillis(random),deadline);first=false;}
                if(probe){probe(plan.initialization,deadline);probe=false;}
                fetch(plan.initialization,PART_LIMIT,deadline,range,(url,in)->{copyPart(in,file,true,bytes);return null;});
            }
            int[] packet={cursor.packet};
            int n=plan.segments.size(), i=cursor.count;
            if(i>0)progress.accept(i*100/n);
            boolean fmp4=plan.initialization!=null;
            for(URI segment:plan.segments.subList(i,n)){
                deadline.check();
                if(first)pause(profile.startupDelayMillis(random),deadline);
                else{
                    long wait=profile.waitMillis(i,plan.durations,random);
                    pause(wait>0?wait:profile.gapDelayMillis(random),deadline);
                }
                first=false;
                if(probe){probe(segment,deadline);probe=false;}
                fetch(segment,PART_LIMIT,deadline,range,(url,in)->{
                    if(fmp4)copyPart(in,file,false,bytes);else copyTs(in,file,bytes,packet);
                    return null;
                });
                i++;
                if(marker!=null){
                    file.getFD().sync();
                    SegmentCursor.save(marker,i,file.getChannel().position(),packet[0]);
                }
                progress.accept(i*100/n);
            }
            file.getFD().sync();
        }
    }

    private interface Reader<T> { T read(URI effective,InputStream in) throws IOException; }
    private <T> T fetch(URI uri,int limit,Deadline deadline,Reader<T> reader) throws IOException{
        return fetch(uri,limit,deadline,null,false,reader);
    }
    private <T> T fetch(URI uri,int limit,Deadline deadline,String range,Reader<T> reader) throws IOException{
        return fetch(uri,limit,deadline,range,false,reader);
    }
    /** {@code range} invites a 206 answer; {@code probe} expects a two-byte 206 and discards it. */
    private <T> T fetch(URI uri,int limit,Deadline deadline,String range,boolean probe,Reader<T> reader) throws IOException{
        boolean playlist=limit==PLAYLIST_LIMIT;
        Set<URI> visited=new HashSet<>();
        int retries=0;
        while(true){
            deadline.check();
            if(uri==null||uri.getRawFragment()!=null||Policy.https(uri.toString())==null||Policy.isAd(uri.getHost()))
                throw new DownloadFailure("资源地址不符合 HTTPS 要求");
            if(visited.size()>=5||!visited.add(uri))throw new DownloadFailure("CDN 跳转次数过多或存在循环");
            HttpsURLConnection c=connector.open(uri);
            if(tls!=null)c.setSSLSocketFactory(tls);
            boolean consuming=false,complete=false;
            try{
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                // Cookies are resolved per effective URL, so a redirect hop gets the hop target's session, not the source's.
                String cookie=profile.cookies&&cookies!=null?cookies.cookie(uri):null;
                for(String[] header:profile.headers(uri,page,origin,playlist,range,cookie))c.setRequestProperty(header[0],header[1]);
                c.setConnectTimeout(12000);c.setReadTimeout(18000);
                int status=c.getResponseCode();
                boolean redirect=status==301||status==302||status==303||status==307||status==308;
                if(redirect||(status==502||status==503||status==504||status==408)&&retries==0
                        &&c.getHeaderField("Retry-After")==null){
                    // Discard the small body so a kept-alive connection can serve the next attempt.
                    if(profile.keepAlive&&drain(c))complete=true;
                    if(redirect){
                        String location=c.getHeaderField("Location");
                        try{uri=ClearHls.reference(uri,location);}
                        catch(IOException bad){throw new DownloadFailure("HTTP "+status+" · 跳转地址无效或不符合 HTTPS 要求");}
                    }else{retries++;visited.remove(uri);}
                    continue;
                }
                if(probe){
                    if(status!=206||!startsAtZero(c.getHeaderField("Content-Range")))
                        throw new DownloadFailure(DownloadFailure.http(status)+" · 未按 Range 返回部分内容");
                }else if(status==206){
                    if(range==null||!startsAtZero(c.getHeaderField("Content-Range")))
                        throw new DownloadFailure("HTTP 206 · 服务器返回了未请求的部分内容");
                }else if(status!=200)throw new DownloadFailure(DownloadFailure.http(status));
                String encoding=c.getContentEncoding();
                boolean plain=encoding==null||"identity".equalsIgnoreCase(encoding);
                boolean gzip="gzip".equalsIgnoreCase(encoding);
                if(!plain&&!gzip&&!"deflate".equalsIgnoreCase(encoding))
                    throw new DownloadFailure("服务器响应压缩格式不受支持");
                long length=c.getContentLengthLong();
                if(length>limit)throw sizeFailure(limit);
                try(InputStream raw=new MeteredInput(c.getInputStream(),length,deadline.received)){
                    InputStream decoded=raw;
                    if(gzip)decoded=new GZIPInputStream(raw);
                    else if(!plain)decoded=playlist
                        ?new ByteArrayInputStream(inflate(readBounded(raw,limit,deadline),limit))
                        :new InflaterInputStream(raw);
                    // Once a segment starts writing, replaying it could duplicate bytes.
                    consuming=true;
                    LimitedInput in=new LimitedInput(decoded,limit,deadline);
                    T result=reader.read(uri,in);
                    if(plain&&length>=0&&in.read!=length)throw new EOFException("Response length");
                    complete=true;
                    return result;
                }
            }catch(SocketTimeoutException|SocketException e){
                if((consuming&&!playlist)||retries!=0)throw e;
                retries++;visited.remove(uri);
            }finally{
                // A fully consumed connection goes back to the pool when the profile keeps sessions alive.
                if(!complete||!profile.keepAlive)c.disconnect();
            }
        }
    }

    private static boolean startsAtZero(String contentRange){
        return contentRange!=null&&contentRange.regionMatches(true,0,"bytes 0-",0,8);
    }

    /** Reads and discards a redirect or retry answer; false when the body is too large or unreadable. */
    private static boolean drain(HttpsURLConnection c){
        try(InputStream in=c.getErrorStream()!=null?c.getErrorStream():c.getInputStream()){
            byte[] buffer=new byte[8192];
            for(int n,total=0;(n=in.read(buffer))!=-1;){total+=n;if(total>64*1024)return false;}
            return true;
        }catch(IOException|RuntimeException e){return false;}
    }

    /** Native media stacks measure latency and range support with a two-byte request before the first media load. */
    private void probe(URI uri,Deadline deadline) throws IOException{
        fetch(uri,3,deadline,"bytes=0-1",true,(url,in)->{
            byte[] two=new byte[3];
            int total=0;
            for(int n;(n=in.read(two))!=-1;){total+=n;if(total>2)throw new DownloadFailure("Range 探测返回了超出范围的数据");}
            return null;
        });
    }

    /** Sleeps in short slices so cancellation and the deadline stay responsive. */
    private static void pause(long millis,Deadline deadline)throws InterruptedIOException{
        long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);
        while(true){
            deadline.check();
            long left=until-System.nanoTime();
            if(left<=0)return;
            try{TimeUnit.NANOSECONDS.sleep(Math.min(left,TimeUnit.MILLISECONDS.toNanos(100)));}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        }
    }

    private static byte[] readBounded(InputStream in,int limit,Deadline deadline)throws IOException{
        LimitedInput bounded=new LimitedInput(in,limit,deadline);
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        byte[] bytes=new byte[8192];
        for(int n;(n=bounded.read(bytes,0,bytes.length))!=-1;)data.write(bytes,0,n);
        return data.toByteArray();
    }
    /** HTTP deflate is zlib wrapped, but some servers send the raw stream; accept both and bound the output. */
    static byte[] inflate(byte[] data,int limit)throws IOException{
        for(boolean raw:new boolean[]{false,true}){
            Inflater inflater=new Inflater(raw);
            try{
                inflater.setInput(data);
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buffer=new byte[8192];
                for(int n;(n=inflater.inflate(buffer))!=0;){
                    if(out.size()+n>limit)throw sizeFailure(limit);
                    out.write(buffer,0,n);
                }
                if(inflater.finished())return out.toByteArray();
            }catch(DataFormatException e){
                if(raw)throw new IOException("Deflate response");
            }finally{inflater.end();}
        }
        throw new IOException("Deflate response");
    }

    private static DownloadFailure sizeFailure(int limit){
        return new DownloadFailure(limit==PLAYLIST_LIMIT?"清单超过 512 KiB":"单个分段超过 32 MiB，与视频总大小设置无关");
    }

    /** Only the scheme, host and port of the page are disclosed, as a strict referrer policy would. */
    static String refererOrigin(String page){
        URI u=Policy.https(page);
        return u==null||Policy.isAd(u.getHost())?null:"https://"+u.getHost().toLowerCase(java.util.Locale.ROOT)+"/";
    }

    /** A bounded fMP4 structural check. Require a real init and complete moof/mdat pairs. */
    static void copyPart(InputStream input,OutputStream output,boolean init,Budget budget) throws IOException {
        DataInputStream in=new DataInputStream(input);
        boolean ftyp=false,moov=false,expectPayload=false,pair=false;
        byte[] header=new byte[8],large=new byte[8],buffer=new byte[32768];
        for(int first;(first=in.read())!=-1;){
            header[0]=(byte)first;in.readFully(header,1,7);
            ByteBuffer fields=ByteBuffer.wrap(header);
            long atomLength=Integer.toUnsignedLong(fields.getInt());
            String type=new String(header,4,4,StandardCharsets.US_ASCII);
            int headerLength=8;
            if(atomLength==1){in.readFully(large);atomLength=ByteBuffer.wrap(large).getLong();headerLength=16;}
            if(atomLength<headerLength||atomLength>PART_LIMIT)throw new IOException("MP4 box length");
            switch(type){
                case "ftyp":
                    if(!init||ftyp||moov||atomLength-headerLength<8)throw new IOException("MP4 header");
                    ftyp=true;break;
                case "moov":
                    if(!init||!ftyp||moov||atomLength-headerLength<8)throw new IOException("MP4 initialization");
                    moov=true;break;
                case "moof":
                    if(init||expectPayload||atomLength-headerLength<8)throw new IOException("MP4 fragment");
                    expectPayload=true;break;
                case "mdat":
                    if(init||!expectPayload||atomLength==headerLength)throw new IOException("MP4 fragment payload");
                    expectPayload=false;pair=true;break;
                case "styp":case "sidx":case "free":case "skip":case "emsg":case "prft":
                    if(expectPayload)throw new IOException("Unexpected MP4 box");
                    break;
                default:throw new IOException("Unsupported MP4 box");
            }
            budget.use(atomLength);output.write(header);
            if(headerLength==16)output.write(large);
            boolean metadata="moov".equals(type)||"moof".equals(type);
            int marker=0;
            for(long left=atomLength-headerLength;left>0;){
                int chunk=(int)Math.min(left,buffer.length);in.readFully(buffer,0,chunk);
                // Fail closed on known protected boxes or sample entries, even without a manifest key.
                if(metadata)for(int i=0;i<chunk;i++){
                    marker=(marker<<8)|(buffer[i]&0xff);
                    switch(marker){
                        case 0x70737368: // pssh
                        case 0x73696e66: // sinf
                        case 0x656e6376: // encv
                        case 0x656e6361: // enca
                        case 0x73656e63: // senc
                        case 0x7361697a: // saiz
                        case 0x7361696f: // saio
                            throw new IOException("Unsupported media protection metadata");
                    }
                }
                output.write(buffer,0,chunk);left-=chunk;
            }
        }
        if(init?!(ftyp&&moov):!pair||expectPayload)throw new IOException("Incomplete MP4");
    }

    /**
     * Copies one MPEG-TS segment, checking that every packet starts with the 0x47 sync byte.
     * The packet size (188, 192 or 204 bytes) is detected from the first segment and reused.
     * Error pages and truncated packets fail closed instead of becoming a corrupt video.
     */
    static void copyTs(InputStream input,OutputStream output,Budget budget,int[] packet) throws IOException{
        int size=packet[0];
        byte[] head=new byte[408];
        int n=0;
        while(n<head.length){
            int r=input.read(head,n,head.length-n);
            if(r<0)break;
            n+=r;
        }
        if(size==0)size=detectPacketSize(head,n);
        if(n==0)throw new EOFException("Empty transport segment");
        int sync=size==192?4:0;
        for(int pos=sync;pos<n;pos+=size)if(head[pos]!=0x47)throw new IOException("Transport stream sync");
        packet[0]=size;
        budget.use(n);output.write(head,0,n);
        long offset=n%size;
        byte[] buffer=new byte[32*1024-(32*1024%size)];
        for(int r;(r=input.read(buffer))!=-1;){
            for(int pos=(int)((sync-offset+size)%size);pos<r;pos+=size)
                if(buffer[pos]!=0x47)throw new IOException("Transport stream sync");
            offset=(offset+r)%size;
            budget.use(r);output.write(buffer,0,r);
        }
        if(offset!=0)throw new EOFException("Truncated transport packet");
    }

    private static int detectPacketSize(byte[] head,int n) throws IOException {
        if(n==0)throw new EOFException("Empty transport segment");
        if(head[0]==0x47){
            if(n>=376&&head[188]==0x47)return 188;
            if(n>=408&&head[204]==0x47)return 204;
            if(n<376)return 188;
        }else if(n>=196&&head[4]==0x47&&(n<388||head[196]==0x47)){
            return 192;
        }
        throw new IOException("Transport stream sync");
    }

    static final class TooLarge extends IOException {}
    static final class Budget {
        private long remaining;
        Budget(long remaining){this.remaining=remaining;}
        void use(long count)throws IOException{
            if(count<0||count>remaining)throw new TooLarge();
            remaining-=count;
        }
    }
    private static final class Deadline {
        java.util.function.LongConsumer received=n->{};
        private final long until;
        private final BooleanSupplier cancel;
        Deadline(BooleanSupplier cancel,int seconds){
            this.cancel=cancel;until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        }
        void check() throws InterruptedIOException{
            if(cancel.getAsBoolean()||Thread.currentThread().isInterrupted()||System.nanoTime()-until>=0)
                throw new InterruptedIOException();
        }
    }
    private static final class LimitedInput extends FilterInputStream{
        private final int limit;
        private final Deadline deadline;
        private int read;
        LimitedInput(InputStream in,int limit,Deadline deadline){super(in);this.limit=limit;this.deadline=deadline;}
        @Override public int read()throws IOException{
            deadline.check();int result=in.read();if(result!=-1)count(1);return result;
        }
        @Override public int read(byte[] buf,int offset,int length)throws IOException{
            deadline.check();
            int n=in.read(buf,offset,Math.min(length,limit-read+1));if(n>0)count(n);return n;
        }
        private void count(int n)throws IOException{read+=n;if(read>limit)throw sizeFailure(limit);}
    }
}
