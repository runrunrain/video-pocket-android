package com.dot.videopocket;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class AuthorizedFileTest {
    private static final String PAGE="https://media.example.com/watch/page?item=2#view";
    private static int checks;
    private interface Action {void run()throws IOException;}

    public static void main(String[] args)throws Exception{
        uri("https://media.example.com/offline/a?grant=1","/offline/a?grant=1");
        uri("https://media.example.com/watch/file","file");
        uri("https://media.example.com/watch/page?grant=1","?grant=1");
        uri("https://MEDIA.EXAMPLE.COM:443/file","HTTPS://MEDIA.EXAMPLE.COM:443/file");
        uri(null,"http://media.example.com/file");
        uri(null,"https://media.example.com:444/file");
        uri(null,"https://other.media.example.com/file");
        uri(null,"//evil.example.net/file");
        uri(null,"https://media.example.com@evil.example.net/file");
        uri(null,"https://a@media.example.com/file");
        uri(null,"/file#fragment");
        uri(null,"file:///tmp/file");
        uri(null," /file");
        uri(null,"/f\\ile");
        uri(null,"https://MEDIA.EXAMPLE.COM:444/file");
        eq(null,AuthorizedFile.sameOrigin("https://doubleclick.net/page","/authorized"));
        eq(null,AuthorizedFile.grant(PAGE,"/file","video/mp4",15,"title"));
        long large=5L*1024*1024*1024;
        eq(large,AuthorizedFile.grant(PAGE,"/file","video/mp4",large,"title").bytes);
        eq(null,AuthorizedFile.grant(PAGE,"/file","application/octet-stream",32,"title"));
        eq(null,AuthorizedFile.grant(PAGE,"/file","video/mp4; charset=utf-8",32,"title"));

        byte[] mp4=new byte[]{0,0,0,16,'f','t','y','p','i','s','o','m',0,0,0,0};
        byte[] webm=new byte[]{0x1a,0x45,(byte)0xdf,(byte)0xa3,(byte)0x87,0x42,(byte)0x82,
            (byte)0x84,'w','e','b','m',0,0,0,0};
        AuthorizedFile.Grant grant=grant("video/mp4",mp4.length);
        eq("title",grant.title);
        eq("video/mp4",grant.mime);
        eq((long)mp4.length,grant.bytes);
        Fake response=new Fake(mp4);
        ByteArrayOutputStream target=new ByteArrayOutputStream();
        AtomicInteger progress=new AtomicInteger(-1);
        AuthorizedFile.transfer(response,grant,target,()->false,progress::set);
        eq("GET",response.getRequestMethod());
        eq(false,response.getInstanceFollowRedirects());
        eq(false,response.getUseCaches());
        eq(null,response.getRequestProperty("Cookie"));
        eq(null,response.getRequestProperty("Referer"));
        eq("identity",response.getRequestProperty("Accept-Encoding"));
        eq(100,progress.get());
        eq(true,Arrays.equals(mp4,target.toByteArray()));

        Fake tail=new Fake(Arrays.copyOfRange(mp4,8,16));
        tail.status=206;tail.range="bytes 8-15/16";tail.tag="tag";
        ByteArrayOutputStream joined=new ByteArrayOutputStream();
        joined.write(mp4,0,8);
        AtomicInteger wire=new AtomicInteger();
        AuthorizedFile.transfer(tail,grant,joined,()->false,progress::set,8,new String[]{"tag"},n->wire.addAndGet((int)n));
        eq("bytes=8-",tail.getRequestProperty("Range"));
        eq("tag",tail.getRequestProperty("If-Range"));
        eq(8,wire.get());
        eq(true,Arrays.equals(mp4,joined.toByteArray()));
        tail.range="bytes 7-15/16";
        fails(()->AuthorizedFile.transfer(tail,grant,joined,()->false,i->{},8,new String[]{"tag"},n->{}));
        tail.range="bytes 8-15/16";tail.tag="changed";
        fails(()->AuthorizedFile.transfer(tail,grant,joined,()->false,i->{},8,new String[]{"tag"},n->{}));
        File file=File.createTempFile("vp-restart",".mp4");
        try{
            try(FileOutputStream output=new FileOutputStream(file,true)){
                output.write(mp4,0,8);
                AuthorizedFile.transfer(new Fake(mp4),grant,output,()->false,i->{},8,new String[]{"tag"},n->{});
            }
            eq(true,Arrays.equals(mp4,java.nio.file.Files.readAllBytes(file.toPath())));
        }finally{file.delete();}
        response=new Fake(webm);
        response.type="video/webm";
        save(response,grant("video/webm",webm.length));

        Fake wrongType=new Fake(mp4);wrongType.type="text/html";
        fails(()->save(wrongType,grant));
        Fake wrongEncoding=new Fake(mp4);wrongEncoding.encoding="gzip";
        fails(()->save(wrongEncoding,grant));
        Fake moved=new Fake(mp4);moved.status=302;
        fails(()->save(moved,grant));
        eq(false,moved.getInstanceFollowRedirects());
        eq(false,moved.opened);
        Fake denied=new Fake(mp4);denied.status=403;
        try{save(denied,grant);throw new AssertionError("403 accepted");}
        catch(DownloadFailure e){eq(true,DownloadFailure.describe(e).contains("HTTP 403"));}
        Fake range=new Fake(mp4);range.status=206;
        fails(()->save(range,grant));
        Fake wrongLength=new Fake(mp4);wrongLength.declared=100;
        fails(()->save(wrongLength,grant));
        Fake truncated=new Fake(Arrays.copyOf(mp4,15));truncated.declared=-1;
        fails(()->save(truncated,grant));
        Fake extra=new Fake(Arrays.copyOf(mp4,17));extra.declared=-1;
        fails(()->save(extra,grant));
        fails(()->save(new Fake(new byte[16]),grant));
        byte[] invalidWebm=webm.clone();invalidWebm[11]='x';
        Fake invalidWebmResponse=new Fake(invalidWebm);invalidWebmResponse.type="video/webm";
        fails(()->save(invalidWebmResponse,grant("video/webm",invalidWebm.length)));
        Fake cancelled=new Fake(mp4);
        fails(()->AuthorizedFile.transfer(cancelled,grant,new ByteArrayOutputStream(),()->true,i->{}));
        eq(false,cancelled.opened);
        System.out.println("AuthorizedFileTest: "+checks+" passed");
    }

    private static AuthorizedFile.Grant grant(String mime,long size){
        return AuthorizedFile.grant(PAGE,"/offline/file?grant=opaque",mime,size," title ");
    }

    private static void save(Fake fake,AuthorizedFile.Grant grant)throws IOException{
        AuthorizedFile.transfer(fake,grant,new ByteArrayOutputStream(),()->false,i->{});
    }

    private static void uri(String expected,String raw){
        eq(expected==null?null:URI.create(expected),AuthorizedFile.sameOrigin(PAGE,raw));
    }

    private static void eq(Object expected,Object actual){
        if(!Objects.equals(expected,actual))throw new AssertionError("Expected "+expected+"; got "+actual);
        checks++;
    }

    private static void fails(Action action)throws IOException{
        try{action.run();}catch(IOException expected){checks++;return;}
        throw new AssertionError("Transfer should have been rejected");
    }

    private static final class Fake extends HttpURLConnection{
        final byte[] bytes;
        int status=200;
        String type="video/mp4",encoding="identity";
        long declared;
        boolean opened;
        String range,tag;
        @Override public String getHeaderField(String key){
            return "Content-Range".equals(key)?range:"ETag".equals(key)?tag:null;
        }
        Fake(byte[] bytes)throws MalformedURLException{
            super(new URL("https://media.example.com/offline/file"));
            this.bytes=bytes;declared=bytes.length;
        }
        @Override public int getResponseCode(){return status;}
        @Override public String getContentType(){return type;}
        @Override public String getContentEncoding(){return encoding;}
        @Override public long getContentLengthLong(){return declared;}
        @Override public InputStream getInputStream(){opened=true;return new ByteArrayInputStream(bytes);}
        @Override public void connect(){}
        @Override public void disconnect(){}
        @Override public boolean usingProxy(){return false;}
    }
}
