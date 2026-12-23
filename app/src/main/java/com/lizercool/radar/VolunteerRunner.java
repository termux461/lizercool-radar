package com.lizercool.radar;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single bounded, caller-owned measurement supervisor. Never starts a service, wakes a phone or
 * enables participation by itself. Network IO must run off-main. Control-only work cannot lease
 * jobs, probe sites, or publish buffered measurements. Server reachability is not a probe result.
 */
public final class VolunteerRunner {
    public enum Outcome { SUCCESS, SKIPPED, RETRY, BLOCKED, AUTH, ERROR }
    public static final String CHANNEL_ID = "radar_background";
    static final int NOTICE_ID=2301;
    private static final String STATUS_PREFS = "radar_status_v1";
    private static final long RESERVED_BYTES = 512L * 1024L;
    private static final Semaphore SERIAL = new Semaphore(1, true);
    private static final AtomicReference<VolunteerRunner> ACTIVE = new AtomicReference<>();
    private static final ScheduledExecutorService WATCH = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "radar-session-watch"); t.setDaemon(true); return t;
    });
    private final Context context;
    private final SecureStore store;
    private final SharedPreferences status;
    private final ConnectivityManager cm;
    private final CancellationSignal signal = new CancellationSignal();
    private volatile RadarApi api;
    private volatile Network network;
    private volatile boolean cancelled, checkMeasurement;
    private boolean started, background, allowWifi, allowMobile, requireCharging;
    private int minimumBattery;
    private String registeredType;
    private long generation, deadlineElapsed;
    private volatile long retryDelay;

    public VolunteerRunner(Context c) {
        context=c.getApplicationContext();
        store=new SecureStore(context);
        cm=context.getSystemService(ConnectivityManager.class);
        status=context.getSharedPreferences(STATUS_PREFS,Context.MODE_PRIVATE);
    }
    public static final class Snapshot {
        public final boolean approved, blocked, offline, authRequired;
        public final long lastContactMs, completed;
        public final String state;
        Snapshot(SharedPreferences p) {
            approved=p.getBoolean("approved",false); blocked=p.getBoolean("blocked",false);
            offline=p.getBoolean("offline",false); authRequired=p.getBoolean("auth",false);
            lastContactMs=p.getLong("contact",0); completed=p.getLong("completed",0);
            String previous=p.getString("state","unknown");
            VolunteerRunner live=ACTIVE.get();
            state="measuring".equals(previous) && (live==null || live.cancelled) ? "idle" : previous;
        }
    }
    public static Snapshot snapshot(Context c) { return new Snapshot(c.getSharedPreferences(STATUS_PREFS,0)); }
    /** Called after a new registration. Do not display status from a different device identity. */
    public static void resetSnapshot(Context c) { c.getSharedPreferences(STATUS_PREFS,0).edit().clear().commit(); }
    public static long earliestRetryAt(Context c) {
        long now=System.currentTimeMillis();
        return Math.min(now+86_400_000L, c.getSharedPreferences(STATUS_PREFS,0).getLong("retry_at",0));
    }
    public long retryAfterSeconds() { return retryDelay; }
    public void cancel() {
        cancelled=true;
        signal.cancel();
        RadarApi a=api;
        if(a!=null) a.cancel();
    }
    public static void cancelAll() { VolunteerRunner r=ACTIVE.get(); if(r!=null) r.cancel(); }
    public static void cancelAll(Context ignored) { cancelAll(); }
    public Outcome syncControl() { return cycle(true,false,-1,false); }
    public Outcome runOnce(boolean inBackground) { return cycle(false,inBackground,-1,false); }
    /** Scheduled workers must never silently adopt a later device/policy generation. */
    Outcome runScheduled(long expectedGeneration) {
        return expectedGeneration<0?Outcome.SKIPPED:cycle(false,true,expectedGeneration,false);
    }
    /** Headless control can only tighten permissions: it can pause or delete, never resume. */
    Outcome syncStop(long expectedGeneration) {
        return expectedGeneration<0?Outcome.SKIPPED:cycle(true,false,expectedGeneration,true);
    }
    static boolean acceptsScheduled(long expected,long current,boolean delete,boolean dirty,boolean paused,boolean stopOnly) {
        return expected>=0 && expected==current && (!stopOnly || delete || (dirty && paused));
    }

    private Outcome cycle(boolean controlOnly, boolean bg,long expectedGeneration,boolean stopOnly) {
        if(Looper.myLooper()==Looper.getMainLooper()) throw new IllegalStateException("Use a background executor");
        synchronized(this) { if(started || cancelled) return Outcome.SKIPPED; started=true; }
        boolean locked;
        try { locked=controlOnly?SERIAL.tryAcquire(3,TimeUnit.SECONDS):SERIAL.tryAcquire(); }
        catch(InterruptedException e){ Thread.currentThread().interrupt(); return Outcome.SKIPPED; }
        if(!locked) return controlOnly?Outcome.RETRY:Outcome.SKIPPED;
        ACTIVE.set(this);
        ScheduledFuture<?> watch=null;
        try {
            background=bg;
            generation=store.generation();
            if(expectedGeneration>=0 && !acceptsScheduled(expectedGeneration,generation,store.deletePending(),store.pausePending(),store.paused(),stopOnly)) return Outcome.SKIPPED;
            // Snapshot stable policy bits once. generation(), checked before each operation, is bumped
            // on any change; never decrypt the entire Keystore-backed journal per individual bit in
            // the in-flight cancellation watcher.
            allowWifi=store.wifiAllowed(); allowMobile=store.mobileAllowed();
            requireCharging=store.chargingOnly(); minimumBattery=store.minBattery(); registeredType=store.netType();
            String token=store.token(), origin=store.origin();
            if(token.isEmpty() || origin.isEmpty()) {
                String s=status.getString("state","");
                if(!s.equals("deleted") && !s.equals("delete_unconfirmed")) setState("unregistered");
                return Outcome.SKIPPED;
            }
            if(bg && !controlOnly && (!store.canMeasure(generation) || !store.background() || !notificationsVisible())) return Outcome.SKIPPED;
            if(cancelled) return Outcome.SKIPPED;
            if(status.getBoolean("auth",false) && !store.deletePending()) return Outcome.AUTH;
            boolean mustControl=store.deletePending() || store.pausePending();
            // Deliberate pause/revoke takes priority over a stale measurement backoff.
            // After a failed PATCH/DELETE, respect the backoff for that same generation too.
            long retryAt=earliestRetryAt(context), now=System.currentTimeMillis();
            if(retryDeferred(now,retryAt,mustControl,status.getLong("retry_gen",-1),generation)) {
                retryDelay=(retryAt-now+999)/1000; return Outcome.RETRY;
            }
            network=cm==null?null:cm.getActiveNetwork();
            if(network==null || !internet(network)) {
                setOffline(); return backoff(-1);
            }
            // A dirty start/resume is still measurement work: never contact the operator over a
            // prohibited network while waiting for those flags to be synchronized.
            if(!controlOnly) {
                if(!store.canMeasure(generation)) return Outcome.SKIPPED;
                String why=policyReason();
                if(why!=null) { setState(why); return Outcome.SKIPPED; }
                checkMeasurement=true;
            }
            deadlineElapsed=SystemClock.elapsedRealtime()+60_000L;
            api=new RadarApi(origin, token, network);
            watch=WATCH.scheduleWithFixedDelay(() -> {
                try {
                    if(!sameGenerationAndNetwork() || SystemClock.elapsedRealtime()>=deadlineElapsed ||
                          (checkMeasurement && (!store.canMeasure(generation) || policyReason()!=null))) cancel();
                } catch (RuntimeException e) { cancel(); }
            },150,300,TimeUnit.MILLISECONDS);
            requireCurrent();
            if(store.deletePending()) {
                try {
                    api.deleteMe();
                    requireCurrent();
                    return finishDeletion(generation,true);
                } catch (RadarApi.ApiException e) {
                    if(e.status!=401) throw e;
                    requireCurrent(); return finishDeletion(generation,false);
                }
            }
            JSONObject me;
            try { me=api.me(); }
            catch(RadarApi.ApiException e) { if(e.status==401) return auth(generation); throw e; }
            requireCurrent(); noteMe(me);
            boolean blocked=flag(me,"blocked"), approved=flag(me,"approved");
            if(stopOnly) {
                // No code path below this branch can register, enable consent, request tasks or
                // submit results on behalf of a headless stop request, even if preferences race.
                requireCurrent();
                if(!store.paused() || !store.pausePending()) return Outcome.SKIPPED;
                if(!flag(me,"paused") || flag(me,"public_web_opt_in")) {
                    requireCurrent(); api.patchMe(true,false); requireCurrent();
                }
                store.markPauseSynced(generation); requireCurrent();
                setState(blocked?"blocked":approved?"ready":"waiting");
                resetBackoff(); return Outcome.SUCCESS;
            }
            if(blocked) {
                requireCurrent();
                if(!store.paused()) {
                    // This change invalidates our generation (including the watcher). Do not use a
                    // later generation to acknowledge or send control for this older device token.
                    store.setPaused(true); setState("blocked"); resetBackoff(); return Outcome.BLOCKED;
                }
                if(store.pausePending()) {
                    if(!flag(me,"paused") || flag(me,"public_web_opt_in")) {
                        requireCurrent(); api.patchMe(true,false); requireCurrent();
                    }
                    store.markPauseSynced(generation);
                }
                setState("blocked"); resetBackoff(); return Outcome.BLOCKED;
            }
            if(store.pausePending()) {
                boolean opt=store.consent() && store.publicOptIn();
                boolean pause=store.paused() || !opt;
                if(!approved && !pause) { setState("waiting"); return Outcome.SKIPPED; }
                requireCurrent(); api.patchMe(pause,opt);
                requireCurrent(); store.markPauseSynced(generation);
                requireCurrent(); me=api.me(); requireCurrent(); noteMe(me);
                if(flag(me,"blocked")) { if(!store.paused()) store.setPaused(true); setState("blocked"); return Outcome.BLOCKED; }
            }
            registeredType=me.optString("net_type","");
            approved=flag(me,"approved");
            if(!approved) { setState("waiting"); resetBackoff(); return Outcome.SUCCESS; }
            if(controlOnly) {
                requireCurrent(); JSONObject s=api.stats(); requireCurrent();
                status.edit().putLong("completed",s.optLong("completed",0)).apply();
            }
            if(!flag(me,"public_web_opt_in") || flag(me,"paused") || !store.canMeasure(generation)) {
                // Remote stop never implies permission to resume. New explicit local action required.
                if(!store.paused() && (!flag(me,"public_web_opt_in") || flag(me,"paused"))) store.setPaused(true);
                setState("ready"); resetBackoff(); return Outcome.SUCCESS;
            }
            if(controlOnly) { setState("active"); resetBackoff(); return Outcome.SUCCESS; }
            String why=policyReason();
            if(why!=null) { setState(why); return Outcome.SKIPPED; }
            checkMeasurement=true;
            if(!measurementAllowed()) return Outcome.SKIPPED;
            // Flush (possibly duplicate) report FIRST. Never perform a new physical measurement to
            // recover the response to a previous POST, and never send a different payload.
            String exact=store.pendingResult();
            if(!exact.isEmpty()) {
                if(store.pendingUntil()<=System.currentTimeMillis()) store.clearPendingResult(exact,generation);
                else return sendPending(exact);
            }
            if(!measurementAllowed()) return Outcome.SKIPPED;
            api.heartbeat(); requireMeasurement();
            JSONObject envelope=api.tasks(); requireMeasurement();
            JSONArray jobs=envelope.optJSONArray("tasks");
            if(jobs==null || jobs.length()>1) { setState("invalid_task"); return Outcome.ERROR; }
            if(jobs.length()==0) {
                setState("idle");
                long wait=envelope.optLong("retry_after_seconds",0);
                if(wait>0) recordRetry(Math.min(wait,86_400)); else resetBackoff();
                return Outcome.SUCCESS;
            }
            PublicTask task;
            try { task=PublicTask.parse(jobs.optJSONObject(0),System.currentTimeMillis()); }
            catch(IllegalArgumentException e) { setState("invalid_task"); return Outcome.SKIPPED; }
            long at=System.currentTimeMillis();
            setState("measuring");
            JSONObject result=Probe.run(network,task,signal,new Probe.Budget() {
                private String ticket;
                @Override public boolean allowed() { return measurementAllowed() && System.currentTimeMillis()<task.leaseUntilMs; }
                @Override public boolean begin(String host) {
                    if(!allowed() || !host.equals(task.host)) return false;
                    ticket=store.reserveHost(task.host,task.leaseId,RESERVED_BYTES,System.currentTimeMillis());
                    return ticket!=null && !ticket.isEmpty() && allowed();
                }
                @Override public boolean bind(String host,String ip) {
                    return allowed() && host.equals(task.host) && ticket!=null && !ticket.isEmpty() &&
                          store.bindIp(ticket,ip,System.currentTimeMillis()) && allowed();
                }
            });
            if(result==null || !measurementAllowed() || System.currentTimeMillis()>=task.leaseUntilMs) {
                if(!cancelled) setState("skipped"); return Outcome.SKIPPED;
            }
            exact=result.toString();
            if(!store.setPendingResult(exact,task.leaseUntilMs,generation,task.host,task.kind,at)) return Outcome.SKIPPED;
            return sendPending(exact);
        } catch(Stopped e) {
            return Outcome.SKIPPED;
        } catch(RadarApi.ApiException e) {
            if(cancelled) return Outcome.SKIPPED;
            if(e.status==401 || e.status==403) {
                // The heartbeat/tasks/results wrapper can say 401 for a moderation block. The
                // authenticated identity itself is only invalid if the independent /me says 401.
                try {
                    requireCurrent(); JSONObject me=api.me(); requireCurrent(); noteMe(me);
                    if(flag(me,"blocked")) { if(!store.paused()) store.setPaused(true); setState("blocked"); return Outcome.BLOCKED; }
                    if(!store.paused()) store.setPaused(true);
                    setState("server_denied"); return Outcome.BLOCKED;
                } catch(RadarApi.ApiException check) { if(check.status==401) return auth(generation); }
                  catch(Stopped stopped) { return Outcome.SKIPPED; }
                  catch(IOException ignored) { }
                setOffline(); return backoff(-1);
            }
            if(e.status==429 || e.status>=500 || e.status==408) {
                setState(e.status==429?"throttled":"unavailable"); return backoff(e.retryAfterSeconds);
            }
            setState("api_error"); return Outcome.ERROR;
        } catch(IOException e) {
            if(cancelled) return Outcome.SKIPPED;
            setOffline(); return backoff(-1);
        } catch(RuntimeException e) {
            // Protect credentials: don't log exceptions or use their text as a result. Storage
            // failure, invalid state or disconnected system services are not network measurements.
            if(!cancelled) setState("local_error"); return cancelled?Outcome.SKIPPED:Outcome.ERROR;
        } finally {
            if(watch!=null) watch.cancel(false);
            checkMeasurement=false;
            cancel();
            ACTIVE.compareAndSet(this,null); SERIAL.release();
        }
    }

    private Outcome sendPending(String exact) throws IOException, Stopped {
        requireMeasurement();
        long until=store.pendingUntil();
        if(until<=System.currentTimeMillis()) { store.clearPendingResult(exact,generation); return Outcome.SKIPPED; }
        try { api.postResult(exact); }
        catch(RadarApi.ApiException e) {
            if(e.status==400 || e.status==409) {
                requireMeasurement(); store.clearPendingResult(exact,generation); setState("discarded");
                return e.status==409?Outcome.SKIPPED:Outcome.ERROR;
            }
            throw e;
        }
        requireMeasurement();
        return finishUpload(exact,generation);
    }
    Outcome finishUpload(String exact,long expected) {
        boolean finished=store.commitResponseFor(expected,()->{
            if(!store.finishPendingResult(exact,expected)) return false;
            status.edit().putLong("completed",status.getLong("completed",0)+1).putLong("contact",System.currentTimeMillis()).apply();
            setState("idle"); resetBackoff(); return true;
        });
        return finished?Outcome.SUCCESS:Outcome.SKIPPED;
    }
    private boolean sameGenerationAndNetwork() {
        return !cancelled && !Thread.currentThread().isInterrupted() && store.generation()==generation &&
               cm!=null && network!=null && network.equals(cm.getActiveNetwork());
    }
    private void requireCurrent() throws Stopped { if(!sameGenerationAndNetwork()) throw new Stopped(); }
    private void requireMeasurement() throws Stopped { if(!measurementAllowed()) throw new Stopped(); }
    private boolean measurementAllowed() {
        try { return sameGenerationAndNetwork() && store.canMeasure(generation) &&
                SystemClock.elapsedRealtime()<deadlineElapsed && policyReason()==null; }
        catch(RuntimeException e) { return false; }
    }
    private boolean internet(Network n) {
        NetworkCapabilities c=cm.getNetworkCapabilities(n);
        return c!=null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
               !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
    }
    /** Null if measurements may use the current network; otherwise a UI-safe reason. */
    private String policyReason() {
        if(background && (!notificationsVisible() || !activeNotice(context))) return "background_paused";
        NetworkCapabilities c=cm==null?null:cm.getNetworkCapabilities(network);
        if(c==null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
              !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
              c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) ||
              c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "network_wait";
        boolean cellular=c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
        boolean wifi=c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        // Mixed or unknown transports do not establish the operator selected on this device.
        if(!transportAllowed(wifi,cellular,allowWifi,allowMobile,
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),registeredType)) return "network_wait";
        Intent battery=context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if(battery==null) return "battery_wait";
        int level=battery.getIntExtra(BatteryManager.EXTRA_LEVEL,-1), scale=battery.getIntExtra(BatteryManager.EXTRA_SCALE,0);
        if(!batteryAllowed(level,scale,minimumBattery,requireCharging,
                battery.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0)) return "battery_wait";
        return null;
    }
    static boolean retryDeferred(long now,long until,boolean dirty,long throttledGeneration,long currentGeneration) {
        return until>now && (!dirty || throttledGeneration==currentGeneration);
    }
    static boolean batteryAllowed(int level,int scale,int minimum,boolean chargingOnly,boolean plugged) {
        return scale>0 && level>=0 && level<=scale && minimum>=0 && minimum<=100 &&
               level*100L >= (long)minimum*scale && (!chargingOnly || plugged);
    }
    // The API binds geography, operator and fixed/mobile to the registration. A task/result cannot
    // override it. Never count a cellular observation in a fixed-line cohort or vice versa.
    static boolean transportAllowed(boolean wifi,boolean cellular,boolean allowWifi,boolean allowMobile,
                                    boolean unmetered,String registeredType) {
        if(wifi==cellular) return false;
        if(wifi) return allowWifi && (allowMobile || unmetered) && "fixed".equals(registeredType);
        return allowMobile && "mobile".equals(registeredType);
    }
    static boolean activeNotice(Context c) {
        NotificationManager n=c.getSystemService(NotificationManager.class);
        if(n==null) return false;
        for(StatusBarNotification sbn:n.getActiveNotifications()) {
            if(sbn.getId()==NOTICE_ID && sbn.getTag()==null && CHANNEL_ID.equals(sbn.getNotification().getChannelId())) return true;
        }
        return false;
    }
    private boolean notificationsVisible() {
        if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager mgr=context.getSystemService(NotificationManager.class);
        if(mgr==null || !mgr.areNotificationsEnabled()) return false;
        NotificationChannel channel=mgr.getNotificationChannel(CHANNEL_ID);
        return channel!=null && channel.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    private static boolean flag(JSONObject o,String key) { return Boolean.TRUE.equals(o.opt(key)); }
    private void noteMe(JSONObject me) {
        status.edit().putBoolean("approved",flag(me,"approved")).putBoolean("blocked",flag(me,"blocked"))
            .putBoolean("offline",false).putBoolean("auth",false).putLong("contact",System.currentTimeMillis()).apply();
    }
    private void setOffline() { status.edit().putBoolean("offline",true).putString("state",store.deletePending()?"deleting":"offline").apply(); }
    private void setState(String value) { status.edit().putString("state",value).putBoolean("offline",false).apply(); }
    Outcome auth(long expected) {
        boolean current=store.commitResponseFor(expected,()->{
            if(!store.paused()) store.setPaused(true);
            status.edit().putBoolean("auth",true).putBoolean("offline",false).putBoolean("approved",false)
                .putBoolean("blocked",false).putString("state","auth").apply();
            return true;
        });
        return current?Outcome.AUTH:Outcome.SKIPPED;
    }
    Outcome finishDeletion(long expected,boolean confirmed) {
        boolean current=store.commitResponseFor(expected,()->{
            if(!store.deletePending()) return false;
            store.clearDevice();
            status.edit().clear().putString("state",confirmed?"deleted":"delete_unconfirmed").commit();
            return true;
        });
        return !current?Outcome.SKIPPED:confirmed?Outcome.SUCCESS:Outcome.AUTH;
    }
    private Outcome backoff(long requested) {
        int failures=Math.min(8,status.getInt("failures",0)+1);
        long base=Math.min(900L,5L<<(failures-1));
        long secs=Math.max(requested,base+ThreadLocalRandom.current().nextLong(Math.max(1,base/4)));
        recordRetry(Math.min(86400,secs)); status.edit().putInt("failures",failures).apply();
        return Outcome.RETRY;
    }
    private void recordRetry(long secs) {
        retryDelay=secs; status.edit().putLong("retry_at",System.currentTimeMillis()+secs*1000)
            .putLong("retry_gen",generation).apply();
    }
    private void resetBackoff() { retryDelay=0; status.edit().remove("retry_at").remove("retry_gen").remove("failures").apply(); }
    private static final class Stopped extends Exception { private static final long serialVersionUID=1L; }
}
