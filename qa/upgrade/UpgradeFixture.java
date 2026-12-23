package com.lizercool.radar;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Compiled against 0.1.1, installed ONLY on the clean, disposable debug emulator.
 * Same Android Keystore namespace survives adb install -r; no live account, host or token. */
@RunWith(AndroidJUnit4.class)
public class UpgradeFixture {
    private final Instrumentation ins=InstrumentationRegistry.getInstrumentation();
    private final Context c=ins.getTargetContext();

    private long version() throws Exception {
        assertNotEquals("Debug QA install required",0,c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE);
        return c.getPackageManager().getPackageInfo(c.getPackageName(),0).getLongVersionCode();
    }
    private static boolean hasLabel(View v,String text) {
        if(v instanceof TextView && text.contentEquals(((TextView)v).getText()))return true;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)if(hasLabel(group.getChildAt(i),text))return true;
        }
        return false;
    }
    @Test public void seedPreviousVersion() throws Exception {
        assertEquals(2L,version());
        SecureStore store=new SecureStore(c);
        assertFalse(store.consent()); assertTrue(store.token().isEmpty());
        assertFalse(store.background()); assertFalse(store.publicOptIn());
        // Non-default local limits force the released 0.1.1 implementation to write a real encrypted file.
        store.setNetworkPolicy(true,true,47,13);
        assertTrue(store.chargingOnly()); assertEquals(47,store.minBattery()); assertEquals(13,store.dailyMiB());
    }
    @Test public void verifyAfterReplacement() throws Exception {
        assertTrue("Candidate versionCode must increase over 0.1.1",version()>2L);
        SecureStore store=new SecureStore(c);
        assertTrue(store.wifiOnly()); assertTrue(store.chargingOnly());
        assertEquals(47,store.minBattery()); assertEquals(13,store.dailyMiB());
        assertFalse(store.consent()); assertTrue(store.token().isEmpty());
        assertFalse(store.background()); assertFalse(store.publicOptIn());
        Activity a=ins.startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            ins.waitForIdleSync();
            ins.runOnMainSync(()->{
                View root=a.getWindow().getDecorView();
                assertTrue("Upgraded install did not reach consent screen",hasLabel(root,"Продолжить"));
                assertTrue("Update check missing after upgrade",hasLabel(root,"Проверить обновления"));
            });
        } finally {ins.runOnMainSync(a::finish);ins.waitForIdleSync();}
    }
}
