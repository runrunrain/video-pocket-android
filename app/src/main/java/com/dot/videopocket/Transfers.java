package com.dot.videopocket;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.text.TextUtils;
import android.net.Uri;
import android.os.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Process-owned scheduler. Only the main looper changes the queue or the UI attachment. */
final class Transfers {
    private static Transfers instance;
    static Transfers get(Context context){
        if(instance==null){
            instance=new Transfers(context.getApplicationContext());
            instance.restoreDownloads();
            instance.restorePending();
        }
        return instance;
    }
    private final Context context;
    private final SharedPreferences prefs;
    private final DownloadManager dm;
    private final VideoCatalog catalog;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService transfers=Executors.newFixedThreadPool(CacheQueue.MAX);
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final File directory;
    final CacheQueue queue;
    private MainActivity activity;
    private boolean requested,restoring=true,timedOut;
    private int scheduling;
    void serviceStarted(){requested=true;syncService();}
    void serviceTimedOut(){
        requested=false;timedOut=true;
        for(CacheQueue.Task task:queue.tasks())if(task.downloadId<0)task.suspended=true;
    }
    void foreground(){
        if(timedOut){
            timedOut=false;
            for(CacheQueue.Task task:queue.tasks())task.suspended=false;
        }
        syncService();
    }
    private Transfers(Context app){
        context=app;
        prefs=app.getSharedPreferences("video_pocket",Context.MODE_PRIVATE);
        dm=app.getSystemService(DownloadManager.class);
        catalog=new VideoCatalog(prefs);
        queue=new CacheQueue(prefs.getInt("parallel",CacheQueue.DEFAULT));
        directory=new File(app.getNoBackupFilesDir(),"transfers");
        directory.mkdirs();
    }
    void attach(MainActivity page){activity=page;syncService();}
    void detach(MainActivity page){if(activity==page)activity=null;}
    void changed(){
        syncService();
        if(activity!=null)activity.queueChanged();
    }
    private void toast(String message){Toast.makeText(context,message,Toast.LENGTH_SHORT).show();}
    boolean needsService(){
        for(CacheQueue.Task task:queue.tasks())if(task.downloadId<0)return true;
        return false;
    }
    private void syncService(){
        if(timedOut)return;
        boolean needed=scheduling>0||needsService()||(restoring&&requested);
        if(needed==requested)return;
        Intent intent=new Intent(context,DownloadService.class);
        try{
            if(needed)context.startForegroundService(intent);
            else context.stopService(intent);
            requested=needed;
        }catch(IllegalStateException|SecurityException e){toast("系统限制了后台下载，请保持应用在前台");}
    }
    void authorized(AuthorizedFile.Grant grant,String category){
        submit(grant.title,"站点授权",task->saveAuthorized(grant,category,task));
    }
    void direct(String name,URI u,String pageUrl,String category){
        submit(name,"直链",task->startDirect(task,name,u,pageUrl,category));
    }
    private File file(CacheQueue.Task task,String suffix){return new File(directory,task.checkpoint+suffix);}
    private void cleanup(CacheQueue.Task task){
        for(String suffix:new String[]{".job",".part",".cursor",".cursor.new",".job.new",".mp4"})file(task,suffix).delete();
    }
    void cancel(CacheQueue.Task task){
        boolean waiting=task.waiting();
        queue.cancel(task);
        if(waiting&&task.checkpoint!=null)worker.execute(()->cleanup(task));
    }
    void hls(URI uri,ClearHls.Plan plan,String quality,String category,HlsCache source,String title,long limit){
        PendingHls entry=new PendingHls(uri,plan,quality,category,source.page,title,source.profile.id.name(),limit);
        String id=UUID.randomUUID().toString();
        scheduling++;syncService();
        worker.execute(()->{
            try{
                entry.save(new File(directory,id+".job"));
                ui.post(()->{scheduling--;enqueuePlan(entry,id,false);});
            }catch(IOException e){
                ui.post(()->{scheduling--;syncService();toast("无法保存下载进度，请检查可用空间");});
            }
        });
    }
    private void restorePending(){
        worker.execute(()->{
            File[] files=directory.listFiles((dir,name)->name.endsWith(".job"));
            if(files==null)files=new File[0];
            Arrays.sort(files,Comparator.comparingLong(File::lastModified));
            for(File file:files){
                String id=file.getName().substring(0,file.getName().length()-4);
                try{
                    PendingHls entry=PendingHls.load(file);
                    ui.post(()->enqueuePlan(entry,id,true));
                }catch(IOException|RuntimeException invalid){
                    file.delete();
                    ui.post(()->toast("一项缓存记录损坏，请重新下载"));
                }
            }
            ui.post(()->{restoring=false;changed();});
        });
    }
    private void enqueuePlan(PendingHls entry,String id,boolean restored){
        HlsCache source=new HlsCache(entry.page,HlsProfile.parse(entry.profile),
            uri->(javax.net.ssl.HttpsURLConnection)uri.toURL().openConnection(),
            uri->CookieManager.getInstance().getCookie(uri.toString()));
        CacheQueue.Task task=new CacheQueue.Task(TextUtils.isEmpty(entry.title)?entry.uri.getHost():entry.title,
            "HLS · "+entry.quality,t->downloadHls(entry.plan,entry.quality,entry.category,source,entry.title,entry.limit,t));
        task.checkpoint=id;
        for(String ext:new String[]{".mp4",".ts"}){
            File saved=new File(context.getFilesDir(),"hls-"+id+ext);
            if(saved.exists()){
                String key="hls:"+saved.getName();
                catalog.move(key,entry.category);
                catalog.renameVideo(key,TextUtils.isEmpty(entry.title)?"网页视频 · "+entry.quality:entry.title);
                cleanup(task);return;
            }
        }
        queue.submit(task);
        if(!restored)toast(task.waiting()?"已加入等待队列":"已开始下载，可在片库查看");
        changed();
    }
    private void saveAuthorized(AuthorizedFile.Grant grant,String category,CacheQueue.Task task){
        AtomicBoolean job=task.cancelled;
        File dir=context.getFilesDir(),cacheDir=context.getCacheDir();
        transfers.execute(()->{
            File partial=null,output=null;
            boolean saved=false;
            String failure="";
            String stage="授权文件下载";
            try{
                partial=File.createTempFile("site-offline-", ".part",cacheDir);
                AuthorizedFile.download(grant,partial,task);
                stage="授权文件校验";
                validateClearVideo(partial,job);
                if(task.beginCommit()){
                    stage="授权文件保存";
                    String suffix="video/webm".equals(grant.mime)?".webm":".mp4";
                    output=new File(dir,"offline-"+UUID.randomUUID()+suffix);
                    if(!partial.renameTo(output))throw new IOException("Move");
                    String key="hls:"+output.getName();
                    catalog.move(key,category);
                    if(grant.title!=null&&!grant.title.isEmpty())catalog.renameVideo(key,grant.title);
                    saved=true;
                }
            }catch(IOException|RuntimeException e){failure=stage+" · "+DownloadFailure.describe(e);}
            finally{
                if(partial!=null&&partial.exists())partial.delete();
                if(!saved&&output!=null&&output.exists())output.delete();
            }
            final boolean ok=saved;
            final String detail=failure;
            ui.post(()->{if(complete(task))transferResult(task,ok?"站点授权视频已保存":null,detail);});
        });
    }
    private void transferResult(CacheQueue.Task task,String success,String detail){
        if(success!=null)toast(success);
        else if(task.cancelled.get())toast("已取消缓存");
        else Toast.makeText(context,detail,Toast.LENGTH_LONG).show();
    }
    private void downloadHls(ClearHls.Plan plan,String quality,String category,HlsCache source,String title,long limit,CacheQueue.Task task){
        AtomicBoolean job=task.cancelled;
        File dir=context.getFilesDir();
        transfers.execute(()->{
            File temp=null,mp4=null,output=null;
            boolean saved=false;
            String stage="HLS 分段下载",failure="";
            try{
                ClearHls.Plan chosen=plan;
                temp=file(task,".part");
                for(int retry=0;;retry++){
                    try{
                        Retry.awaitForeground(task);
                        source.download(chosen,temp,limit,()->job.get()||task.suspended,task.progress::set,file(task,".cursor"),task.rate::add);
                        break;
                    }catch(IOException error){
                        if(job.get()||!Retry.transientError(error))throw error;
                        if(retry>=6&&Retry.badResponse(error))throw error;
                        if(task.suspended)Retry.awaitForeground(task);
                        else Retry.waitFor(task,retry);
                    }
                }
                task.progress.set(100);
                stage="HLS 视频校验";
                validateClearVideo(temp,job);
                if(!job.get()){
                    if(ClearHls.TS.equals(chosen.container)){
                        task.progress.set(101);
                        mp4=file(task,".mp4");
                        try{TsRemux.toMp4(temp,mp4,limit,job::get);validateClearVideo(mp4,job);}
                        catch(IOException|RuntimeException ex){
                            mp4.delete();mp4=null;
                            // A cancelled remux is not a remux failure: never keep a stream the user stopped.
                            if(job.get())throw new IOException("Cancelled");
                        }
                    }
                    if(!task.beginCommit())throw new IOException("Cancelled");
                    stage="HLS 文件保存";
                    boolean remuxed=mp4!=null;
                    boolean tsFallback=!remuxed&&ClearHls.TS.equals(chosen.container);
                    output=new File(dir,"hls-"+task.checkpoint+(tsFallback?".ts":".mp4"));
                    if(!(remuxed?mp4:temp).renameTo(output))throw new IOException("Move");
                    String key="hls:"+output.getName();
                    catalog.move(key,category);
                    catalog.renameVideo(key,title==null||title.isEmpty()?"网页视频 · "+quality:title);
                    saved=true;
                }
            }catch(IOException|RuntimeException e){failure=stage+" · "+DownloadFailure.describe(e);}
            finally{
                cleanup(task);
                if(mp4!=null&&mp4.exists())mp4.delete();
                if(!saved&&output!=null&&output.exists())output.delete();
            }
            final boolean ok=saved, transport=output!=null&&output.getName().endsWith(".ts");
            final String detail=failure;
            ui.post(()->{if(complete(task))transferResult(task,ok?(transport?"已缓存到片库（TS 封装）":"已缓存到片库"):null,detail);});
        });
    }
    private static void validateClearVideo(File file,AtomicBoolean job)throws IOException{
        android.media.MediaExtractor media=new android.media.MediaExtractor();
        try{
            media.setDataSource(file.getAbsolutePath());
            if(media.getDrmInitData()!=null)throw new IOException("Protected stream");
            MediaTracks tracks=new MediaTracks(media.getTrackCount());
            for(int i=0;i<media.getTrackCount();i++){
                String mime=media.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME);
                if(tracks.register(i,mime))media.selectTrack(i);
            }
            while(media.getSampleTrackIndex()>=0){
                if(job.get()||(media.getSampleFlags()&android.media.MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)
                    throw new IOException("Cannot cache");
                tracks.sample(media.getSampleTrackIndex(),media.getSampleSize());
                if(!media.advance())break;
            }
            tracks.requireSamples();
        }finally{media.release();}
    }
    private void submit(String name,String format,java.util.function.Consumer<CacheQueue.Task> start){
        CacheQueue.Task t=new CacheQueue.Task(TextUtils.isEmpty(name)?"网页视频":name,format,start);
        queue.submit(t);
        if(queue.tasks().contains(t))toast(t.waiting()?"已加入等待队列":"已开始下载，可在片库查看");
        changed();
    }
    private boolean complete(CacheQueue.Task task){
        if(!queue.finish(task))return false;
        changed();
        return true;
    }
    private void restoreDownloads(){
        try(Cursor c=dm.query(new DownloadManager.Query().setFilterByStatus(
                DownloadManager.STATUS_PENDING|DownloadManager.STATUS_RUNNING|DownloadManager.STATUS_PAUSED))){
            while(c!=null&&c.moveToNext()){
                long id=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID));
                String key="download:"+id;
                if(prefs.contains(key))queue.restore(catalog.title(key,prefs.getString(key,"直链视频")),id);
            }
        }catch(RuntimeException ignored){}
        if(queue.active()>0)schedulePoll();
    }
    private final Runnable poll=this::pollDownloads;
    private void schedulePoll(){
        ui.removeCallbacks(poll);
        ui.postDelayed(poll,1200);
    }
    private void pollDownloads(){
        List<CacheQueue.Task> direct=new ArrayList<>();
        for(CacheQueue.Task t:queue.tasks())if(t.downloadId>=0)direct.add(t);
        if(direct.isEmpty())return;
        long[] ids=new long[direct.size()];
        for(int i=0;i<ids.length;i++)ids[i]=direct.get(i).downloadId;
        worker.execute(()->{
            Map<Long,Integer> states=new HashMap<>();
            try(Cursor c=dm.query(new DownloadManager.Query().setFilterById(ids))){
                if(c==null)throw new IllegalStateException();
                while(c.moveToNext()){
                    int state=c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    if(state==DownloadManager.STATUS_FAILED||state==DownloadManager.STATUS_SUCCESSFUL)continue;
                    long done=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    long total=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    long id=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID));
                    for(CacheQueue.Task t:direct)if(t.downloadId==id)t.rate.observe(Math.max(0,done),SystemClock.elapsedRealtime());
                    states.put(id,
                        state==DownloadManager.STATUS_PAUSED?-2:total<=0?-1:(int)Math.min(100,done*100/total));
                }
            }catch(RuntimeException e){
                ui.post(()->{schedulePoll();});return;
            }
            ui.post(()->{

                boolean changed=false;
                for(CacheQueue.Task t:direct){
                    Integer value=states.get(t.downloadId);
                    if(value==null)changed|=queue.finish(t);
                    else t.progress.set(value);
                }
                if(changed)changed();
                schedulePoll();
            });
        });
    }
    private void startDirect(CacheQueue.Task task,String name,URI u,String pageUrl,String category){
        try{
            DownloadManager.Request req=new DownloadManager.Request(Uri.parse(u.toString()));
            String referer=HlsCache.refererOrigin(pageUrl);
            if(referer!=null)req.addRequestHeader("Referer",referer);
            req.setTitle(name).setDescription("视频口袋 • 授权视频")
                .setMimeType(name.endsWith(".webm")?"video/webm":"video/mp4")
                .setAllowedOverRoaming(false)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(context,Environment.DIRECTORY_MOVIES,UUID.randomUUID()+"-"+name);
            long id=dm.enqueue(req);
            task.downloadId=id;
            catalog.addDownload("download:"+id,name,category);
            schedulePoll();
        }catch(RuntimeException ex){queue.finish(task);toast("无法启动下载");}
    }

}
