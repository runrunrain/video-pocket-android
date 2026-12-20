package com.dot.videopocket;

/** Distances are measured from touch-down, so reversing a swipe is reversible. */
final class PlaybackSwipe {
    static final int TAP=0, SEEK=1, LIGHT=2, SOUND=3;
    static int direction(float x,float dx,float dy,int width,int slop){
        if(Math.max(Math.abs(dx),Math.abs(dy))<=slop)return TAP;
        if(Math.abs(dx)>=Math.abs(dy))return SEEK;
        return x<width/2f?LIGHT:SOUND;
    }
    static int target(int start,int duration,float dx,int width){
        int span=Math.min(120000,Math.max(0,duration));
        return (int)Math.max(0L,Math.min((long)duration,start+Math.round(dx*span/(double)Math.max(1,width))));
    }
    static float level(float start,float dy,int height){
        return Math.min(1f,Math.max(0f,start-dy/Math.max(1,height)*1.4f));
    }
}
