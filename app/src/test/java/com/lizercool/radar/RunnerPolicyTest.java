package com.lizercool.radar;
import org.junit.Test;
import static org.junit.Assert.*;
/** Offline policy fixtures, no DNS, no Android state and no site receives a measurement. */
public final class RunnerPolicyTest {
 @Test public void fixedLineOnWifiOnly(){
  assertTrue(VolunteerRunner.transportAllowed(true,false,true,false,true,"fixed"));
  assertFalse(VolunteerRunner.transportAllowed(true,false,true,false,false,"fixed"));
  assertFalse(VolunteerRunner.transportAllowed(true,false,true,true,true,"mobile"));
 }
 @Test public void mobileRequiresExplicitConsentAndRightCohort(){
  assertTrue(VolunteerRunner.transportAllowed(false,true,false,true,false,"mobile"));
  assertFalse(VolunteerRunner.transportAllowed(false,true,true,false,true,"mobile"));
  assertFalse(VolunteerRunner.transportAllowed(false,true,true,true,false,"fixed"));
 }
 @Test public void unknownMixedAndDisabledNetworksNeverRun(){
  assertFalse(VolunteerRunner.transportAllowed(true,true,true,true,true,"fixed"));
  assertFalse(VolunteerRunner.transportAllowed(false,false,true,true,true,"fixed"));
  assertFalse(VolunteerRunner.transportAllowed(true,false,false,false,true,"fixed"));
  assertFalse(VolunteerRunner.transportAllowed(true,false,true,true,true,"unknown"));
 }
 @Test public void avoidWrongMeteredTransport(){
  assertTrue(VolunteerRunner.transportAllowed(true,false,true,true,false,"fixed"));
  assertFalse(VolunteerRunner.transportAllowed(false,true,false,false,true,"mobile"));
 }
 @Test public void plugPolicyAndBatteryThreshold(){
  assertTrue(VolunteerRunner.batteryAllowed(20,100,20,false,false));
  assertFalse(VolunteerRunner.batteryAllowed(19,100,20,false,true));
  assertFalse(VolunteerRunner.batteryAllowed(99,100,20,true,false));
  assertTrue(VolunteerRunner.batteryAllowed(9,10,90,true,true));
 }
 @Test public void unknownBatteryNeverMeetsPolicy(){
  assertFalse(VolunteerRunner.batteryAllowed(-1,100,0,false,false));
  assertFalse(VolunteerRunner.batteryAllowed(1,0,0,false,false));
  assertFalse(VolunteerRunner.batteryAllowed(150,100,20,false,true));
 }
 @Test public void oldReportBackoffCannotPreventNewPauseOrDelete(){
  assertFalse(VolunteerRunner.retryDeferred(1000,2000,true,3,4));
  assertTrue(VolunteerRunner.retryDeferred(1000,2000,true,4,4));
  assertTrue(VolunteerRunner.retryDeferred(1000,2000,false,3,4));
  assertFalse(VolunteerRunner.retryDeferred(2000,2000,true,4,4));
 }
}
