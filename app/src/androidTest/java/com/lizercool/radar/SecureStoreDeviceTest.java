package com.lizercool.radar;

import android.content.Context;
import android.content.ContextWrapper;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import static org.junit.Assert.*;

/** AndroidKeyStore and fsync/rename on-device tests. Isolated directory; no production data or network. */
@RunWith(AndroidJUnit4.class)
public class SecureStoreDeviceTest {
    File isolated;
    Context target;
    SecureStore s;
    final String token=hex(3), lease=hex(101);
    static String hex(int n){return String.format(Locale.ROOT,"%064x",n);}
    @Before public void setUp() throws Exception {
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
        isolated=Files.createTempDirectory(app.getNoBackupFilesDir().toPath(),"qa-").toFile();
        target=new ContextWrapper(app){
            @Override public Context getApplicationContext(){return this;}
            @Override public File getNoBackupFilesDir(){return isolated;}
        };
        s=new SecureStore(target);
    }
    @After public void tearDown() throws Exception {
        File[] contents=isolated.listFiles();if(contents!=null)for(File p:contents)Files.deleteIfExists(p.toPath());
        Files.deleteIfExists(isolated.toPath());
    }
    void join(){
        s.setConsent(true);s.setOrigin("https://radar.example");s.setProfile("Москва","Тест","fixed");
        s.saveTokenFor("https://radar.example",token);s.setPublicOptIn(true);s.setPaused(false);
    }
    @Test public void grantOriginBindingAndTamper() throws Exception {
        assertFalse(s.consent());assertFalse(s.background());assertTrue(s.paused());assertTrue(s.wifiOnly());
        join();
        assertEquals(token,new SecureStore(target).token());
        try{s.setOrigin("https://other.example");fail("origin changed");}catch(IllegalArgumentException expected){}
        long g=s.generation();s.setPaused(true);assertFalse(s.canMeasure(g));assertFalse(s.markPauseSynced(g));
        File state=new File(isolated,"radar-node.v1");
        byte[] blob=Files.readAllBytes(state.toPath());
        String disk=new String(blob,StandardCharsets.ISO_8859_1);
        assertFalse(disk.contains(token));assertFalse(disk.contains("radar.example"));
        blob[blob.length-1]^=1; Files.write(state.toPath(),blob);
        try{new SecureStore(target).token();fail("tamper accepted");}catch(IllegalStateException expected){}
    }
    @Test public void rollingBudgetAcrossProcessAndClockRollback(){
        join();long n=10_000_000_000L;
        String ticket=s.reserveHost("one.example",lease,512*1024,n);assertFalse(ticket.isEmpty());
        assertTrue(s.bindIp(ticket,"198.51.100.1",n));
        SecureStore reopened=new SecureStore(target);
        assertTrue(reopened.reserveHost("one.example",hex(102),524288,n+1).isEmpty());
        assertTrue(reopened.reserveHost("other.example",lease,524288,n+1).isEmpty());
        String other=reopened.reserveHost("other.example",hex(103),524288,n+2);assertFalse(other.isEmpty());
        assertFalse(reopened.bindIp(other,"198.51.100.1",n+2));assertFalse(reopened.bindIp(ticket,"198.51.100.2",n+2));
        assertTrue(reopened.reserveHost("third.example",hex(104),524288,n-1).isEmpty());
        assertEquals(1L<<20,reopened.usedBytes(n+2));s.setNetworkPolicy(true,false,20,1);
        assertTrue(reopened.reserveHost("third.example",hex(104),1,n+3).isEmpty());
        assertFalse(reopened.reserveHost("one.example",hex(105),1,n+86_400_004L).isEmpty());
    }
    @Test public void staleRepliesCannotMutateNewEnrollmentOrReportProgress(){
        join(); long old=s.generation();
        s.requestDelete(); long deleting=s.generation(); s.clearDevice(); join(); long current=s.generation();
        android.content.SharedPreferences prefs=target.getSharedPreferences("qa_response_"+isolated.getName(),0);
        Context runnerContext=new ContextWrapper(target){
            @Override public Context getApplicationContext(){return this;}
            @Override public android.content.SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
        };
        VolunteerRunner r=new VolunteerRunner(runnerContext);
        prefs.edit().putString("state","active").putLong("retry_at",42).commit();
        assertEquals(VolunteerRunner.Outcome.SKIPPED,r.auth(old));
        assertEquals(VolunteerRunner.Outcome.SKIPPED,r.finishDeletion(deleting,false));
        assertEquals(VolunteerRunner.Outcome.SKIPPED,r.finishUpload("not-pending",old));
        assertEquals(VolunteerRunner.Outcome.SKIPPED,r.finishUpload("not-pending",current));
        assertEquals(current,s.generation()); assertFalse(s.paused()); assertEquals(token,s.token());
        assertEquals("active",prefs.getString("state","")); assertFalse(prefs.contains("auth"));
        assertEquals(42,prefs.getLong("retry_at",0)); assertFalse(prefs.contains("completed"));
        assertEquals(VolunteerRunner.Outcome.AUTH,r.auth(current));
        assertTrue(s.paused()); assertTrue(prefs.getBoolean("auth",false));
        prefs.edit().clear().commit();
    }
    @Test public void failedPauseSurvivesStorageRecoveryAndFreshContext() throws Exception {
        join();s.setBackground(true);
        long old=s.generation();
        assertTrue(s.canMeasure(old));
        File state=new File(isolated,"radar-node.v1");
        byte[] good=Files.readAllBytes(state.toPath()), bad=good.clone();
        bad[0]=7;Files.write(state.toPath(),bad);
        try{s.setPaused(true);fail("pause write should fail on unreadable state");}
        catch(SecureStore.StoreException expected){assertEquals(SecureStore.Failure.STATE_VERSION,expected.reason());}
        assertTrue(new File(isolated,PauseLatch.FILE_NAME).isFile());
        Files.write(state.toPath(),good);
        // A fresh Context has no previous in-memory latch: only the durable marker can stop it.
        Context reopenedContext=new ContextWrapper(target) {
            @Override public Context getApplicationContext(){return this;}
            @Override public File getNoBackupFilesDir(){return isolated;}
        };
        SecureStore reopened=new SecureStore(reopenedContext);
        assertTrue(reopened.paused());assertTrue(reopened.pausePending());
        assertFalse(reopened.canMeasure(old));
        long stopped=reopened.generation();
        assertFalse(reopened.canMeasure(stopped));assertNotEquals(old,stopped);
        assertEquals(token,reopened.token());
        reopened.setNetworkPolicy(true,false,25,10);
        assertTrue(reopened.paused());assertFalse(reopened.canMeasure(reopened.generation()));
        reopened.setPaused(false); // explicit resume after healthy state retained
        assertTrue(reopened.canMeasure(reopened.generation()));
        assertFalse(new File(isolated,PauseLatch.FILE_NAME).exists());
        assertFalse(reopened.canMeasure(old));
    }
    @Test public void invalidPauseMarkerNeverGrantsMeasurement() throws Exception {
        join();File marker=new File(isolated,PauseLatch.FILE_NAME);
        assertTrue(marker.mkdir());
        assertFalse(s.canMeasure(s.generation()));assertTrue(s.paused());
        try{s.setPaused(false);fail("invalid marker must never be cleared automatically");}
        catch(SecureStore.StoreException expected){assertEquals(SecureStore.Failure.STORAGE_IO,expected.reason());}
        assertTrue(marker.isDirectory());assertFalse(s.canMeasure(s.generation()));
    }
    @Test public void persistedRetryAndConfirmedDeletion(){
        join();long t=System.currentTimeMillis(),g=s.generation();
        String exact="{\"check_id\":3,\"lease_id\":\""+lease+"\",\"ok\":true,\"latency_ms\":12}";
        assertTrue(s.setPendingResult(exact,t+30_000,g,"public.example","https",t));
        SecureStore after=new SecureStore(target);
        assertEquals(exact,after.pendingResult());assertEquals(t+30_000,after.pendingUntil());
        assertTrue(after.finishPendingResult(exact,g));assertFalse(s.finishPendingResult(exact,g));assertEquals(1,s.history().length());
        s.requestDelete();assertTrue(after.deletePending());assertFalse(after.consent());assertFalse(after.canMeasure(g));
        assertEquals(token,after.token());assertEquals(0,after.history().length());
        assertEquals("",after.operator());assertEquals("",after.region());assertEquals("",after.pendingResult());
        assertEquals("https://radar.example",after.origin());
        after.clearDevice();assertFalse(s.deletePending());assertTrue(s.token().isEmpty());assertTrue(s.origin().isEmpty());
    }
}
