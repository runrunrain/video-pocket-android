package com.dot.videopocket;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;

public final class HlsCacheTest {
    private static int count;
    private static final URI BASE=URI.create("https://example.org/fixtures/master.m3u8");
    public static void main(String[] args)throws Exception{
        if(args.length==3&&"--assemble-fixture".equals(args[0])){
            assemble(Paths.get(args[1]),Paths.get(args[2]));
            return;
        }
        byte[] metadata=new byte[8], data={10,11,12,13,14,15};
        byte[] ftyp=box("ftyp",metadata), moov=box("moov",metadata), moof=box("moof",metadata), mdat=box("mdat",data);
        byte[] init=join(ftyp,moov), segment=join(moof,mdat);
        match(init,true,init.length);
        match(segment,false,segment.length);
        match(join(box("styp",metadata),segment,segment),false,1024);
        match(join(box("sidx",metadata),init),true,1024);
        reject(init,false,1024);
        reject(segment,true,1024);
        reject(join(moov,ftyp),true,1024);
        reject(join(ftyp,moov,moov),true,1024);
        reject(join(moof,moof,mdat),false,1024);
        reject(join(moof,box("free",metadata),mdat),false,1024);
        reject(join(moof,mdat,moof),false,1024);
        reject(mdat,false,1024);
        reject(Arrays.copyOf(segment,segment.length-1),false,1024);
        reject(Arrays.copyOf(init,init.length-1),true,1024);
        reject(init,true,init.length-1);
        reject(new byte[0],true,1024);
        reject(new byte[0],false,1024);
        reject(box("pssh",metadata),true,1024);
        reject(join(ftyp,box("moov",box("pssh",metadata))),true,1024);
        reject(join(box("moof",box("senc",metadata)),mdat),false,1024);
        match(join(moof,box("mdat","ordinary senc bytes".getBytes(StandardCharsets.US_ASCII))),false,1024);
        System.out.println(count+" fMP4 cache checks passed");
        ts();
    }
    /** Realistic 188-byte packets, plus the 192 (M2TS) and 204 (FEC) variants. */
    private static byte[] transport(int size,int packets)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(int p=0;p<packets;p++){
            byte[] packet=new byte[size];
            Arrays.fill(packet,(byte)(0x31+p));
            if(size==192){packet[0]=0x21;packet[1]=0x00;packet[2]=0x01;packet[3]=0x00;packet[4]=0x47;}
            else{packet[0]=0x47;if(size==204)Arrays.fill(packet,188,204,(byte)0xff);}
            out.write(packet);
        }
        return out.toByteArray();
    }
    private static void copyTs(byte[] bytes,ByteArrayOutputStream out,int[] packet,long max)throws IOException{
        HlsCache.copyTs(new ByteArrayInputStream(bytes),out,new HlsCache.Budget(max),packet);
    }
    private static void matchTs(byte[] bytes,int[] packet)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        copyTs(bytes,out,packet,1<<20);
        if(!Arrays.equals(bytes,out.toByteArray()))throw new AssertionError("TS bytes changed");
        count++;
    }
    private static void rejectTs(byte[] bytes,int[] packet)throws IOException{
        try{matchTs(bytes,packet);}catch(IOException expected){count++;return;}
        throw new AssertionError("Invalid TS segment was accepted");
    }
    private static void eq(Object want,Object got){
        if(!java.util.Objects.equals(want,got))throw new AssertionError("expected="+want+", got="+got);
        count++;
    }
    private static void ts()throws IOException{
        int[] packet={0};
        byte[] stream=transport(188,7);
        matchTs(stream,packet);
        if(packet[0]!=188)throw new AssertionError("188-byte detection");
        matchTs(stream,packet);
        rejectTs(transport(192,7),packet);
        packet[0]=0;
        matchTs(transport(192,7),packet);
        if(packet[0]!=192)throw new AssertionError("192-byte detection");
        packet[0]=0;
        matchTs(transport(204,7),packet);
        if(packet[0]!=204)throw new AssertionError("204-byte detection");
        packet[0]=0;
        matchTs(transport(188,1),packet);
        rejectTs("<!DOCTYPE html><html><body>404 Not Found</body></html>".getBytes(StandardCharsets.US_ASCII),packet);
        rejectTs(new byte[0],packet);
        rejectTs(Arrays.copyOf(stream,stream.length-100),packet);
        byte[] lost=stream.clone();
        lost[188*3]=0;
        rejectTs(lost,packet);
        byte[] bogus=transport(188,7);
        bogus[0]=0x50;
        rejectTs(bogus,packet);
        packet[0]=0;
        rejectTs(transport(192,1),packet);
        packet[0]=0;
        boolean budgetHeld=false;
        try{copyTs(stream,new ByteArrayOutputStream(),packet,188*3);}catch(IOException expected){budgetHeld=true;}
        if(!budgetHeld)throw new AssertionError("Budget ignored");
        count++;
        long gib=1024L*1024*1024;
        HlsCache.Budget large=new HlsCache.Budget(8*gib);
        large.use(5*gib);
        large.use(3*gib);
        try{large.use(1);throw new AssertionError("Exceeded limit by one byte");}
        catch(HlsCache.TooLarge expected){count++;}
        HlsCache.Budget unlimited=new HlsCache.Budget(Long.MAX_VALUE);
        unlimited.use(9*gib);
        unlimited.use(1);
        count++;
        eq("https://cn.example.com/",HlsCache.refererOrigin("https://CN.example.com/view_video.php?viewkey=ph_1#top"));
        eq("https://www.example.org/",HlsCache.refererOrigin("https://www.example.org:443/"));
        eq(null,HlsCache.refererOrigin(null));
        eq(null,HlsCache.refererOrigin("http://www.example.org/"));
        eq(null,HlsCache.refererOrigin("https://doubleclick.net/"));
        eq(null,HlsCache.refererOrigin("https://user@www.example.org/"));
        System.out.println(count+" MPEG-TS cache checks passed in total");
    }
    private static byte[] box(String type,byte[] payload)throws IOException{
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        DataOutputStream data=new DataOutputStream(output);
        data.writeInt(payload.length+8);data.writeBytes(type);data.write(payload);return output.toByteArray();
    }
    private static byte[] join(byte[]... all)throws IOException{
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        for(byte[] part:all)output.write(part);
        return output.toByteArray();
    }
    private static void match(byte[] bytes,boolean init,long max)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        HlsCache.copyPart(new ByteArrayInputStream(bytes),out,init,new HlsCache.Budget(max));
        if(!Arrays.equals(bytes,out.toByteArray()))throw new AssertionError("Part bytes changed");
        count++;
    }
    private static void reject(byte[] bytes,boolean init,long max)throws IOException{
        try{match(bytes,init,max);}catch(IOException expected){count++;return;}
        throw new AssertionError("Invalid part was accepted");
    }
    private static void assemble(Path fixture,Path output)throws Exception{
        if(!Files.isDirectory(fixture))throw new IOException("Missing fixture");
        Files.createDirectories(output);
        String master=text(fixture,BASE);
        java.util.List<ClearHls.Variant> variants=ClearHls.variants(BASE,master);
        if(variants.size()!=2)throw new AssertionError("Expected two exposed qualities");
        for(ClearHls.Variant variant:variants){
            ClearHls.Plan plan=ClearHls.media(variant.uri,text(fixture,variant.uri));
            String height=variant.label.substring(0,variant.label.indexOf('p'));
            HlsCache.Budget budget=new HlsCache.Budget(Long.MAX_VALUE);
            try(OutputStream video=Files.newOutputStream(output.resolve(height+".mp4"))){
                copy(fixture,plan.initialization,video,true,budget);
                for(URI part:plan.segments)copy(fixture,part,video,false,budget);
            }
        }
    }

    private static Path local(Path fixture,URI uri)throws IOException{
        if(!uri.getPath().startsWith("/fixtures/"))throw new IOException("Fixture path");
        String path=uri.getPath().substring("/fixtures/".length());
        Path route=fixture.resolve(path).normalize();
        if(!route.startsWith(fixture.normalize()))throw new IOException("Fixture path");
        return route;
    }
    private static String text(Path fixture,URI uri)throws IOException{
        return new String(Files.readAllBytes(local(fixture,uri)),StandardCharsets.UTF_8);
    }
    private static void copy(Path fixture,URI part,OutputStream output,boolean init,HlsCache.Budget budget)throws IOException{
        try(InputStream input=Files.newInputStream(local(fixture,part))){HlsCache.copyPart(input,output,init,budget);}
    }
}
