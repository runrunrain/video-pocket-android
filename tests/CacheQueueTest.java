package com.dot.videopocket;

import java.util.*;

final class CacheQueueTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        CacheQueue.Rate meter=new CacheQueue.Rate();
        meter.observe(8000,100);
        meter.observe(10400,1300);
        if(meter.speed()!=2000)throw new AssertionError("DownloadManager delta");
        meter.observe(0,1500);
        if(meter.speed()!=0)throw new AssertionError("counter reset");
        meter.add(4096);
        if(meter.sample(2500)!=4096||meter.sample(3500)!=0)throw new AssertionError("payload rate and stall");

        CacheQueue q=new CacheQueue(CacheQueue.DEFAULT);
        List<String> started=new ArrayList<>();
        List<CacheQueue.Task> tasks=new ArrayList<>();
        for(int i=0;i<10;i++){
            CacheQueue.Task task=new CacheQueue.Task(""+i,"HLS",t->started.add(t.name));
            tasks.add(task);q.submit(task);
        }
        check(q.active()==5&&q.tasks().size()==10&&started.size()==5);
        q.cancel(tasks.get(5));
        check(q.tasks().size()==9&&started.size()==5);
        q.cancel(tasks.get(0));
        check(!tasks.get(0).beginCommit());
        check(tasks.get(1).beginCommit());
        q.cancel(tasks.get(1));
        check(!tasks.get(1).cancelled.get());
        check(tasks.get(0).cancelled.get()&&!tasks.get(1).cancelled.get()&&started.size()==5);
        q.finish(tasks.get(0));
        check(started.get(5).equals("6")&&q.active()==5);
        check(!q.finish(tasks.get(0)));
        q.setLimit(2);
        for(int i=1;i<=3;i++)q.finish(tasks.get(i));
        check(q.active()==2&&started.size()==6);
        q.setLimit(4);
        check(started.subList(6,8).equals(Arrays.asList("7","8")));
        q.close();
        check(q.tasks().isEmpty()&&!started.contains("9"));
        q.setLimit(0);q.restore("system",42);
        q.submit(new CacheQueue.Task("bad","MP4",t->q.finish(t)));
        q.submit(new CacheQueue.Task("last","HLS",t->started.add(t.name)));
        check(q.active()==1&&q.tasks().size()==3);
        q.finish(q.tasks().get(0));
        check(q.active()==1&&q.tasks().size()==1&&started.contains("last"));
        q.setLimit(999);
        check(q.limit()==CacheQueue.MAX);
        System.out.println("Cache queue checks passed");
    }
}
