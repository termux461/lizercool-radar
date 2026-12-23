package com.lizercool.radar;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/** Foreground update UI; never acquires a volunteer token or schedules a measurement. */
final class UpdateUi {
    private final MainActivity a;
    private final SharedPreferences prefs;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"radar-apk-update"));
    private UpdateFeed active;
    private boolean installing,manual;
    private UpdateFeed.Release permissionOffer;
    private AlertDialog dialog;
    UpdateUi(MainActivity context){a=context;prefs=a.getSharedPreferences("radar_updates_v1",Context.MODE_PRIVATE);}
    boolean autoEnabled(){
        // A broken optional preference must not break manual update/recovery or
        // turn automatic networking back on after an indeterminate setting.
        try{return prefs.getBoolean("auto",true);}catch(RuntimeException ignored){return false;}
    }
    private long time(String key){try{return prefs.getLong(key,0);}catch(RuntimeException ignored){return 0;}}
    private void remember(String key){try{prefs.edit().putLong(key,System.currentTimeMillis()).apply();}catch(RuntimeException ignored){/* advisory only */}}
    void setAutoEnabled(boolean enabled){prefs.edit().putBoolean("auto",enabled).apply();if(enabled)resume();else if(active!=null&&!manual)pause();}
    private void toast(String s){if(a.updaterVisible())Toast.makeText(a,s,Toast.LENGTH_SHORT).show();}
    void resume(){
        if(permissionOffer!=null){
            UpdateFeed.Release r=permissionOffer;permissionOffer=null;
            // Must issue another user action after the system permission screen.
            if(UpdateInstaller.canInstall(a)){main.post(()->{if(a.updaterVisible())offer(r);});}
            else toast("Установка не разрешена. Обновление не скачано.");
            return;
        }
        if(a.updaterVisible() && a.enrolledForUpdateChecks() && autoEnabled() &&
                UpdateFeed.due(System.currentTimeMillis(),time("lastSuccess"),time("lastAttempt")))check(false);
    }
    void pause(){if(active!=null){UpdateFeed f=active;active=null;f.cancel();}if(dialog!=null)dialog.dismiss();dialog=null;}
    void destroy(){
        pause();permissionOffer=null;
        // Do not remove pending main callbacks: one may own a staged APK and
        // must close it even after rotation. pause() cleared its matching feed.
        worker.shutdownNow();
    }
    void manualCheck(){check(true);}
    private long installed() throws PackageManager.NameNotFoundException {
        return a.getPackageManager().getPackageInfo(a.getPackageName(),0).getLongVersionCode();
    }
    private boolean busy(){return active!=null || installing;}
    private void check(boolean explicit){
        if(!a.updaterVisible())return;
        if(busy()){if(explicit)toast(installing?"Установка уже запущена.":"Проверка или загрузка уже идёт.");return;}
        final UpdateFeed f;
        try {f=feed(explicit);}catch(IOException e){if(explicit)toast("Нет подключения к интернету.");return;}
        active=f;manual=explicit;
        remember("lastAttempt");
        if(explicit)toast("Проверяю версию Radar…");
        worker.execute(()->{
            try{
                UpdateFeed.Release r=f.latest();boolean newer=r.versionCode>installed();
                main.post(()->{
                    if(active!=f)return;active=null;remember("lastSuccess");
                    if(!a.updaterVisible())return;
                    if(newer && (explicit || a.mayOfferUpdate()))offer(r);
                    else if(newer)toast("Доступна версия "+r.versionName+". Открой обновления в настройках.");
                    else if(explicit)toast("Установлена актуальная версия.");
                });
            }catch(IOException | RuntimeException | PackageManager.NameNotFoundException e){
                main.post(()->{if(active==f){active=null;if(explicit)toast("Канал обновлений недоступен. Попробуй позже.");}});
            }
        });
    }
    private boolean metered(){
        ConnectivityManager cm=a.getSystemService(ConnectivityManager.class);
        return cm==null || cm.isActiveNetworkMetered();
    }
    private UpdateFeed feed(boolean allowMetered) throws IOException {
        ConnectivityManager cm=a.getSystemService(ConnectivityManager.class);
        Network n=cm==null?null:cm.getActiveNetwork();
        if(n==null)throw new IOException("offline");
        UpdateFeed.Policy policy=()->{
            NetworkCapabilities cap=cm.getNetworkCapabilities(n);
            if(!n.equals(cm.getActiveNetwork()) || cap==null || !cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                (!allowMetered && !cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)))throw new IOException("network changed");
        };
        policy.check();
        // Bind to the chosen Network: a Wi-Fi download may not silently resume on mobile data.
        return new UpdateFeed(url->(HttpsURLConnection)n.openConnection(url),policy);
    }
    private void offer(UpdateFeed.Release r){
        if(!a.updaterVisible() || busy())return;
        final boolean allowMetered=metered();
        if(dialog!=null)dialog.dismiss();
        String mb=String.format(Locale.forLanguageTag("ru"),"%.1f",r.size/1048576d);
        String message="Скачать подписанный APK ("+mb+" МиБ)?"+(allowMetered?" Сейчас сеть с учётом трафика.":"");
        AlertDialog next=new AlertDialog.Builder(a).setTitle("Radar "+r.versionName).setMessage(message)
            .setNegativeButton("Позже",null).setPositiveButton("Скачать и установить",(d,w)->{
                if(!a.updaterVisible() || busy())return;
                if(!UpdateInstaller.canInstall(a)){
                    AlertDialog permit=new AlertDialog.Builder(a).setTitle("Разреши установку обновлений")
                        .setMessage("В настройках Android разреши установку из Radar. После возврата нажми «Скачать и установить» ещё раз.")
                        .setNegativeButton("Отмена",null).setPositiveButton("В настройки",(pd,pw)->{
                            permissionOffer=r;
                            if(!UpdateInstaller.openPermissionSettings(a)){permissionOffer=null;toast("Настройки установки недоступны.");}
                        }).create();dialog=permit;permit.show();return;
                }
                download(r,allowMetered);
            }).create();
        dialog=next;next.show();
    }
    private void download(UpdateFeed.Release r,boolean allowMetered){
        final UpdateFeed f;
        try{f=feed(allowMetered);}catch(IOException e){toast("Сеть изменилась. Проверь обновление ещё раз.");return;}
        manual=true;active=f;toast("Скачиваю и проверяю APK…");
        worker.execute(()->{
            try{
                UpdateApkVerifier.VerifiedApk apk=f.download(a.getApplicationContext(),r);
                // Always deliver the handle: if the Activity has already paused/died it must be deleted.
                main.post(()->{
                    if(active!=f || !a.updaterVisible()){close(apk);return;}
                    active=null;installing=true;
                    boolean taken=false;
                    try {
                        taken=UpdateInstaller.start(a,apk,a::updaterVisible,result->{
                            if(result!=UpdateInstaller.Result.AWAITING_CONFIRMATION)installing=false;
                            switch(result){
                                case CANCELLED:toast("Установка отменена.");break;
                                case FAILED:case USER_ACTION_UNAVAILABLE:toast("Не удалось установить обновление. Попробуй ещё раз.");break;
                                case INSTALLED:toast("Обновление установлено.");break;
                                default:break;
                            }
                        });
                    } catch(RuntimeException ignored){/* retain ownership and fail closed */}
                    finally{if(!taken){installing=false;close(apk);toast("Установка сейчас недоступна.");}}
                });
            }catch(IOException | RuntimeException e){
                main.post(()->{if(active==f){active=null;toast("Не удалось скачать или проверить APK. Установка отменена.");}});
            }
        });
    }
    private static void close(UpdateApkVerifier.VerifiedApk apk){try{apk.close();}catch(IOException ignored){}}
}
