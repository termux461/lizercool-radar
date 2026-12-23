package com.lizercool.radar;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Stages one full APK, never from shared storage, and verifies its identity.
 * The caller must close the returned handle and still let Android verify and
 * authorize installation. Only exact-current certificate sets are accepted. */
final class UpdateApkVerifier {
    static final long MAX_APK_BYTES = 64L * 1024 * 1024;
    private static final String DIR = "radar-updates";
    // Application is single-process. Keep at most one live staging handle.
    private static VerifiedApk active;
    private UpdateApkVerifier() {}

    /**
     * Caller owns the input stream. No path, file name, or package identity is
     * taken from the server. In particular no caller may provide an APK path.
     */
    static synchronized VerifiedApk stage(Context context, InputStream source, long expectedSize,
                             String expectedSha256, long expectedVersionCode) throws IOException {
        checkDeclaration(expectedSize, expectedSha256);
        if (expectedVersionCode < 1) throw new IOException("Invalid update version");
        if (active != null) throw new IOException("Another staged update is still in use");
        PackageInfo installed = installedInfo(context);
        if (expectedVersionCode <= installed.getLongVersionCode()) {
            throw new IOException("Update is not newer");
        }
        File root = new File(context.getNoBackupFilesDir(), DIR);
        Files.createDirectories(root.toPath());
        if (!root.isDirectory() || Files.isSymbolicLink(root.toPath())) {
            throw new IOException("Unsafe update storage");
        }
        // A process crash may leave one stale private file. Remove it before
        // staging the next update; never touch unrelated application files.
        discardStaleApks(root);
        File apk = Files.createTempFile(root.toPath(), "radar-update-", ".apk").toFile();
        try {
            try (FileOutputStream into = new FileOutputStream(apk)) {
                copyChecked(source, into, expectedSize, expectedSha256);
                into.getFD().sync();
            }
            VerifiedApk result = new VerifiedApk(apk, expectedSize,
                    expectedSha256.toLowerCase(Locale.ROOT), expectedVersionCode);
            result.verifyAgain(context);
            active = result;
            return result;
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(apk.toPath());
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    static void discardStaleApks(File root) throws IOException {
        File[] entries = root.listFiles();
        if (entries == null) throw new IOException("Cannot access update storage");
        for (File entry : entries) {
            if (entry.getName().startsWith("radar-update-") && entry.getName().endsWith(".apk")) {
                Files.deleteIfExists(entry.toPath());
            }
        }
    }
    private static synchronized void release(VerifiedApk handle) {
        if (active == handle) active = null;
    }

    /** A handle to an app-private APK, not a guarantee that Android will install it. */
    static final class VerifiedApk implements AutoCloseable {
        private final File apk;
        private final long size, version;
        private final String hash;
        private boolean closed;
        private VerifiedApk(File apk, long size, String hash, long version) {
            this.apk = apk;
            this.size = size;
            this.hash = hash;
            this.version = version;
        }
        File file() { return apk; }
        long size() { return size; }
        String sha256() { return hash; }
        long versionCode() { return version; }
        synchronized void verifyAgain(Context context) throws IOException {
            if (closed || Files.isSymbolicLink(apk.toPath()) || !apk.isFile()
                    || apk.length() != size
                    || !apk.getCanonicalFile().getParentFile().equals(
                            new File(context.getNoBackupFilesDir(), DIR).getCanonicalFile())) {
                throw new IOException("Verified APK is missing or changed");
            }
            try (FileInputStream in = new FileInputStream(apk)) {
                copyChecked(in, null, size, hash);
            }
            PackageInfo installed = installedInfo(context);
            PackageInfo candidate;
            try {
                candidate = context.getPackageManager().getPackageArchiveInfo(
                        apk.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
            } catch (RuntimeException ex) {
                throw new IOException("APK parsing failed", ex);
            }
            if (candidate == null || candidate.applicationInfo == null
                    || (candidate.splitNames != null && candidate.splitNames.length != 0)
                    || (candidate.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                throw new IOException("Expected a non-debuggable, standalone APK");
            }
            verifyIdentity(installed.packageName, installed.getLongVersionCode(),
                    signers(installed), candidate.packageName, candidate.getLongVersionCode(),
                    signers(candidate), version);
        }
        @Override public synchronized void close() throws IOException {
            if (!closed) {
                try {
                    Files.deleteIfExists(apk.toPath());
                } finally {
                    closed = true;
                    release(this);
                }
            }
        }
    }

    private static PackageInfo installedInfo(Context context) throws IOException {
        final PackageInfo info;
        try {
            info = context.getPackageManager().getPackageInfo(
                    context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException | RuntimeException ex) {
            throw new IOException("Cannot establish installed application identity", ex);
        }
        if (info == null || !context.getPackageName().equals(info.packageName)) {
            throw new IOException("Cannot establish installed package");
        }
        return info;
    }

    private static Set<String> signers(PackageInfo info) throws IOException {
        Signature[] certs = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        if (certs == null || certs.length == 0 || certs.length > 16) {
            throw new IOException("APK signing identity is missing");
        }
        Set<String> hashes = new HashSet<>();
        for (Signature cert : certs) {
            if (cert == null || !hashes.add(hex(sha256().digest(cert.toByteArray())))) {
                throw new IOException("Invalid signing certificate set");
            }
        }
        return hashes;
    }

    static void verifyIdentity(String currentPackage, long currentVersion, Set<String> currentSigners,
                               String incomingPackage, long incomingVersion, Set<String> incomingSigners,
                               long advertisedVersion) throws IOException {
        if (currentPackage == null || currentPackage.isEmpty() || !currentPackage.equals(incomingPackage)
                || currentVersion < 1 || incomingVersion <= currentVersion || incomingVersion != advertisedVersion
                || currentSigners == null || currentSigners.isEmpty()
                || !currentSigners.equals(incomingSigners)) {
            throw new IOException("APK package, version or signing certificate mismatch");
        }
    }

    /** Copy exactly the declared bytes and check SHA-256 before accepting the stream.
     * Optional null destination verifies only. Neither stream is closed here. */
    static void copyChecked(InputStream source, OutputStream destination, long expectedSize,
                            String expectedSha256) throws IOException {
        byte[] expectedHash = checkDeclaration(expectedSize, expectedSha256);
        MessageDigest digest = sha256();
        byte[] buffer = new byte[64 * 1024];
        long size = 0;
        for (int read; (read = source.read(buffer)) != -1;) {
            if (read <= 0 || read > expectedSize - size || read > buffer.length) {
                throw new IOException("APK length exceeded or stream terminated incorrectly");
            }
            size += read;
            digest.update(buffer, 0, read);
            if (destination != null) destination.write(buffer, 0, read);
        }
        if (size != expectedSize || !MessageDigest.isEqual(expectedHash, digest.digest())) {
            throw new IOException("APK size or SHA-256 mismatch");
        }
    }

    private static byte[] checkDeclaration(long size, String hash) throws IOException {
        if (size <= 0 || size > MAX_APK_BYTES || hash == null
                || hash.length() != 64 || !hash.matches("[0-9a-fA-F]{64}")) {
            throw new IOException("Invalid APK size or SHA-256");
        }
        byte[] expected = new byte[32];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) Integer.parseInt(hash.substring(i * 2, i * 2 + 2), 16);
        }
        return expected;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Missing SHA-256 support", impossible);
        }
    }
    private static String hex(byte[] digest) {
        final char[] alphabet = "0123456789abcdef".toCharArray();
        char[] out = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            out[i * 2] = alphabet[(digest[i] >>> 4) & 15];
            out[i * 2 + 1] = alphabet[digest[i] & 15];
        }
        return new String(out);
    }
}
