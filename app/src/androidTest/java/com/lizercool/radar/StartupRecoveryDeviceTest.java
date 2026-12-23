package com.lizercool.radar;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** QA install only. Does not write, replace or delete protected state or send an update request. */
@RunWith(AndroidJUnit4.class)
public class StartupRecoveryDeviceTest {
    private final Instrumentation ins=InstrumentationRegistry.getInstrumentation();
    private final Context c=ins.getTargetContext();
    private static TextView find(View v,String label){
        if(v instanceof TextView && label.contentEquals(((TextView)v).getText()))return (TextView)v;
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){
                TextView t=find(g.getChildAt(i),label);if(t!=null)return t;
            }
        }
        return null;
    }
    private void requireQaWelcome(){
        SecureStore store=new SecureStore(c);
        Assume.assumeTrue("Clean QA onboarding only",!store.consent() && store.token().isEmpty() && !store.deletePending());
    }
    private MainActivity launch(){
        return (MainActivity)ins.startActivitySync(new Intent(c,MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }
    private MainActivity resumedOtherThan(Activity old){
        AtomicReference<MainActivity> current=new AtomicReference<>();
        long deadline=SystemClock.elapsedRealtime()+10000;
        do{
            ins.waitForIdleSync();
            ins.runOnMainSync(()->{
                for(Activity a:ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED))
                    if(a!=old && a instanceof MainActivity)current.set((MainActivity)a);
            });
            if(current.get()!=null)return current.get();
            SystemClock.sleep(40);
        }while(SystemClock.elapsedRealtime()<deadline);
        return null;
    }
    @Test public void freshWindowDisplaysWelcomeNotRecovery(){
        requireQaWelcome();
        MainActivity a=launch();
        try{
            ins.waitForIdleSync();
            ins.runOnMainSync(()->{
                View root=a.getWindow().getDecorView();
                assertNull(find(root,"Radar приостановлен"));
                assertNotNull(find(root,"Продолжить"));
                assertNotNull(find(root,"Проверить обновления"));
            });
        }finally{ins.runOnMainSync(a::finish);ins.waitForIdleSync();}
    }
    @Test public void retryAfterTransientUiFaultRestoresWelcomeWithoutReset(){
        requireQaWelcome();
        SharedPreferences ui=c.getSharedPreferences("radar_ui_v1",Context.MODE_PRIVATE);
        boolean prior=ui.contains("theme");
        String theme=ui.getString("theme","system");
        SharedPreferences updates=c.getSharedPreferences("radar_updates_v1",Context.MODE_PRIVATE);
        java.util.Map<String,?> priorUpdates=new java.util.HashMap<>(updates.getAll());
        SecureStore store=new SecureStore(c);
        long generation=store.generation();
        MainActivity old=null,recovered=null;
        try{
            assertTrue(ui.edit().putInt("theme",1).commit()); // UI type fault, not encrypted state corruption
            final MainActivity a=old=launch();
            ins.waitForIdleSync();
            ins.runOnMainSync(()->{
                View root=a.getWindow().getDecorView();
                assertNotNull(find(root,"Radar приостановлен"));
                assertTrue(find(root,"Проверить обновления").isClickable());
                assertTrue(a.updaterVisible());assertFalse(a.enrolledForUpdateChecks());
                assertNull(find(root,"Продолжить"));
            });
            assertEquals(priorUpdates,updates.getAll()); // no auto-check in recovery
            assertTrue((prior?ui.edit().putString("theme",theme):ui.edit().remove("theme")).commit());
            ins.runOnMainSync(()->find(a.getWindow().getDecorView(),"Повторить").performClick());
            final MainActivity b=recovered=resumedOtherThan(a);
            assertNotNull("Retry should recreate and return to onboarding",b);
            ins.runOnMainSync(()->assertNotNull(find(b.getWindow().getDecorView(),"Продолжить")));
            assertEquals(generation,store.generation());
            assertFalse(store.consent());assertFalse(store.publicOptIn());assertFalse(store.background());
            assertEquals(priorUpdates,updates.getAll());
        }finally{
            (prior?ui.edit().putString("theme",theme):ui.edit().remove("theme")).commit();
            final MainActivity first=old, last=recovered;
            ins.runOnMainSync(()->{if(first!=null && !first.isDestroyed())first.finish();if(last!=null && !last.isDestroyed())last.finish();});
            ins.waitForIdleSync();
        }
    }
}
