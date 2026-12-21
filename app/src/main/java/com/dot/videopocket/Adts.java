package com.dot.videopocket;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * AAC in a transport stream arrives as ADTS frames, and the platform extractor hands whole access
 * units of several frames to the muxer with their headers intact. An MP4 {@code mp4a} track declares
 * raw AAC and stores one frame per sample, so the headers are parsed here and the frames split before
 * they reach the muxer; writing the units as they come produces a track decoders treat as silence.
 */
final class Adts {
    static final long SAMPLES_PER_FRAME=1024;
    static final int[] RATES={96000,88200,64000,48000,44100,32000,24000,22050,16000,12000,11025,8000,7350};

    /** One raw AAC frame inside an access unit. */
    static final class Frame {
        /** Offset of the raw frame inside the access unit, after its ADTS header. */
        final int offset,size,sampleRate;
        Frame(int offset,int size,int sampleRate){this.offset=offset;this.size=size;this.sampleRate=sampleRate;}
        long durationUs(){return SAMPLES_PER_FRAME*1_000_000L/sampleRate;}
    }

    private Adts(){}

    /** True when the bytes at {@code pos} start with an ADTS syncword rather than a raw AAC frame. */
    static boolean looksLikeAdts(byte[] data,int pos,int end){
        return pos+7<=end&&(data[pos]&0xff)==0xff&&(data[pos+1]&0xf6)==0xf0;
    }

    /** Splits an ADTS access unit into raw frames; fails closed on a broken or truncated frame. */
    static List<Frame> frames(byte[] data,int pos,int end)throws IOException{
        List<Frame> out=new ArrayList<>();
        while(pos<end){
            if(!looksLikeAdts(data,pos,end))throw new IOException("ADTS syncword");
            // protection_absent = 0 adds a 16-bit CRC to the 7-byte header.
            int header=(data[pos+1]&1)==0?9:7;
            int rate=(data[pos+2]>>2)&0xf;
            if(rate>=RATES.length)throw new IOException("ADTS sampling rate");
            if((data[pos+6]&3)!=0)throw new IOException("ADTS raw data blocks");
            int length=((data[pos+3]&3)<<11)|((data[pos+4]&0xff)<<3)|((data[pos+5]>>5)&7);
            if(length<=header||pos+length>end)throw new IOException("ADTS frame length");
            out.add(new Frame(pos+header,length-header,RATES[rate]));
            pos+=length;
        }
        if(out.isEmpty())throw new IOException("ADTS access unit");
        return out;
    }
}
