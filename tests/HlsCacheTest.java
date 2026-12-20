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
            HlsCache.Budget budget=new HlsCache.Budget(HlsCache.MEDIA_LIMIT);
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
