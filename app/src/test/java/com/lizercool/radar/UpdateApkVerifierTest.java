package com.lizercool.radar;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import static org.junit.Assert.*;

public final class UpdateApkVerifierTest {
    @Rule public TemporaryFolder staging = new TemporaryFolder();
    private static final String NAME = "com.lizercool.radar";
    private static final String CERT = "a".repeat(64);
    private static final String OTHER = "b".repeat(64);
    private static final String ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final byte[] DATA = "abc".getBytes(StandardCharsets.UTF_8);

    @Test public void acceptsNewVersionWithSameSignerAndPackage() throws Exception {
        UpdateApkVerifier.verifyIdentity(NAME, 1, Set.of(CERT), NAME, 2, Set.of(CERT), 2);
    }
    @Test public void rejectsWrongPackage() {
        assertThrows(IOException.class, () -> UpdateApkVerifier.verifyIdentity(
                NAME, 1, Set.of(CERT), "another.app", 2, Set.of(CERT), 2));
    }
    @Test public void rejectsDowngradeReinstallAndUnadvertisedVersion() {
        for (long version : new long[]{0, 1, 3}) {
            assertThrows(IOException.class, () -> UpdateApkVerifier.verifyIdentity(
                    NAME, 1, Set.of(CERT), NAME, version, Set.of(CERT), 2));
        }
    }
    @Test public void rejectsMissingDifferentOrExtraSigningCertificate() {
        assertThrows(IOException.class, () -> UpdateApkVerifier.verifyIdentity(
                NAME, 1, Set.of(), NAME, 2, Set.of(), 2));
        assertThrows(IOException.class, () -> UpdateApkVerifier.verifyIdentity(
                NAME, 1, Set.of(CERT), NAME, 2, Set.of(OTHER), 2));
        assertThrows(IOException.class, () -> UpdateApkVerifier.verifyIdentity(
                NAME, 1, Set.of(CERT), NAME, 2, Set.of(CERT, OTHER), 2));
    }
    @Test public void acceptsOnlyWholeStreamMatchingDeclaredLengthAndHash() throws Exception {
        ByteArrayOutputStream staged = new ByteArrayOutputStream();
        UpdateApkVerifier.copyChecked(new ByteArrayInputStream(DATA), staged, DATA.length, ABC);
        assertArrayEquals(DATA, staged.toByteArray());
    }
    @Test public void rejectsTruncatedOrExcessBytes() {
        assertThrows(IOException.class, () -> UpdateApkVerifier.copyChecked(
                new ByteArrayInputStream(DATA), new ByteArrayOutputStream(), 4, ABC));
        ByteArrayOutputStream staged = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> UpdateApkVerifier.copyChecked(
                new ByteArrayInputStream(DATA), staged, 2, ABC));
        assertTrue(staged.size() <= 2);
    }
    @Test public void rejectsAlteredOrMalformedDigest() {
        for (String hash : new String[]{null, "", "g".repeat(64), OTHER}) {
            assertThrows(IOException.class, () -> UpdateApkVerifier.copyChecked(
                    new ByteArrayInputStream(DATA), new ByteArrayOutputStream(), DATA.length, hash));
        }
    }
    @Test public void rejectsUnboundedOrEmptyDeclarationBeforeWriting() {
        for (long size : new long[]{0, -1, UpdateApkVerifier.MAX_APK_BYTES + 1}) {
            ByteArrayOutputStream staged = new ByteArrayOutputStream();
            assertThrows(IOException.class, () -> UpdateApkVerifier.copyChecked(
                    new ByteArrayInputStream(DATA), staged, size, ABC));
            assertEquals(0, staged.size());
        }
    }
    @Test public void staleCleanupRemovesOnlyOwnedTemporaryApks() throws Exception {
        File stale = staging.newFile("radar-update-1234.apk");
        File unrelated = staging.newFile("unrelated.apk");
        File partial = staging.newFile("radar-update-notapk.txt");
        UpdateApkVerifier.discardStaleApks(staging.getRoot());
        assertFalse(stale.exists());
        assertTrue(unrelated.isFile());
        assertTrue(partial.isFile());
    }
}
