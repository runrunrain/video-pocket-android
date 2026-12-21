package com.dot.videopocket;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** UI-thread scheduler. Workers report progress and claim the final file move. */
final class CacheQueue {
    static final int DEFAULT=5, MAX=10;
    // Sample cumulative payload bytes against a monotonic clock, independent of UI redraws.
    static final class Rate {
        private long bytes,baseline,stamp=-1,speed;
        synchronized void add(long n){bytes+=n;}
        synchronized void observe(long total,long now){
            bytes=total;
            sample(now);
        }
        synchronized long sample(long now){
            if(stamp<0||bytes<baseline){
                stamp=now;baseline=bytes;speed=0;
            }else if(now-stamp>=1000){
                speed=(bytes-baseline)*1000/(now-stamp);
                baseline=bytes;stamp=now;
            }
            return speed;
        }
        synchronized long speed(){return speed;}
    }
    static final class Task {
        final String name, format;
        final AtomicBoolean cancelled=new AtomicBoolean();
        final AtomicInteger progress=new AtomicInteger();
        final Rate rate=new Rate();
        volatile boolean suspended;
        volatile String retry="";
        String checkpoint;
        long downloadId=-1;
        private Consumer<Task> start;
        private boolean committing;

        Task(String name,String format,Consumer<Task> start){
            this.name=name;
            this.format=format;
            this.start=start;
        }
        boolean waiting(){return start!=null;}
        synchronized boolean beginCommit(){
            if(cancelled.get()||committing)return false;
            committing=true;
            return true;
        }
        synchronized boolean requestCancel(){
            if(committing)return false;
            cancelled.set(true);
            return true;
        }
    }
    private final List<Task> tasks=new ArrayList<>();
    private int limit;
    private boolean dispatching;

    CacheQueue(int limit){setLimit(limit);}
    List<Task> tasks(){return Collections.unmodifiableList(tasks);}
    int limit(){return limit;}
    int active(){
        int count=0;
        for(Task t:tasks)if(!t.waiting())count++;
        return count;
    }
    void setLimit(int value){
        limit=Math.max(1,Math.min(MAX,value));
        dispatch();
    }
    void submit(Task task){
        tasks.add(task);
        dispatch();
    }
    void restore(String name,long id){
        Task t=new Task(name,"直链",null);
        t.downloadId=id;
        tasks.add(t);
    }
    boolean finish(Task task){
        if(!tasks.remove(task))return false;
        dispatch();
        return true;
    }
    void cancel(Task t){
        if(!t.requestCancel())return;
        // A running transfer owns its slot until cleanup completes.
        if(t.waiting())finish(t);
    }
    void close(){
        for(Task task:tasks)task.requestCancel();
        tasks.clear();
    }
    private void dispatch(){
        if(dispatching)return;
        dispatching=true;
        try{
            while(active()<limit){
                Task next=null;
                for(Task task:tasks)if(task.waiting()){next=task;break;}
                if(next==null)break;
                Consumer<Task> start=next.start;
                next.start=null;
                start.accept(next);
            }
        }finally{dispatching=false;}
    }
}
