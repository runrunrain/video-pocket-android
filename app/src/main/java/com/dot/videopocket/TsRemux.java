package com.dot.videopocket;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.BooleanSupplier;

/**
 * Lossless MPEG-TS to MP4 remux with the platform extractor and muxer: samples are
 * copied, never decoded or re-encoded. AAC arrives as ADTS access units of several frames, so
 * it is split into one raw frame per MP4 sample (see {@link Adts}). Any failure leaves the
 * target deleted so the caller can keep the transport stream instead of a broken MP4.
 */
final class TsRemux {
    private static final int MIN_BUFFER=4*1024*1024, MAX_BUFFER=64*1024*1024;

    private TsRemux(){}

    static void toMp4(File source,File target,long limit,BooleanSupplier cancel) throws IOException {
        MediaExtractor extractor=new MediaExtractor();
        MediaMuxer muxer=null;
        boolean finished=false;
        try{
            long bytes=source.length();
            if(bytes<188||bytes>limit)throw new IOException("Source size");
            extractor.setDataSource(source.getAbsolutePath());
            int count=extractor.getTrackCount();
            MediaTracks tracks=new MediaTracks(count);
            for(int i=0;i<count;i++)
                tracks.register(i,extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME));
            tracks.requireRemuxPair();
            muxer=new MediaMuxer(target.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] index=new int[count];
            int aacTrack=-1,capacity=MIN_BUFFER;
            for(int i=0;i<count;i++){
                index[i]=-1;
                if(!tracks.forRemux(i))continue;
                MediaFormat format=extractor.getTrackFormat(i);
                if(!format.containsKey("csd-0"))throw new IOException("Codec data is missing");
                if(format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    capacity=Math.max(capacity,format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                index[i]=muxer.addTrack(format);
                extractor.selectTrack(i);
                if("audio/mp4a-latm".equals(format.getString(MediaFormat.KEY_MIME)))aacTrack=i;
            }
            muxer.start();
            ByteBuffer[] holder={ByteBuffer.allocate(Math.min(capacity,MAX_BUFFER))};
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long written=0;
            for(;;){
                if(cancel.getAsBoolean())throw new IOException("Cancelled");
                int track=extractor.getSampleTrackIndex();
                if(track<0)break;
                int size=readSample(extractor,holder);
                int flags=extractor.getSampleFlags();
                if((flags&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)throw new IOException("Encrypted sample");
                long time=extractor.getSampleTime();
                int sync=(flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                if(track!=aacTrack||!holder[0].hasArray()||!Adts.looksLikeAdts(holder[0].array(),0,size)){
                    info.set(0,size,time,sync);
                    muxer.writeSampleData(index[track],holder[0],info);
                    if(size>limit-written)throw new IOException("Output size");
                    written+=size;
                }else{
                    // ADTS frames from a transport stream: one MP4 sample per raw frame, 1024 samples apart.
                    for(Adts.Frame frame:Adts.frames(holder[0].array(),0,size)){
                        info.set(frame.offset,frame.size,time,sync);
                        holder[0].position(0);
                        muxer.writeSampleData(index[track],holder[0],info);
                        if(frame.size>limit-written)throw new IOException("Output size");
                        written+=frame.size;
                        time+=frame.durationUs();
                    }
                }
                extractor.advance();
            }
            if(written==0)throw new IOException("No samples");
            muxer.stop();
            if(target.length()>limit)throw new IOException("Output size");
            finished=true;
        }catch(IllegalStateException|IllegalArgumentException e){
            throw new IOException("Remux failed",e);
        }finally{
            extractor.release();
            if(muxer!=null)muxer.release();
            if(!finished&&!target.delete())target.deleteOnExit();
        }
    }

    /** Re-reads the current sample into a larger buffer when the extractor reports the buffer is too small. */
    private static int readSample(MediaExtractor extractor,ByteBuffer[] holder) throws IOException {
        for(int attempt=0;;attempt++){
            try{
                int size=extractor.readSampleData(holder[0],0);
                if(size>=0)return size;
                throw new IllegalStateException("Sample buffer");
            }catch(IllegalStateException|IllegalArgumentException e){
                int capacity=holder[0].capacity();
                if(attempt>=4||capacity*2L>MAX_BUFFER)throw new IOException("Sample buffer",e);
                holder[0]=ByteBuffer.allocate(capacity*2);
            }
        }
    }
}
