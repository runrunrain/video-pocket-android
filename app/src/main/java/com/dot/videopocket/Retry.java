package com.dot.videopocket;

import java.io.*;
import java.net.*;

final class Retry {
    static boolean badResponse(IOException e){
        return e instanceof DownloadFailure||e instanceof EOFException||e instanceof ProtocolException;
    }
    static boolean transientError(IOException e){
        return e instanceof SocketException||e instanceof SocketTimeoutException||e instanceof UnknownHostException
            ||e instanceof EOFException
            ||e instanceof InterruptedIOException||e instanceof ProtocolException
            ||(e instanceof DownloadFailure&&e.getMessage().matches("HTTP (408|429|5[0-9]{2}) .*"));
    }
    static void awaitForeground(CacheQueue.Task task)throws InterruptedIOException{
        while(task.suspended){
            task.retry="系统已暂停，打开应用后继续";
            if(task.cancelled.get())throw new InterruptedIOException();
            try{Thread.sleep(300);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        }
        task.retry="";
    }
    static void waitFor(CacheQueue.Task task,int attempt)throws InterruptedIOException{
        int seconds=Math.min(60,1<<Math.min(attempt,6));
        try{
            for(int i=seconds;i>0;i--){
                task.retry="连接中断，"+i+" 秒后续传";
                for(int j=0;j<5;j++){
                    if(task.cancelled.get())throw new InterruptedIOException();
                    Thread.sleep(200);
                }
            }
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();throw new InterruptedIOException();
        }finally{task.retry="";}
    }
}
