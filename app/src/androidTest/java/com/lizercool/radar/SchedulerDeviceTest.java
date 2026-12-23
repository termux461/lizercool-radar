package com.lizercool.radar;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** No credentials, packet, remote target or calls to WorkManager.enqueue in these checks. */
@RunWith(AndroidJUnit4.class)
public class SchedulerDeviceTest {
    @Test public void dedicatedChannelAndPrivateReceiver() throws Exception {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        RadarScheduler.ensureChannel(c);
        assertNotNull(c.getSystemService(NotificationManager.class).getNotificationChannel(RadarScheduler.CHANNEL));
        assertFalse(c.getPackageManager().getReceiverInfo(new ComponentName(c,PauseReceiver.class),0).exported);
    }
    @Test public void freshInstallationCannotWorkAndStaleVersionCannotRun() {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SecureStore s=new SecureStore(c);
        if(s.token().isEmpty()) assertFalse(RadarScheduler.eligible(c,s,s.generation()));
        assertFalse(RadarScheduler.eligible(c,s,Long.MIN_VALUE));
    }
}
