package com.lizercool.radar;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Entry point and state-based navigation. No server address, credentials or synthetic measurements. */
public final class MainActivity extends Activity {
    private static final int NOTIFICATIONS_REQUEST = 731;
    private static final String PREFS="radar_ui_v1";
    private static final AtomicBoolean REGISTERING = new AtomicBoolean();
    private static final ExecutorService ENROLL = Executors.newSingleThreadExecutor(r -> {
        Thread t=new Thread(r,"radar-manual-enrollment");t.setDaemon(true);return t;
    });
    private final ExecutorService operations=Executors.newSingleThreadExecutor(r -> {
        Thread t=new Thread(r,"radar-visible-action");t.setDaemon(true);return t;
    });
    private final Handler handler=new Handler(Looper.getMainLooper());
    private SecureStore store;
    private RadarUi ui;
    private UpdateUi updates;
    UpdateUi updates(){return updates;}
    boolean updaterVisible(){return visible && alive();}
    boolean enrolledForUpdateChecks(){return !failed && screen>=3 && screen!=12;}
    boolean mayOfferUpdate(){return !failed && updaterVisible() && !busy() && screen!=2 && screen!=7 && screen!=11 && hasWindowFocus();}
    private SharedPreferences prefs,statusPrefs;
    private int screen=1;
    private boolean started,visible,notificationRequest,failed;
    private long requestedGeneration=-1;
    private String message="";
    private volatile VolunteerRunner foreground;
    private boolean running;
    private android.window.OnBackInvokedCallback modernBack;
    private void updateBackHandling(){
        if(Build.VERSION.SDK_INT<33)return;
        boolean handles=!failed && (screen==2||screen==6||screen==7||screen==8||screen==9||screen==10||screen==11);
        if(handles && modernBack==null){
            modernBack=this::onBackPressed;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,modernBack);
        } else if(!handles && modernBack!=null){
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(modernBack);
            modernBack=null;
        }
    }
    private final Runnable observe=() -> {
        if(!started || failed || isFinishing() || isDestroyed()) return;
        guardScreen(()->{
            // Do not rebuild a form, check box, modal, or IME on ordinary API updates.
            if(screen==2 && !store.token().isEmpty()) { show(statusScreen()); return; }
            if(screen>=3 && store.token().isEmpty()) { show(entryScreen()); return; }
            if(isStatus(screen) || screen==8 || screen==9) show(isStatus(screen)?statusScreen():historyScreen());
        });
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener changed=(p,k)->{
        if(started) {handler.removeCallbacks(observe);handler.postDelayed(observe,300);}
    };

    public SecureStore store(){return store;}
    public RadarUi ui(){return ui;}
    public VolunteerRunner.Snapshot snapshot(){return VolunteerRunner.snapshot(this);}
    public boolean busy(){return running || REGISTERING.get();}
    public String message(){return message;}
    public boolean enrollmentReplyUnknown(){return !REGISTERING.get() && prefs.getBoolean("enroll_reply_unknown",false);}
    private boolean draftTaken;
    OnboardingScreens.Draft takeEnrollmentDraft(){
        if(draftTaken) return null;
        draftTaken=true;
        Object retained=getLastNonConfigurationInstance();
        return retained instanceof OnboardingScreens.Draft ? (OnboardingScreens.Draft)retained : null;
    }
    @Override public Object onRetainNonConfigurationInstance(){
        // In-memory only, deliberately omit the invite and any permission/consent decision.
        return !failed && screen==2 ? OnboardingScreens.draft(getWindow().getDecorView()) : null;
    }
    public String themeMode(){return prefs.getString("theme","system");}

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        guardScreen(()->{
            // Updates use their own preferences, never the device token or SecureStore.
            updates=new UpdateUi(this);
            store=new SecureStore(this);prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
            statusPrefs=getSharedPreferences("radar_status_v1",MODE_PRIVATE);
            ui=new RadarUi(this,themeMode());
            int first=entryScreen();
            // No secrets or authorization decisions are restored from Android instance state.
            if(state!=null && !store.token().isEmpty() && !store.deletePending()){
                int restored=state.getInt("screen",first);
                if(restored>=3 && restored<=12) first=restored;
            }
            if(first==2 && prefs.getBoolean("enroll_reply_unknown",false) && !REGISTERING.get())
                message="Подтверждение предыдущей заявки не получено. Уточни у администратора, использовано ли приглашение.";
            String deleted=snapshot().state;
            if(first==1 && deleted.equals("delete_unconfirmed")) message="На телефоне данные удалены. Сервер не принял прежний токен; удаление записи не подтверждено.";
            if(first==1 && deleted.equals("deleted")) message="Устройство отключено. Сервер подтвердил удаление.";
            show(first);
        });
    }
    @Override protected void onStart(){
        super.onStart();started=true;
        if(!failed) {
            guardScreen(()->{
                prefs.registerOnSharedPreferenceChangeListener(changed);
                statusPrefs.registerOnSharedPreferenceChangeListener(changed);
                if(!store.token().isEmpty()) {
                    if(store.deletePending() || store.paused() && store.pausePending()) RadarScheduler.syncControl(this);
                    RadarScheduler.reconcile(this); // never turns consent on
                }
            });
            observe.run();
        }
    }
    @Override protected void onResume(){super.onResume();visible=true;if(updates!=null){try{updates.resume();}catch(RuntimeException e){if(!failed)recover(e);else toast("Проверка обновления недоступна.");}}}
    @Override protected void onPause(){visible=false;if(updates!=null)updates.pause();cancelOwned();super.onPause();}
    @Override protected void onStop(){
        started=false;cancelOwned();handler.removeCallbacks(observe);
        if(prefs!=null)prefs.unregisterOnSharedPreferenceChangeListener(changed);
        if(statusPrefs!=null)statusPrefs.unregisterOnSharedPreferenceChangeListener(changed);
        super.onStop();
    }
    @Override protected void onDestroy(){if(updates!=null)updates.destroy();if(Build.VERSION.SDK_INT>=33 && modernBack!=null){getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(modernBack);modernBack=null;}cancelOwned();operations.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy();}
    @Override protected void onSaveInstanceState(Bundle b){
        super.onSaveInstanceState(b);b.putInt("screen",screen);
        // Other Views, notably text fields, must not stash invitation codes.
        b.remove("android:viewHierarchyState");
    }
    private void cancelOwned(){ VolunteerRunner v=foreground;if(v!=null)v.cancel(); }
    private boolean alive(){return !isFinishing()&&!isDestroyed();}
    private void toast(String s){message=s;if(started && alive() && !s.isEmpty()) Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void guarded(Runnable r){
        if(failed)return;
        try {r.run();}
        catch(IllegalArgumentException e){toast("Проверь введённые значения и состояние подключения.");}
        catch(RuntimeException e){recover(e);}
    }
    // Rendering exceptions, even IllegalArgumentException, are not form validation errors.
    private void guardScreen(Runnable action){
        if(failed)return;
        try{action.run();}catch(RuntimeException e){recover(e);}
    }
    private void recover(RuntimeException failure){
        if(failed)return;
        failed=true;
        handler.removeCallbacks(observe);
        cancelOwned();VolunteerRunner.cancelAll(this);
        try{RadarScheduler.cancelMeasurements(this);}catch(RuntimeException ignored){/* workers independently require readable consent */}
        try{updateBackHandling();}catch(RuntimeException ignored){/* system back exits recovery */}
        String code="APP_START";
        String detail="Не удалось открыть экран Radar. Это не обязательно ошибка данных. Попробуй ещё раз или проверь обновление.";
        if(failure instanceof SecureStore.StoreException){
            SecureStore.Failure reason=((SecureStore.StoreException)failure).reason();
            code=reason.name();
            switch(reason){
                case KEY_UNAVAILABLE: detail="Хранилище ключей Android недоступно. Разблокируй устройство и попробуй ещё раз.";break;
                case STORAGE_IO: detail="Не удалось прочитать или сохранить настройки. Проверь свободное место и попробуй ещё раз.";break;
                case STATE_VERSION: detail="Эта версия Radar не поддерживает формат сохранённых настроек. Проверь обновление.";break;
                case STATE_UNREADABLE: detail="Не удалось прочитать защищённые настройки. Попробуй ещё раз или проверь обновление.";break;
            }
        }
        // Diagnostics must never contain the exception message (it may include an origin or token).
        android.util.Log.w("RadarStartup","Recovery: "+code);
        // Do not depend on the design components or preferences that may have failed to initialize.
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setFitsSystemWindows(true);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setGravity(Gravity.CENTER_VERTICAL);
        int pad=Math.round(24*getResources().getDisplayMetrics().density);
        box.setPadding(pad,pad,pad,pad);
        TextView heading=new TextView(this);heading.setTextSize(24);heading.setText("Radar приостановлен");box.addView(heading);
        TextView body=new TextView(this);body.setTextSize(16);body.setPadding(0,pad/2,0,pad/2);
        body.setText(detail+"\n\nДанные не сброшены. Код: "+code);box.addView(body);
        Button retry=new Button(this);retry.setAllCaps(false);retry.setText("Повторить");box.addView(retry);
        retry.setOnClickListener(v->{if(alive()){retry.setEnabled(false);recreate();}});
        Button update=new Button(this);update.setAllCaps(false);update.setText("Проверить обновления");box.addView(update);
        update.setOnClickListener(v->{
            if(!updaterVisible())return;
            try{if(updates==null)updates=new UpdateUi(this);updates.manualCheck();}
            catch(RuntimeException ignored){toast("Проверка обновления сейчас недоступна.");}
        });
        scroll.addView(box);setContentView(scroll);
    }
    private static boolean isStatus(int id){return id==3||id==4||id==5||id==12;}
    private int historyScreen(){return store.history().length()==0?8:9;}
    private int entryScreen(){
        if(store.deletePending() || !store.token().isEmpty())return statusScreen();
        return store.consent()?2:1;
    }
    private int statusScreen(){
        VolunteerRunner.Snapshot s=snapshot();
        if(store.deletePending() || s.offline || s.authRequired || s.blocked)return 12;
        if(!s.approved)return 3;
        return store.background() && !store.paused() && store.publicOptIn() && RadarScheduler.notificationsAllowed(this)?5:4;
    }
    public void show(int id){guardScreen(()->{
        int page=id;
        if(page<1||page>12)page=entryScreen();
        if(store.token().isEmpty()&&!store.deletePending())page=store.consent()?2:1;
        else if(page<3)page=statusScreen();
        if(store.deletePending())page=12;
        if(isStatus(page))page=statusScreen();
        if(page==8||page==9)page=historyScreen();
        screen=page;updateBackHandling();
        switch(screen){
            case 1:case 2: OnboardingScreens.render(this,screen);break;
            case 6:case 7:case 10:case 11: SettingsScreens.render(this,screen);break;
            default:DashboardScreens.render(this,screen);
        }
    });}
    public void tab(int index){guarded(()->{switch(index){case 0:show(statusScreen());break;case 1:show(6);break;case 2:show(historyScreen());break;case 3:show(10);break;default:break;}});}
    public void back(){onBackPressed();}
    // API 33+ registers OnBackInvokedCallback in updateBackHandling(); this override is the legacy fallback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){
        if(failed){super.onBackPressed();return;}
        if(screen==7){show(6);return;}if(screen==11){show(10);return;}
        if(screen==6||screen==8||screen==9||screen==10){tab(0);return;}
        if(screen==2 && !REGISTERING.get()){guarded(()->{if(store.token().isEmpty()){store.setConsent(false);show(1);}});return;}
        super.onBackPressed();
    }
    public void acceptConsent(){guarded(()->{
        if(screen!=1 || !store.token().isEmpty() || store.deletePending())return;
        store.setConsent(true);message="";show(2);
    });}
    public void register(String origin,String invite,String region,String operator,String netType){
        guarded(()->{
            if(!visible || screen!=2 || !store.consent() || store.deletePending() || !store.token().isEmpty() || REGISTERING.get())return;
            String canonical=RadarApi.normalizeOrigin(origin==null?"":origin.trim());
            String reg=region==null?"":region.trim(),op=operator==null?"":operator.trim(),code=invite==null?"":invite.trim();
            if(reg.isEmpty()||op.isEmpty()||code.isEmpty()){toast("Заполни приглашение, регион и оператора.");return;}
            Runnable submit=()->guarded(()->submitRegistration(canonical,code,reg,op,netType));
            if(prefs.getBoolean("enroll_reply_unknown",false)){
                new AlertDialog.Builder(this).setTitle("Отправить новую заявку?")
                        .setMessage("Ответ на прежнюю заявку потерян. Проверь у администратора, что это приглашение действительно, прежде чем отправлять ещё раз.")
                        .setNegativeButton("Назад",null).setPositiveButton("Отправить",(d,w)->submit.run()).show();
            } else submit.run();
        });
    }
    private void submitRegistration(String origin,String code,String region,String operator,String netType){
        if(!visible||!alive()||!store.consent()||store.deletePending()||!store.token().isEmpty()||!REGISTERING.compareAndSet(false,true))return;
        Context app=getApplicationContext();
        try{store.setOrigin(origin);store.setProfile(region,operator,netType);
            if(!prefs.edit().putBoolean("enroll_reply_unknown",true).commit())throw new IllegalStateException();
            ENROLL.execute(()->{
                boolean confirmed=false;
                String result;
                RadarApi api=null;
                try{
                    api=new RadarApi(origin,null);
                    String token=api.register(code,region,operator,netType).getString("token");
                    new SecureStore(app).saveTokenFor(origin,token);
                    VolunteerRunner.resetSnapshot(app);
                    confirmed=true;result="Заявка отправлена. До одобрения замеров не будет.";
                }catch(RadarApi.ApiException ex){
                    confirmed=ex.status>=400 && ex.status<500 && ex.status!=408;
                    switch(ex.status){
                        case 400:result="Проверь поля заявки.";break;
                        case 401:case 403:case 409:result="Приглашение недействительно, истекло или уже использовано. Обратись к администратору.";break;
                        case 429:result="Слишком много заявок. Повтори позже.";break;
                        default:result="Сервер не принял заявку. Уточни её статус у администратора.";
                    }
                }catch(Exception ex){result="Ответ на регистрацию не получен. Не отправляй заявку повторно, пока не уточнишь её статус.";}
                finally{if(api!=null)api.cancel();}
                REGISTERING.set(false);
                SharedPreferences.Editor e=app.getSharedPreferences(PREFS,MODE_PRIVATE).edit().putLong("enrollment_event",System.currentTimeMillis());
                if(confirmed)e.remove("enroll_reply_unknown");e.apply();
                final String safe=result;handler.post(()->{
                    if(!alive())return;message=safe;if(!started)return;
                    toast(safe);guarded(()->{if(!store.token().isEmpty())show(statusScreen());});
                });
            });
            toast("Отправляю заявку…");
        }catch(RuntimeException e){REGISTERING.set(false);throw e;}
    }
    public void refresh(){guarded(()->{
        if(store.token().isEmpty()){show(entryScreen());return;}
        run(true);
    });}
    private void run(boolean control){
        if(running || !visible || !alive())return;
        running=true;VolunteerRunner v=new VolunteerRunner(this);foreground=v;
        operations.execute(()->{
            VolunteerRunner.Outcome out=control?v.syncControl():v.runOnce(false);
            handler.post(()->{
                if(!alive())return;if(foreground==v)foreground=null;running=false;
                if(!started)return;
                guarded(()->{
                    if(out==VolunteerRunner.Outcome.ERROR)toast("Не удалось завершить операцию. Проверь статус узла.");
                    else if(out==VolunteerRunner.Outcome.RETRY)toast("Сейчас связаться не удалось. Повтори позже.");
                    else if(!control && "idle".equals(snapshot().state))toast("Опрос завершён. Если выполнен замер, он появится в истории.");
                    if(isStatus(screen)||screen==8||screen==9||store.token().isEmpty())show(store.token().isEmpty()?entryScreen():screen);
                });
            });
        });
    }
    private boolean mayStart(){
        VolunteerRunner.Snapshot s=snapshot();
        if(!visible || !alive() || store.token().isEmpty() || store.deletePending() || !store.consent() ||
                !s.approved || s.blocked || s.authRequired || s.offline){
            toast("Сначала обнови статус и дождись одобрения устройства.");return false;
        }return true;
    }
    public void startForeground(){guarded(()->{
        if(busy()||!mayStart())return;
        new AlertDialog.Builder(this).setTitle("Проверить очередь сейчас?")
            .setMessage("Разрешаешь один запрос задания для публичного каталога и замер, если задание есть? Radar продолжит только пока этот экран открыт. Фоновый режим включается отдельно.")
            .setNegativeButton("Отмена",null).setPositiveButton("Разрешаю",(d,w)->guarded(()->{
                if(!mayStart()||busy())return;
                if(store.background()){store.setBackground(false);RadarScheduler.cancelMeasurements(this);}
                store.setPublicOptIn(true);store.setPaused(false);message="";run(false);show(statusScreen());
            })).show();
    });}
    public void confirmBackground(){guarded(()->{
        if(screen!=7||!mayStart())return;
        RadarScheduler.ensureChannel(this);
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            if(notificationRequest)return;notificationRequest=true;requestedGeneration=store.generation();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFICATIONS_REQUEST);return;
        }
        enableBackground();
    });}
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request!=NOTIFICATIONS_REQUEST)return;
        boolean intended=notificationRequest;notificationRequest=false;
        if(!intended)return;
        guarded(()->{
            if(screen!=7 || requestedGeneration!=store.generation())return;
            if(results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED) {
                // Some Android versions deliver the result immediately before onResume.
                pendingGrant=true;if(visible)consumeGrant();
            }else toast("Фоновый режим не включён: нужны видимые уведомления с кнопкой паузы.");
        });
    }
    private boolean pendingGrant;
    @Override protected void onPostResume(){super.onPostResume();if(pendingGrant)guarded(this::consumeGrant);}
    private void consumeGrant(){pendingGrant=false;if(screen==7 && requestedGeneration==store.generation())enableBackground();}
    private void enableBackground(){
        if(!mayStart())return;
        if(!RadarScheduler.notificationsAllowed(this)){toast("Разреши уведомления Radar и канал фоновых проверок в настройках Android.");return;}
        store.setPublicOptIn(true);store.setBackground(true);store.setPaused(false);
        RadarScheduler.start(this);message="Фон включён. Время следующего запуска выбирает Android.";show(statusScreen());
    }
    public void pauseMeasurements(){guarded(()->{RadarScheduler.pause(this);cancelOwned();toast("Замеры остановлены на этом устройстве.");tab(0);});}
    public void disableBackground(){guarded(()->{
        store.setBackground(false);RadarScheduler.pause(this);cancelOwned();toast("Фоновый режим выключен.");show(6);
    });}
    public void applyPolicy(boolean wifi,boolean mobile,boolean charging,int minBattery,int dailyMiB){guarded(()->{
        store.setNetworkPolicy(wifi,mobile,charging,minBattery,dailyMiB);VolunteerRunner.cancelAll(this);
        RadarScheduler.reconcile(this);show(6);
    });}
    public void revoke(){guarded(()->{
        if(screen!=11)return;cancelOwned();RadarScheduler.revoke(this);
        message="Замеры остановлены. Удаление записи на сервере ожидает подтверждения.";show(entryScreen());
    });}
    public void setTheme(String mode){guarded(()->{
        if(!("system".equals(mode)||"light".equals(mode)||"dark".equals(mode)))return;
        prefs.edit().putString("theme",mode).apply();ui=new RadarUi(this,mode);show(screen);
    });}
}
