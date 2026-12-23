package com.lizercool.radar;

import android.content.Context;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** Only reconciliation of explicit local pause/withdrawal; never performs any probe. */
public final class ControlWorker extends Worker {
    private volatile VolunteerRunner runner;
    public ControlWorker(Context c,WorkerParameters p){ super(c,p); }
    @Override public Result doWork(){
        SecureStore s=new SecureStore(getApplicationContext());
        try {
            long expected=getInputData().getLong(RadarScheduler.GEN,-1);
            if(isStopped() || s.token().isEmpty() || !VolunteerRunner.acceptsScheduled(expected,s.generation(),s.deletePending(),s.pausePending(),s.paused(),true)) return Result.success();
            VolunteerRunner r=new VolunteerRunner(getApplicationContext()); runner=r;
            if(isStopped()){r.cancel(); return Result.success();}
            VolunteerRunner.Outcome out=r.syncStop(expected);
            // Retry temporary failure on this generation only. Leave durable intent untouched
            // after the cap; reopening Radar retries it, never resumes measurement.
            if(!isStopped() && getRunAttemptCount()<7 && VolunteerRunner.acceptsScheduled(expected,s.generation(),s.deletePending(),s.pausePending(),s.paused(),true) &&
                    (out==VolunteerRunner.Outcome.RETRY || out==VolunteerRunner.Outcome.SKIPPED))
                return Result.retry();
            return Result.success();
        } catch(RuntimeException e){return Result.failure();}
        finally{runner=null;}
    }
    @Override public void onStopped(){ super.onStopped(); VolunteerRunner r=runner;if(r!=null)r.cancel(); }
}
