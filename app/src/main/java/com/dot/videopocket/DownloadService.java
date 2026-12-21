package com.dot.videopocket;

import android.app.*;
import android.content.Intent;
import android.os.IBinder;

public final class DownloadService extends Service {
    private static final String CHANNEL="video_transfers";
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"视频下载",NotificationManager.IMPORTANCE_LOW));
        Intent open=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Notification notification=new Notification.Builder(this,CHANNEL)
            .setContentTitle("视频口袋正在下载").setContentText("打开片库查看下载进度")
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_IMMUTABLE)).build();
        startForeground(71,notification);
        Transfers.get(this).serviceStarted();
        return START_STICKY;
    }
    @Override public void onTimeout(int startId,int type){
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        Transfers.get(this).serviceTimedOut();
    }
}
