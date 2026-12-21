package com.dot.videopocket;

import java.io.IOException;
import java.util.Arrays;

final class MediaTracks {
    private final boolean[] audio;
    private int videoIndex=-1,aacIndex=-1;
    private boolean hasVideo,hasAudio;

    MediaTracks(int count){audio=new boolean[count];}

    boolean register(int index,String mime)throws IOException{
        if(mime==null||mime.startsWith("application/")||mime.startsWith("text/"))return false;
        if(Arrays.asList("audio/mp4a-latm","audio/opus","audio/vorbis").contains(mime)){
            audio[index]=true;
            if(aacIndex<0&&"audio/mp4a-latm".equals(mime))aacIndex=index;
        }else if("video/avc".equals(mime)||"video/hevc".equals(mime)){
            if(videoIndex<0)videoIndex=index;
        }else if(!Arrays.asList("video/x-vnd.on2.vp8","video/x-vnd.on2.vp9","video/av01").contains(mime)){
            if(mime.startsWith("audio/"))throw new DownloadFailure("音频格式暂不支持，请选择其他片源");
            throw new IOException("Unsupported track");
        }
        return true;
    }

    void requireRemuxPair()throws IOException{
        if(videoIndex<0||aacIndex<0)throw new IOException("No supported video/AAC pair");
    }
    boolean forRemux(int index){return index==videoIndex||index==aacIndex;}

    void sample(int index,long size){
        if(size<=0)return;
        if(audio[index])hasAudio=true;
        else hasVideo=true;
    }

    void requireSamples()throws IOException{
        if(!hasVideo)throw new DownloadFailure("没有可用的视频数据");
        if(!hasAudio)throw new DownloadFailure("未检测到有效音轨，请选择包含声音的画质或片源");
    }
}
