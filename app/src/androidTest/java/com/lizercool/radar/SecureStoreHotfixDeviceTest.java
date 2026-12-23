package com.lizercool.radar;

import android.content.Context;
import android.content.ContextWrapper;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Isolated directory in the test application. No network, default changes or real user data. */
@RunWith(AndroidJUnit4.class)
public class SecureStoreHotfixDeviceTest {
    private File isolated, available;
    private SecureStore store;
    @Before public void setUp() throws Exception {
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
        isolated=Files.createTempDirectory(app.getNoBackupFilesDir().toPath(),"storage-retry-").toFile();
        available=isolated;
        store=new SecureStore(new ContextWrapper(app) {
            @Override public Context getApplicationContext(){return this;}
            @Override public File getNoBackupFilesDir(){return available;}
        });
    }
    @After public void tearDown() throws Exception {
        Files.deleteIfExists(new File(isolated,"radar-node.v1").toPath());
        Files.deleteIfExists(new File(isolated,"radar-node.new").toPath());
        Files.deleteIfExists(new File(isolated,PauseLatch.FILE_NAME).toPath());
        Files.deleteIfExists(isolated.toPath());
    }
    private void expect(SecureStore.Failure reason,Runnable read) {
        try { read.run(); fail("must not proceed"); }
        catch(SecureStore.StoreException ex) { assertEquals(reason,ex.reason()); }
    }
    @Test public void temporarilyUnavailableDirectoryDoesNotLosePriorState() throws Exception {
        assertFalse(store.consent()); assertTrue(store.paused()); assertEquals(0,isolated.list().length);
        store.setConsent(true); store.setOrigin("https://radar.example");
        String token=String.format(java.util.Locale.ROOT,"%064x",22);
        store.saveTokenFor("https://radar.example",token);
        File file=new File(isolated,"radar-node.v1");
        byte[] before=Files.readAllBytes(file.toPath());
        available=null;
        expect(SecureStore.Failure.STORAGE_IO, ()->store.canMeasure(store.generation()));
        expect(SecureStore.Failure.STORAGE_IO, ()->store.setConsent(false));
        available=isolated;
        assertArrayEquals(before,Files.readAllBytes(file.toPath()));
        assertEquals(token,store.token()); assertFalse(store.background()); assertTrue(store.paused());
    }
    @Test public void pauseWhileDirectoryUnavailableBlocksAndPersistsAfterRecovery() throws Exception {
        store.setConsent(true);store.setOrigin("https://radar.example");
        store.saveTokenFor("https://radar.example",String.format(java.util.Locale.ROOT,"%064x",23));
        store.setPublicOptIn(true);store.setBackground(true);store.setPaused(false);
        long old=store.generation();assertTrue(store.canMeasure(old));
        available=null;
        expect(SecureStore.Failure.STORAGE_IO,()->store.setPaused(true));
        available=isolated;
        assertFalse(store.canMeasure(old));assertTrue(store.paused());
        assertTrue(new File(isolated,PauseLatch.FILE_NAME).isFile());
        store.setPaused(false);
        assertTrue(store.canMeasure(store.generation()));
    }
    @Test public void futureVersionIsKeptEvenAfterAnAttemptedWrite() throws Exception {
        byte[] marker=new byte[32]; Arrays.fill(marker,(byte)7);
        File state=new File(isolated,"radar-node.v1"); Files.write(state.toPath(),marker);
        expect(SecureStore.Failure.STATE_VERSION, ()->store.consent());
        expect(SecureStore.Failure.STATE_VERSION, ()->store.setConsent(false));
        assertArrayEquals(marker,Files.readAllBytes(state.toPath()));
    }
}
