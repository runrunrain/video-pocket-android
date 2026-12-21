package com.dot.videopocket;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;

/** Private immutable snapshot of the selected VOD, never a fresh playlist mixed with old data. */
final class PendingHls {
    URI uri;
    ClearHls.Plan plan;
    String quality,category,page,title,profile;
    long limit;
    PendingHls(URI uri,ClearHls.Plan plan,String quality,String category,String page,String title,String profile,long limit){
        this.uri=uri;this.plan=plan;this.quality=quality;this.category=category;
        this.page=page;this.title=title;this.profile=profile;this.limit=limit;
    }
    void save(File dest)throws IOException{
        File tmp=new File(dest+".new");
        try(FileOutputStream file=new FileOutputStream(tmp);
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(file))){
            out.writeUTF(uri.toString());out.writeUTF(quality);out.writeUTF(category);
            out.writeUTF(page==null?"":page);out.writeUTF(title==null?"":title);
            out.writeUTF(profile);out.writeLong(limit);
            out.writeUTF(plan.initialization==null?"":plan.initialization.toString());
            out.writeInt(plan.segments.size());
            for(int i=0;i<plan.segments.size();i++){
                out.writeUTF(plan.segments.get(i).toString());out.writeDouble(plan.durations[i]);
            }
            out.flush();file.getFD().sync();
        }
        Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    static PendingHls load(File src)throws IOException{
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(src)))){
            URI uri=URI.create(in.readUTF());
            String quality=in.readUTF(),category=in.readUTF(),page=in.readUTF(),title=in.readUTF(),profile=in.readUTF();
            long limit=in.readLong();
            String init=in.readUTF();
            int count=in.readInt();
            if(count<1||count>ClearHls.MAX_SEGMENTS||limit<=0)throw new IOException("Invalid job");
            List<URI> urls=new ArrayList<>();
            List<Double> durations=new ArrayList<>();
            for(int i=0;i<count;i++){
                urls.add(URI.create(in.readUTF()));durations.add(in.readDouble());
            }
            ClearHls.Plan plan=new ClearHls.Plan(init.isEmpty()?null:URI.create(init),
                init.isEmpty()?ClearHls.TS:ClearHls.FMP4,durations,urls);
            return new PendingHls(uri,plan,quality,category,page.isEmpty()?null:page,title,profile,limit);
        }
    }
}
