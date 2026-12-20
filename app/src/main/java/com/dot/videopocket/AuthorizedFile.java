package com.dot.videopocket;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import javax.net.ssl.HttpsURLConnection;

/** Consumes an explicit, one-time first-party file grant. Does not use a WebView session. */
final class AuthorizedFile {
    private static final long MAX_BYTES=512L*1024*1024;
    private static final int HEADER_LIMIT=4096;
    private static final int IO_TIMEOUT=10_000;

    private AuthorizedFile(){}

    static URI sameOrigin(String page,String raw){
        URI base=Policy.https(page);
        if(base==null||Policy.isAd(base.getHost())||raw==null||raw.isEmpty()||raw.length()>8192
            ||!raw.equals(raw.trim())||raw.indexOf('\\')>=0)return null;
        try{
            URI reference=URI.create(raw);
            if(reference.getRawFragment()!=null)return null;
            URI resolved;
            // Java URI.resolve("?query") otherwise drops the final path component.
            if(raw.charAt(0)=='?'){
                String b=base.toString();
                int end=b.length();
                int query=b.indexOf('?'),fragment=b.indexOf('#');
                if(query>=0)end=Math.min(end,query);
                if(fragment>=0)end=Math.min(end,fragment);
                resolved=URI.create(b.substring(0,end)+raw);
            }else{
                resolved=base.resolve(reference);
            }
            URI checked=Policy.https(resolved.toASCIIString());
            if(checked==null||!base.getHost().equalsIgnoreCase(checked.getHost())||checked.getRawFragment()!=null)
                return null;
            String ascii=checked.toASCIIString();
            return URI.create("https"+ascii.substring(ascii.indexOf(':')));
        }catch(IllegalArgumentException e){return null;}
    }

    static final class Grant {
        final URI url;
        final String mime,title;
        final long bytes;
        private Grant(URI url,String mime,String title,long bytes){
            this.url=url;this.mime=mime;this.title=title;this.bytes=bytes;
        }
    }

    static Grant grant(String page,String rawUrl,String rawMime,long bytes,String rawTitle){
        URI url=sameOrigin(page,rawUrl);
        String mime=rawMime==null?"":rawMime.trim().toLowerCase(Locale.ROOT);
        if(url==null||(!"video/mp4".equals(mime)&&!"video/webm".equals(mime))||bytes<16||bytes>MAX_BYTES)
            return null;
        return new Grant(url,mime,BrowserActionPolicy.label(rawTitle),bytes);
    }

    static void download(Grant grant,File partial,BooleanSupplier cancel,IntConsumer progress)throws IOException{
        if(grant==null)throw new IOException("Invalid file grant");
        // Android WebView stores cookies separately. If a Java-wide cookie handler is ever installed,
        // fail closed rather than risk sharing a session with this bearer-only file request.
        if(CookieHandler.getDefault()!=null)throw new IOException("Ambient cookies are not supported");
        HttpsURLConnection connection=(HttpsURLConnection)grant.url.toURL().openConnection();
        try(FileOutputStream output=new FileOutputStream(partial)){
            transfer(connection,grant,output,cancel,progress);
            output.getFD().sync();
        }finally{connection.disconnect();}
    }

    static void transfer(HttpURLConnection connection,Grant grant,OutputStream output,
                         BooleanSupplier cancel,IntConsumer progress)throws IOException{
        final long started=System.nanoTime();
        check(cancel,started);
        connection.setRequestMethod("GET");
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(IO_TIMEOUT);connection.setReadTimeout(IO_TIMEOUT);
        connection.setRequestProperty("Accept",grant.mime);
        connection.setRequestProperty("Accept-Encoding","identity");
        if(connection.getResponseCode()!=200)throw new IOException("The file grant was rejected");
        String type=connection.getContentType();
        if(type==null||!grant.mime.equals(type.split(";",2)[0].trim().toLowerCase(Locale.ROOT)))
            throw new IOException("Unexpected media type");
        String encoding=connection.getContentEncoding();
        if(encoding!=null&&!"identity".equalsIgnoreCase(encoding))throw new IOException("Unexpected encoding");
        long declared=connection.getContentLengthLong();
        if(declared>=0&&declared!=grant.bytes)throw new IOException("Unexpected content length");

        try(DataInputStream input=new DataInputStream(connection.getInputStream())){
            byte[] header=new byte[(int)Math.min(grant.bytes,HEADER_LIMIT)];
            readFully(input,header,cancel,started);
            if(!validHeader(header,grant))throw new IOException("Not a supported media container");
            output.write(header);
            long done=header.length;
            int last=(int)(done*100/grant.bytes);
            progress.accept(Math.min(last,99));
            byte[] block=new byte[32*1024];
            while(done<grant.bytes){
                check(cancel,started);
                int n=input.read(block,0,(int)Math.min(block.length,grant.bytes-done));
                if(n<0)throw new EOFException("Incomplete video");
                if(n==0)continue;
                output.write(block,0,n);done+=n;
                int percent=(int)(done*100/grant.bytes);
                if(percent!=last){last=percent;progress.accept(Math.min(percent,99));}
            }
            check(cancel,started);
            if(input.read()!=-1)throw new IOException("Video exceeded the grant size");
            check(cancel,started);
        }
        progress.accept(100);
    }

    private static void readFully(InputStream input,byte[] all,BooleanSupplier cancel,long started)throws IOException{
        for(int offset=0;offset<all.length;){
            check(cancel,started);
            int n=input.read(all,offset,all.length-offset);
            if(n<0)throw new EOFException("Incomplete video");
            offset+=n;
        }
    }

    private static void check(BooleanSupplier cancel,long started)throws InterruptedIOException{
        if(cancel.getAsBoolean()||Thread.currentThread().isInterrupted()||
            System.nanoTime()-started>=TimeUnit.MINUTES.toNanos(10))
            throw new InterruptedIOException("File save cancelled or timed out");
    }

    private static boolean validHeader(byte[] bytes,Grant grant){
        if("video/mp4".equals(grant.mime)){
            long size=0;
            for(int i=0;i<4;i++)size=(size<<8)|(bytes[i]&255);
            return size>=16&&size<=grant.bytes&&tag(bytes,4,"ftyp");
        }
        if((bytes[0]&255)!=0x1a||(bytes[1]&255)!=0x45||(bytes[2]&255)!=0xdf||(bytes[3]&255)!=0xa3)return false;
        int[] pos={4};
        long size=vint(bytes,pos,bytes.length,false);
        if(size<0||size>bytes.length-pos[0])return false;
        int end=pos[0]+(int)size;
        while(pos[0]<end){
            long id=vint(bytes,pos,end,true);
            long length=vint(bytes,pos,end,false);
            if(id<0||length<0||length>end-pos[0])return false;
            if(id==0x4282)return length==4&&tag(bytes,pos[0],"webm");
            pos[0]+=(int)length;
        }
        return false;
    }

    private static long vint(byte[] bytes,int[] pos,int limit,boolean withMarker){
        if(pos[0]>=limit)return -1;
        int b=bytes[pos[0]++]&255;
        int mask=128,length=1;
        while(mask!=0&&(b&mask)==0){mask>>=1;length++;}
        if(mask==0||length>(withMarker?4:8)||length-1>limit-pos[0])return -1;
        long value=withMarker?b:(b&(mask-1));
        for(int i=1;i<length;i++)value=(value<<8)|(bytes[pos[0]++]&255);
        if(!withMarker&&value==(1L<<(length*7))-1)return -1;
        return value;
    }

    private static boolean tag(byte[] bytes,int offset,String tag){
        return new String(bytes,offset,tag.length(),StandardCharsets.US_ASCII).equals(tag);
    }
}
