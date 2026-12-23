package com.lizercool.radar;

import android.content.Context;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import java.util.concurrent.atomic.AtomicBoolean;

/** One bounded run during an Android-authorized work window. */
public final class RadarWorker extends Worker {
    private static final AtomicBoolean NOTICE_OWNER=new AtomicBoolean();
    private volatile VolunteerRunner runner;
    public RadarWorker(Context c,WorkerParameters p){ super(c,p); }
    @Override public Result doWork() {
        Context c=getApplicationContext(); boolean acquired=false;
        try {
            SecureStore s=new SecureStore(c); long g=getInputData().getLong(RadarScheduler.GEN,-1);
            if(isStopped()||!RadarScheduler.eligible(c,s,g)) return Result.success();
            if(!NOTICE_OWNER.compareAndSet(false,true)) return Result.success();
            acquired=true;
            if(isStopped()||!RadarScheduler.eligible(c,s,g)) return Result.success();
            RadarScheduler.showNotice(c);
            // Posting is asynchronous. Never begin a background cycle before the system actually
            // exposes the stop notification. The runner rechecks this during the work as well.
            if(!RadarScheduler.awaitNotice(c) || isStopped()) return Result.success();
            VolunteerRunner r=new VolunteerRunner(c);runner=r;
            if(isStopped()||!RadarScheduler.eligible(c,s,g)) { r.cancel(); return Result.success(); }
            VolunteerRunner.Outcome outcome=r.runScheduled(g);
            // Bounded immediate retries; a later periodic window handles longer outages.
            return outcome==VolunteerRunner.Outcome.RETRY && getRunAttemptCount()<3 && !isStopped()
                    ? Result.retry() : Result.success();
        } catch(RuntimeException e) {
            // Fail closed, never leak credentials or user-selected server/targets into logs.
            return Result.failure();
        } finally {
            runner=null;
            if(acquired) { try { RadarScheduler.clearNotice(c); } finally { NOTICE_OWNER.set(false); } }
        }
    }
    @Override public void onStopped(){ super.onStopped(); VolunteerRunner r=runner;if(r!=null)r.cancel(); }
}
