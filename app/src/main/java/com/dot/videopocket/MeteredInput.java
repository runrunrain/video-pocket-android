package com.dot.videopocket;

import java.io.*;
import java.util.function.LongConsumer;

/** Count the HTTP body before decompression, including bytes from interrupted requests. */
final class MeteredInput extends FilterInputStream {
    private final LongConsumer received;
    private long remaining;
    MeteredInput(InputStream in,long length,LongConsumer received){
        super(in);this.remaining=length;this.received=received;
    }
    private void record(int n)throws EOFException{
        if(n<0&&remaining>0)throw new EOFException("Incomplete response body");
        if(n>0){
            if(remaining>=0)remaining-=n;
            received.accept(n);
        }
    }
    @Override public int read()throws IOException{
        int result=in.read();record(result<0?-1:1);return result;
    }
    @Override public int read(byte[] bytes,int offset,int length)throws IOException{
        int n=in.read(bytes,offset,length);record(n);return n;
    }
}
