package com.lizercool.radar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Explicit, non-exported receiver. Persist local stop before any network operation. */
public final class PauseReceiver extends BroadcastReceiver {
    private static final Executor EXEC=Executors.newSingleThreadExecutor();
    @Override public void onReceive(Context context,Intent intent){
        if(intent==null || !RadarScheduler.ACTION_PAUSE.equals(intent.getAction()))return;
        final Context c=context.getApplicationContext();
        // Make in-flight I/O cancellable immediately even if secure-storage I/O needs time.
        PauseLatch.signal(c);
        VolunteerRunner.cancelAll(c);
        PendingResult pending=goAsync();
        EXEC.execute(()->{
            try{ RadarScheduler.pause(c); }
            catch(RuntimeException e){ VolunteerRunner.cancelAll(c); RadarScheduler.cancelMeasurements(c); }
            finally{ pending.finish(); }
        });
    }
}
