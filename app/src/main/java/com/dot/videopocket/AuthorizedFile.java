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
        if(url==null||(!"video/mp4".equals(mime)&&!"video/webm".equals(mime))||bytes<16)
            return null;
        return new Grant(url,mime,BrowserActionPolicy.label(rawTitle),bytes);
    }

    static void download(Grant grant,File partial,CacheQueue.Task task)throws IOException{
        BooleanSupplier cancel=()->task.cancelled.get()||task.suspended;
        if(grant==null)throw new IOException("Invalid file grant");
        String[] validator={null};
        for(int attempt=0;;attempt++){
            Retry.awaitForeground(task);
            if(task.cancelled.get())throw new InterruptedIOException();
            if(CookieHandler.getDefault()!=null)throw new IOException("Ambient cookies are not supported");
            long offset=validator[0]==null?0:partial.length();
            if(offset>=grant.bytes)offset=0;
            HttpsURLConnection connection=(HttpsURLConnection)grant.url.toURL().openConnection();
            try(FileOutputStream output=new FileOutputStream(partial,offset>0)){
                transfer(connection,grant,output,cancel,task.progress::set,offset,validator,task.rate::add);
                output.getFD().sync();
                return;
            }catch(IOException e){
                if(task.cancelled.get()||!Retry.transientError(e))throw e;
                if(attempt>=6&&Retry.badResponse(e))throw e;
            }finally{connection.disconnect();}
            if(!task.suspended)Retry.waitFor(task,attempt);
        }
    }

    static void transfer(HttpURLConnection connection,Grant grant,OutputStream output,
                         BooleanSupplier cancel,IntConsumer progress)throws IOException{
        transfer(connection,grant,output,cancel,progress,0,new String[1],n->{});
    }
    static void transfer(HttpURLConnection connection,Grant grant,OutputStream output,
                         BooleanSupplier cancel,IntConsumer progress,long offset,String[] validator,
                         java.util.function.LongConsumer received)throws IOException{
        final long started=System.nanoTime();
        check(cancel,started);
        connection.setRequestMethod("GET");
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(IO_TIMEOUT);connection.setReadTimeout(IO_TIMEOUT);
        connection.setRequestProperty("Accept",grant.mime);
        connection.setRequestProperty("Accept-Encoding","identity");
        if(offset>0){
            connection.setRequestProperty("Range","bytes="+offset+"-");
            connection.setRequestProperty("If-Range",validator[0]);
        }
        int status=connection.getResponseCode();
        String tag=connection.getHeaderField("ETag");
        if(status==206&&offset>0){
            String expected="bytes "+offset+"-"+(grant.bytes-1)+"/"+grant.bytes;
            if(!expected.equals(connection.getHeaderField("Content-Range"))||
                (tag!=null&&!tag.equals(validator[0])))throw new DownloadFailure("续传位置或文件版本已变化");
        }else if(status==200){
            if(offset>0){
                ((FileOutputStream)output).getChannel().truncate(0);
                offset=0;
            }
            validator[0]=tag!=null&&tag.startsWith("\"")&&tag.endsWith("\"")?tag:null;
        }else throw new DownloadFailure(DownloadFailure.http(status));
        String type=connection.getContentType();
        if(type==null||!grant.mime.equals(type.split(";",2)[0].trim().toLowerCase(Locale.ROOT)))
            throw new DownloadFailure("响应类型与站点授权的视频格式不符");
        String encoding=connection.getContentEncoding();
        if(encoding!=null&&!"identity".equalsIgnoreCase(encoding))throw new IOException("Unexpected encoding");
        long declared=connection.getContentLengthLong();
        if(declared>=0&&declared!=grant.bytes-offset)throw new DownloadFailure("文件大小与站点授权信息不符");

        try(DataInputStream input=new DataInputStream(new MeteredInput(connection.getInputStream(),grant.bytes-offset,received))){
            long done=offset;
            if(offset==0){
                byte[] header=new byte[(int)Math.min(grant.bytes,HEADER_LIMIT)];
                readFully(input,header,cancel,started);
                if(!validHeader(header,grant))throw new DownloadFailure("文件头与授权的 MP4 或 WebM 格式不匹配");
                output.write(header);
                done=header.length;
            }
            int last=(int)(done*100.0/grant.bytes);
            progress.accept(Math.min(last,99));
            byte[] block=new byte[32*1024];
            while(done<grant.bytes){
                check(cancel,started);
                int n=input.read(block,0,(int)Math.min(block.length,grant.bytes-done));
                if(n<0)throw new EOFException("Incomplete video");
                if(n==0)continue;
                output.write(block,0,n);done+=n;
                int percent=(int)(done*100.0/grant.bytes);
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
