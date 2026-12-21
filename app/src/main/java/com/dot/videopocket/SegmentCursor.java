package com.dot.videopocket;

import java.io.*;
import java.nio.file.*;

final class SegmentCursor {
    int count,packet;
    long bytes;

    static SegmentCursor load(File marker,File data,int max)throws IOException{
        SegmentCursor c=new SegmentCursor();
        if(marker==null||!marker.isFile())return c;
        try(DataInputStream in=new DataInputStream(new FileInputStream(marker))){
            c.count=in.readInt();c.bytes=in.readLong();c.packet=in.readInt();
            if(c.count<1||c.count>max||c.bytes<=0||c.bytes>data.length()||
                (c.packet!=0&&c.packet!=188&&c.packet!=192&&c.packet!=204))return new SegmentCursor();
        }catch(EOFException incomplete){return new SegmentCursor();}
        return c;
    }
    static void save(File marker,int count,long bytes,int packet)throws IOException{
        File tmp=new File(marker+".new");
        try(FileOutputStream file=new FileOutputStream(tmp);DataOutputStream out=new DataOutputStream(file)){
            out.writeInt(count);out.writeLong(bytes);out.writeInt(packet);file.getFD().sync();
        }
        Files.move(tmp.toPath(),marker.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
}
