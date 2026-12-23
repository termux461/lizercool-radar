package com.lizercool.radar;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import java.util.concurrent.TimeUnit;

/** Periodic, deferrable, explicitly opted-in measurements, never an always-on service. */
public final class RadarScheduler {
    private RadarScheduler() {}
    public static final String CHANNEL = "radar_background";
    static final String ACTION_PAUSE = "com.lizercool.radar.action.PAUSE";
    static final int NOTICE_ID=VolunteerRunner.NOTICE_ID;
    private static final String PERIODIC="radar.measure.periodic.v1", KICK="radar.measure.kick.v1",
        CONTROL="radar.control.pending.v1";
    static final String GEN="generation";

    public static void ensureChannel(Context c) {
        NotificationManager n=c.getSystemService(NotificationManager.class);
        if(n==null) return;
        NotificationChannel ch=new NotificationChannel(CHANNEL,"Фоновые замеры",NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Видимые замеры и быстрая пауза"); ch.setShowBadge(false);
        n.createNotificationChannel(ch); // Never resets the user's changed importance.
    }
    public static boolean notificationsAllowed(Context c) {
        if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            return false;
        NotificationManager n=c.getSystemService(NotificationManager.class);
        if(n==null || !n.areNotificationsEnabled()) return false;
        NotificationChannel ch=n.getNotificationChannel(CHANNEL);
        return ch!=null && ch.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }

    static boolean eligible(Context c,SecureStore s,long generation) {
        return s.canMeasure(generation) && s.background() && (s.wifiAllowed()||s.mobileAllowed()) &&
                notificationsAllowed(c);
    }

    // Network capabilities are checked by the runner again, bound to the chosen Android Network.
    // UNMETERED is not Wi-Fi (metered hotspots exist, unmetered mobile networks exist).
    private static Constraints measurementConstraints(SecureStore s) {
        return new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresCharging(s.chargingOnly()).setRequiresBatteryNotLow(s.minBattery()>0).build();
    }
    public static synchronized void reconcile(Context context){configure(context,false);}
    public static synchronized void start(Context context){configure(context,true);}
    private static void configure(Context context,boolean kick) {
        Context c=context.getApplicationContext(); SecureStore s=new SecureStore(c); WorkManager wm=WorkManager.getInstance(c);
        long generation=s.generation();
        if(!eligible(c,s,generation)) {
            cancelMeasurements(c);
            if(s.deletePending()||s.pausePending()) syncControl(c);
            return;
        }
        Data data=new Data.Builder().putLong(GEN,generation).build();
        Constraints constraints=measurementConstraints(s);
        PeriodicWorkRequest periodic=new PeriodicWorkRequest.Builder(RadarWorker.class,15,TimeUnit.MINUTES)
                .setInputData(data).setConstraints(constraints).setInitialDelay(15,TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build();
        wm.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.UPDATE,periodic);
        if(kick) {
            OneTimeWorkRequest immediate=new OneTimeWorkRequest.Builder(RadarWorker.class)
                    .setInputData(data).setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build();
            wm.enqueueUniqueWork(KICK,ExistingWorkPolicy.REPLACE,immediate);
        }
    }
    public static synchronized void cancelMeasurements(Context c) {
        WorkManager wm=WorkManager.getInstance(c);
        wm.cancelUniqueWork(PERIODIC); wm.cancelUniqueWork(KICK);
        clearNotice(c);
    }
    public static synchronized void pause(Context c) {
        try { new SecureStore(c).setPaused(true); }
        finally { VolunteerRunner.cancelAll(c); cancelMeasurements(c); }
        syncControl(c);
    }
    public static synchronized void revoke(Context c) {
        try { new SecureStore(c).requestDelete(); }
        finally { VolunteerRunner.cancelAll(c); cancelMeasurements(c); }
        syncControl(c);
    }
    /** Intentional deferred PATCH/DELETE only. No background permission can be inferred here. */
    public static synchronized void syncControl(Context c) {
        SecureStore s=new SecureStore(c);
        long g=s.generation();
        if(s.token().isEmpty() || !VolunteerRunner.acceptsScheduled(g,g,s.deletePending(),s.pausePending(),s.paused(),true)) return;
        WorkManager.getInstance(c).enqueueUniqueWork(CONTROL+"."+g,ExistingWorkPolicy.KEEP,
                new OneTimeWorkRequest.Builder(ControlWorker.class)
                    .setInputData(new Data.Builder().putLong(GEN,g).build())
                    .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build());
    }
    static void showNotice(Context c) {
        NotificationManager n=c.getSystemService(NotificationManager.class);
        if(n==null || !notificationsAllowed(c)) throw new IllegalStateException("Notifications not available");
        Intent pause=new Intent(c,PauseReceiver.class).setAction(ACTION_PAUSE);
        PendingIntent stop=PendingIntent.getBroadcast(c,NOTICE_ID,pause,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Intent open=c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        Notification.Builder b=new Notification.Builder(c,CHANNEL)
                .setSmallIcon(R.drawable.ic_radar_mark).setContentTitle("LizerCool Radar")
                .setContentText("Фоновая проверка").setOnlyAlertOnce(true).setOngoing(true).setShowWhen(true)
                .setTimeoutAfter(75_000).setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null,"Пауза",stop).build());
        if(open!=null) b.setContentIntent(PendingIntent.getActivity(c,NOTICE_ID,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT));
        n.notify(NOTICE_ID,b.build());
    }
    // Worker thread only. Account for the framework's async notify/enqueue pipeline.
    static boolean awaitNotice(Context c) {
        long until=SystemClock.elapsedRealtime()+1_000L;
        do {
            if(!notificationsAllowed(c) || Thread.currentThread().isInterrupted()) return false;
            if(VolunteerRunner.activeNotice(c)) return true;
            try { Thread.sleep(40); } catch(InterruptedException e) {Thread.currentThread().interrupt();return false;}
        } while(SystemClock.elapsedRealtime()<until);
        return false;
    }
    static void clearNotice(Context c) {
        NotificationManager n=c.getSystemService(NotificationManager.class); if(n!=null)n.cancel(NOTICE_ID);
    }
}
