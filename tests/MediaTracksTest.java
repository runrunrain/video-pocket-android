package com.dot.videopocket;

import java.io.IOException;

public final class MediaTracksTest {
    public static void main(String[] args)throws IOException{
        for(int a=0;a<=1;a++){
            MediaTracks tracks=new MediaTracks(4);
            for(int i=0;i<2;i++)tracks.register(i,i==a?"audio/mp4a-latm":"video/avc");
            tracks.register(2,"audio/mp4a-latm");
            if(tracks.register(3,"application/id3"))throw new AssertionError();
            tracks.requireRemuxPair();
            if(!tracks.forRemux(0)||!tracks.forRemux(1)||tracks.forRemux(2))throw new AssertionError();
            tracks.sample(1-a,50);
            tracks.sample(a,0);
            reject(tracks);
            tracks.sample(a,20);
            tracks.requireSamples();
        }
        MediaTracks source=new MediaTracks(2);
        source.register(0,"video/hevc");
        source.sample(0,30);
        reject(source);
        source.register(1,"audio/opus");
        source.sample(1,15);
        source.requireSamples();
        try{source.requireRemuxPair();throw new AssertionError("Must retain original TS");}
        catch(IOException expected){}
        MediaTracks audioOnly=new MediaTracks(1);
        audioOnly.register(0,"audio/vorbis");
        audioOnly.sample(0,20);
        reject(audioOnly);
        System.out.println("Media track checks passed");
    }
    private static void reject(MediaTracks tracks)throws IOException{
        try{tracks.requireSamples();throw new AssertionError("Accepted incomplete media");}
        catch(DownloadFailure expected){}
    }
}
