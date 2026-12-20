package com.dot.videopocket;

import java.io.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import javax.net.ssl.HttpsURLConnection;

/**
 * Fetches only explicit, validated HTTPS HLS resources; no WebView session, redirects or keys.
 * Sends the page origin as Referer because many CDNs only serve segments to player requests.
 */
final class HlsCache {
    private static final int PLAYLIST_LIMIT=512*1024;
    static final int MEDIA_LIMIT=512*1024*1024;
    private static final int PART_LIMIT=32*1024*1024;
    private static final int TOTAL_SECONDS=3600;

    static String playlist(URI uri,String referer,BooleanSupplier cancel) throws IOException {
        Deadline deadline=new Deadline(cancel,30);
        return fetch(uri,PLAYLIST_LIMIT,deadline,referer,in->{
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            byte[] bytes=new byte[8192];
            for(int n;(n=in.read(bytes))!=-1;)data.write(bytes,0,n);
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data.toByteArray())).toString();
        });
    }

    static void download(ClearHls.Plan plan,File output,String referer,BooleanSupplier cancel,IntConsumer progress) throws IOException{
        Deadline deadline=new Deadline(cancel,TOTAL_SECONDS);
        try(FileOutputStream file=new FileOutputStream(output)){
            Budget budget=new Budget(MEDIA_LIMIT);
            if(plan.initialization!=null)
                fetch(plan.initialization,PART_LIMIT,deadline,referer,in->{copyPart(in,file,true,budget);return null;});
            int[] packet={0};
            int n=plan.segments.size(), i=0;
            boolean fmp4=plan.initialization!=null;
            for(URI segment:plan.segments){
                deadline.check();
                fetch(segment,PART_LIMIT,deadline,referer,in->{
                    if(fmp4)copyPart(in,file,false,budget);else copyTs(in,file,budget,packet);
                    return null;
                });
                progress.accept(++i*100/n);
            }
            file.getFD().sync();
        }
    }

    private interface Reader<T> { T read(InputStream in) throws IOException; }
    private static <T> T fetch(URI uri,int limit,Deadline deadline,String referer,Reader<T> reader) throws IOException{
        deadline.check();
        if(uri==null||Policy.https(uri.toString())==null||Policy.isAd(uri.getHost()))throw new IOException("URL");
        HttpsURLConnection connection=(HttpsURLConnection)uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept-Encoding","identity");
        String origin=refererOrigin(referer);
        if(origin!=null)connection.setRequestProperty("Referer",origin);
        connection.setConnectTimeout(10_000);connection.setReadTimeout(10_000);
        try{
            if(connection.getResponseCode()!=200)throw new IOException("HTTP");
            long length=connection.getContentLengthLong();
            if(length>limit)throw new IOException("Size");
            try(InputStream raw=connection.getInputStream()){
                LimitedInput in=new LimitedInput(raw,limit,deadline);
                T result=reader.read(in);
                if(length>=0&&in.read!=length)throw new EOFException("Response length");
                return result;
            }
        }finally{connection.disconnect();}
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
        if(n==0)throw new IOException("Empty transport segment");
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
        if(offset!=0)throw new IOException("Truncated transport packet");
    }

    private static int detectPacketSize(byte[] head,int n) throws IOException {
        if(n==0)throw new IOException("Empty transport segment");
        if(head[0]==0x47){
            if(n>=376&&head[188]==0x47)return 188;
            if(n>=408&&head[204]==0x47)return 204;
            if(n<376)return 188;
        }else if(n>=196&&head[4]==0x47&&(n<388||head[196]==0x47)){
            return 192;
        }
        throw new IOException("Transport stream sync");
    }

    static final class Budget {
        private long remaining;
        Budget(long remaining){this.remaining=remaining;}
        void use(long count)throws IOException{
            if(count<0||count>remaining)throw new IOException("Total size");
            remaining-=count;
        }
    }
    private static final class Deadline {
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
        private void count(int n)throws IOException{read+=n;if(read>limit)throw new IOException("Size");}
    }
}
