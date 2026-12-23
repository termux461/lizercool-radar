package com.lizercool.radar;
import org.junit.Test;
import static org.junit.Assert.*;
/** Local regression matrix: never contacts a real target and doesn't require mock credentials. */
public final class BackgroundConsentRegressionTest {
 @Test public void revokedOrReenrolledGenerationCannotRun() {
  for(boolean stop:new boolean[]{false,true}){
   assertFalse(VolunteerRunner.acceptsScheduled(12,13,true,true,true,stop));
   assertFalse(VolunteerRunner.acceptsScheduled(-1,12,true,true,true,stop));
  }
 }
 @Test public void stopWorkerCannotResumeOrSyncFreshOptIn() {
  assertFalse(VolunteerRunner.acceptsScheduled(13,13,false,true,false,true));
  assertFalse(VolunteerRunner.acceptsScheduled(13,13,false,false,true,true));
  assertTrue(VolunteerRunner.acceptsScheduled(13,13,false,true,true,true));
  assertTrue(VolunteerRunner.acceptsScheduled(13,13,true,true,true,true));
 }
 @Test public void sameGenerationMeasurementMayEnterIndependentConsentChecks() {
  assertTrue(VolunteerRunner.acceptsScheduled(13,13,false,true,false,false));
 }
}
