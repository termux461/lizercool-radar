package com.lizercool.radar;

import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Real filesystem tests: only a confirmed absent state under a valid directory is fresh. */
public class SecureStoreHotfixTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    @Test public void emptyDirectoryIsFreshAndCreatesNothing() throws Exception {
        File dir = temp.newFolder();
        assertEquals(-1, SecureStore.stateSize(dir));
        assertEquals(0, dir.list().length);
    }
    @Test public void unavailableDirectoryIsNotAReset() throws Exception {
        for (File bad : new File[]{null, temp.newFile(), new File(temp.getRoot(), "missing")}) {
            try { SecureStore.stateSize(bad); fail("storage must be available"); }
            catch (SecureStore.StoreException ex) { assertEquals(SecureStore.Failure.STORAGE_IO,ex.reason()); }
        }
    }
    @Test public void malformedCiphertextIsRetainedAndFailsClosed() throws Exception {
        File dir = temp.newFolder(), file = new File(dir,"radar-node.v1");
        byte[] marker = {1,2,3}; Files.write(file.toPath(), marker);
        try { SecureStore.stateSize(dir); fail("short store"); }
        catch (SecureStore.StoreException ex) { assertEquals(SecureStore.Failure.STATE_UNREADABLE,ex.reason()); }
        assertArrayEquals(marker,Files.readAllBytes(file.toPath()));
    }
    @Test public void nonFileAndDanglingLinkAreNotFreshState() throws Exception {
        File dir = temp.newFolder(), entry = new File(dir,"radar-node.v1");
        Files.createDirectory(entry.toPath());
        try { SecureStore.stateSize(dir); fail("not a state file"); }
        catch (SecureStore.StoreException ex) { assertEquals(SecureStore.Failure.STATE_UNREADABLE,ex.reason()); }
        Files.delete(entry.toPath());
        Files.createSymbolicLink(entry.toPath(), new File(dir,"unavailable").toPath());
        try { SecureStore.stateSize(dir); fail("dangling link"); }
        catch (SecureStore.StoreException ex) { assertEquals(SecureStore.Failure.STATE_UNREADABLE,ex.reason()); }
        assertTrue(Files.isSymbolicLink(entry.toPath()));
    }
}
