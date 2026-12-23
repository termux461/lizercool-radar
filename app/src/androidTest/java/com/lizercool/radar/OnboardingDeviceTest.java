package com.lizercool.radar;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Run only on a clean QA install. Never resets an existing volunteer or submits an invitation. */
@RunWith(AndroidJUnit4.class)
public class OnboardingDeviceTest {
    private static TextView find(View v,String label) {
        if(v instanceof TextView && label.contentEquals(((TextView)v).getText())) return (TextView)v;
        if(v instanceof ViewGroup){ ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){TextView t=find(g.getChildAt(i),label);if(t!=null)return t;} }
        return null;
    }
    private static int countInputs(View v) {
        int n=v instanceof EditText?1:0;
        if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++)n+=countInputs(g.getChildAt(i));} return n;
    }
    @Test public void deniedNotificationsCannotEnableBackground() {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        org.junit.Assume.assumeTrue("API 33+ runtime permission", android.os.Build.VERSION.SDK_INT>=33);
        org.junit.Assume.assumeTrue("Run with notifications denied", c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED);
        RadarScheduler.ensureChannel(c);
        assertFalse(RadarScheduler.notificationsAllowed(c));
        SecureStore store=new SecureStore(c);
        assertFalse(RadarScheduler.eligible(c,store,store.generation()));
    }
    @Test public void userMustConsentAndRegistrationRequiresInput() {
        Instrumentation ins=InstrumentationRegistry.getInstrumentation(); Context c=ins.getTargetContext();
        SecureStore store=new SecureStore(c);
        org.junit.Assume.assumeTrue("Requires a clean, standalone QA installation", !store.consent() && store.token().isEmpty());
        long lastBefore=c.getSharedPreferences("radar_updates_v1",Context.MODE_PRIVATE).getLong("last",0);
        Activity a=ins.startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            ins.waitForIdleSync();
            ins.runOnMainSync(()-> {
                View root=a.getWindow().getDecorView();
                assertNotNull(find(root,"Проверить обновления"));
                assertEquals(lastBefore,c.getSharedPreferences("radar_updates_v1",Context.MODE_PRIVATE).getLong("last",0));
                TextView next=find(root,"Продолжить"); assertNotNull(next); assertFalse(next.isEnabled());
                TextView cb=find(root,"Разрешаю передавать эти данные."); assertTrue(cb instanceof CheckBox);
                cb.performClick(); assertTrue(next.isEnabled()); next.performClick();
            });
            ins.waitForIdleSync();
            ins.runOnMainSync(()-> {
                View root=a.getWindow().getDecorView();
                assertNotNull(find(root,"Подключить устройство"));
                assertEquals(4,countInputs(root));
                assertNotNull(find(root,"Проверить обновления"));
                TextView submit=find(root,"Отправить заявку"); assertNotNull(submit); assertFalse(submit.isEnabled());
            });
            assertTrue(store.token().isEmpty()); assertFalse(store.background()); assertFalse(store.publicOptIn());
            assertFalse(RadarScheduler.eligible(c,store,store.generation()));
        } finally {
            ins.runOnMainSync(a::finish); ins.waitForIdleSync();
            if(store.token().isEmpty()) store.setConsent(false);
        }
    }
}
