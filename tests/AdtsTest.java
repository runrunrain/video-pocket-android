package com.dot.videopocket;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

public final class AdtsTest {
    private static int count;
    private static void check(boolean ok,String reason){count++;if(!ok)throw new AssertionError(reason);}

    /** Builds one ADTS frame: 7-byte header (9 with CRC) followed by a payload of the given size. */
    private static byte[] frame(int payload,int rateIndex,boolean crc,int blocks){
        int length=payload+(crc?9:7);
        byte[] h={(byte)0xff,(byte)(crc?0xf0:0xf1),(byte)(0x40|(rateIndex<<2)),
            (byte)(0x80|((length>>11)&3)),(byte)((length>>3)&0xff),(byte)(((length&7)<<5)|0x1f),(byte)(0xfc|(blocks&3))};
        byte[] out=new byte[length];
        System.arraycopy(h,0,out,0,h.length);
        for(int i=h.length;i<length;i++)out[i]=(byte)(i*31);
        return out;
    }
    private static byte[] join(byte[]... parts){
        int n=0;for(byte[] p:parts)n+=p.length;
        byte[] out=new byte[n];int o=0;
        for(byte[] p:parts){System.arraycopy(p,0,out,o,p.length);o+=p.length;}
        return out;
    }
    private static String reject(byte[] unit){
        try{Adts.frames(unit,0,unit.length);return null;}
        catch(IOException e){return e.getMessage();}
    }

    public static void main(String[] args)throws Exception{
        // Synthetic unit: 7-byte and 9-byte headers, several sampling rates, 13-bit lengths.
        byte[] a=frame(100,4,false,0),b=frame(2500,3,true,0),c=frame(50,7,false,0);
        byte[] unit=join(a,b,c);
        check(Adts.looksLikeAdts(unit,0,unit.length),"detects a unit that starts with ADTS");
        List<Adts.Frame> frames=Adts.frames(unit,0,unit.length);
        check(frames.size()==3,"three frames");
        check(frames.get(0).offset==7&&frames.get(0).size==100&&frames.get(0).sampleRate==44100,"first frame strips 7 bytes at 44.1 kHz");
        check(frames.get(1).offset==107+9&&frames.get(1).size==2500&&frames.get(1).sampleRate==48000,"CRC header is 9 bytes");
        check(frames.get(2).offset==107+2509+7&&frames.get(2).size==50&&frames.get(2).sampleRate==22050,"third frame offset");
        check(frames.get(0).durationUs()==23219&&frames.get(2).durationUs()==46439,"1024 samples per frame");

        // A raw AAC frame from an MP4 source is left alone.
        byte[] raw={0x21,0x00,0x49,(byte)0x90,0x02,(byte)0xc0};
        check(!Adts.looksLikeAdts(raw,0,raw.length)&&!Adts.looksLikeAdts(raw,0,3),"raw AAC is not ADTS");

        // Broken units fail closed instead of writing garbage into the track.
        check("ADTS frame length".equals(reject(join(a,java.util.Arrays.copyOf(b,100)))),"truncated frame");
        check("ADTS syncword".equals(reject(join(a,new byte[]{0x11,0x22,0x33,0x44,0x55,0x66,0x77}))),"lost sync mid-unit");
        byte[] reserved=frame(10,13,false,0);
        check("ADTS sampling rate".equals(reject(reserved)),"reserved sampling rate index");
        check("ADTS raw data blocks".equals(reject(frame(40,4,false,1))),"multiple raw data blocks");
        check("ADTS access unit".equals(reject(new byte[0])),"empty unit");

        // A real access unit from a public 720p HLS transport stream: seven frames, including three
        // 15-byte priming frames, all 44.1 kHz stereo, exactly as the platform extractor delivers them.
        String hex=new String(Files.readAllBytes(Paths.get("tests/fixtures/adts-access-unit.hex")),StandardCharsets.US_ASCII).trim();
        byte[] real=new byte[hex.length()/2];
        for(int i=0;i<real.length;i++)real[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);
        check(real.length==2374,"fixture size");
        frames=Adts.frames(real,0,real.length);
        int[] expected={15,15,15,321,759,587,662};
        check(frames.size()==expected.length,"real unit has seven frames");
        int offset=0,rawBytes=0;
        for(int i=0;i<expected.length;i++){
            Adts.Frame f=frames.get(i);
            check(f.offset==offset+7&&f.size==expected[i]-7&&f.sampleRate==44100,"real frame "+i);
            offset+=expected[i];rawBytes+=f.size;
        }
        check(offset==real.length&&rawBytes==real.length-7*expected.length,"every byte of the unit is accounted for");
        long end=0;for(Adts.Frame f:frames)end+=f.durationUs();
        check(end==7*23219,"seven frames span about 162 ms");
        System.out.println(count+" ADTS frame checks passed");
    }
}
