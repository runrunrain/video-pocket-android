package com.dot.videopocket;

import static com.dot.videopocket.PlaybackSwipe.*;

final class PlaybackSwipeTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        check(direction(40,6,7,100,8)==TAP);
        check(direction(40,10,-20,100,8)==LIGHT);
        check(direction(50,10,20,100,8)==SOUND);
        check(direction(80,-30,20,100,8)==SEEK);
        check(target(40000,80000,-25,100)==20000);
        check(target(40000,80000,25,100)==60000);
        check(target(40000,80000,50,100)==80000);
        check(target(40000,80000,-100,100)==0);
        check(target(60000,1000000,50,100)==120000);
        check(target(60000,1000000,0,100)==60000);
        check(level(.5f,100,100)==0&&level(.5f,-100,100)==1);
        check(level(.5f,-10,100)>.5f&&level(.5f,10,100)<.5f);
        System.out.println("Playback swipe checks passed");
    }
}
