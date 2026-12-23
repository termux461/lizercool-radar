package com.lizercool.radar;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Install only a previously verified self-update, following an explicit foreground click.
 * Never shares the APK via URI, registers a public receiver, or requests silent install.
 */
final class UpdateInstaller {
    enum Result {
        AWAITING_CONFIRMATION, INSTALLED, CANCELLED, FAILED, USER_ACTION_UNAVAILABLE
    }

    private static final String ACTION = "com.lizercool.radar.UPDATE_INSTALL_STATUS";
    static final String CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL";
    private static final String APK_NAME = "base.apk";
    private static final long CONFIRMATION_TIMEOUT_MS = 15 * 60 * 1000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "radar-update-install");
        t.setDaemon(true);
        return t;
    });
    /** Only touched on main thread; one user-initiated session at a time. */
    private static Request active;

    private UpdateInstaller() {}

    private static boolean unprivileged(Context context) {
        // Device/profile owners and privileged installers may be able to install without
        // prompting. This client deliberately does not use those capabilities.
        DevicePolicyManager policy = context.getSystemService(DevicePolicyManager.class);
        return policy != null
                && !policy.isDeviceOwnerApp(context.getPackageName())
                && !policy.isProfileOwnerApp(context.getPackageName())
                && context.checkSelfPermission(Manifest.permission.INSTALL_PACKAGES)
                    != PackageManager.PERMISSION_GRANTED;
    }

    static boolean canInstall(Context context) {
        try {
            return unprivileged(context) && context.getPackageManager().canRequestPackageInstalls();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Opens Android's per-app unknown-source setting. No permission is changed here;
     * the caller must ask the user to press Install again after returning. */
    static boolean openPermissionSettings(Activity activity) {
        if (!mainThread() || activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        try {
            if (!unprivileged(activity)) return false;
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", activity.getPackageName(), null));
            Intent systemSettings = restrictToSystem(activity, intent);
            if (systemSettings == null) return false;
            activity.startActivity(systemSettings);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Must be called from the user's Install button on the main thread. The supplied gate
     * must report whether that Activity is resumed, not merely whether its process exists.
     * On true, ownership of apk transfers to this installer; on false the caller still owns
     * (and must close) apk. Permission/settings changes never start an install by themselves.
     * Results are delivered on the main thread; AWAITING_CONFIRMATION is nonterminal.
     */
    static boolean start(Activity activity, UpdateApkVerifier.VerifiedApk apk,
                         BooleanSupplier foreground, Consumer<Result> listener) {
        if (!mainThread() || activity == null || apk == null || foreground == null
                || listener == null || active != null || !canInstall(activity)) return false;
        Request request = new Request(activity, foreground, listener);
        if (!request.canPresent()) return false;
        active = request;
        IO.execute(() -> stage(request, apk));
        return true;
    }

    private static void stage(Request request, UpdateApkVerifier.VerifiedApk apk) {
        int id = -1;
        long version;
        try (UpdateApkVerifier.VerifiedApk verified = apk) {
            PackageInstaller installer = installer(request.app);
            // Only this feature creates sessions. Clear any ours left by an earlier
            // process death or an interrupted installation, not sessions of other apps.
            for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
                if (old.getAppPackageName() == null
                        || request.app.getPackageName().equals(old.getAppPackageName())) {
                    abandon(request.app, old.getSessionId());
                }
            }
            verified.verifyAgain(request.app);
            long size = verified.size();
            String expected = verified.sha256();
            version = verified.versionCode();
            if (size <= 0 || expected == null || !expected.matches("[0-9a-f]{64}")
                    || version <= installedVersion(request.app)) throw new IOException("Invalid update");
            PackageInstaller.SessionParams parameters =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            parameters.setAppPackageName(request.app.getPackageName());
            parameters.setInstallReason(PackageManager.INSTALL_REASON_USER);
            parameters.setSize(size);
            if (Build.VERSION.SDK_INT >= 31) {
                parameters.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            }
            id = installer.createSession(parameters);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                try (InputStream in = new FileInputStream(verified.file());
                     OutputStream out = session.openWrite(APK_NAME, 0, size)) {
                    UpdateApkVerifier.copyChecked(in, out, size, expected);
                    session.fsync(out);
                }
                // Check the actual bytes staged by PackageInstaller, not just the file
                // previously inspected by the verifier. No stream is open when committing.
                try (InputStream in = session.openRead(APK_NAME)) {
                    UpdateApkVerifier.copyChecked(in, null, size, expected);
                }
            }
        } catch (IOException | RuntimeException ex) {
            if (id >= 0) abandon(request.app, id);
            MAIN.post(() -> finish(request, Result.FAILED, false));
            return;
        }
        final int staged = id;
        final long stagedVersion = version;
        MAIN.post(() -> commit(request, staged, stagedVersion));
    }

    private static void commit(Request request, int sessionId, long version) {
        if (active != request) {
            abandon(request.app, sessionId);
            return;
        }
        request.sessionId = sessionId;
        if (!request.canPresent() || !canInstall(request.app)) {
            finish(request, Result.USER_ACTION_UNAVAILABLE, true);
            return;
        }

        try {
            if (version <= installedVersion(request.app)) {
                finish(request, Result.FAILED, true);
                return;
            }
            // Explicit, private receiver; mutable is REQUIRED for commit's status extras
            // at target API >=35 (not an implicit PendingIntent or an exported endpoint).
            Intent callback = new Intent(request.app, UpdateInstallReceiver.class)
                    .setAction(ACTION).setData(request.callbackUri);
            int flags = PendingIntent.FLAG_CANCEL_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            request.pending = PendingIntent.getBroadcast(request.app, sessionId, callback, flags);
            try (PackageInstaller.Session session = installer(request.app).openSession(sessionId)) {
                session.commit(request.pending.getIntentSender());
            }
            request.timeout = () -> finish(request, Result.USER_ACTION_UNAVAILABLE, true);
            MAIN.postDelayed(request.timeout, CONFIRMATION_TIMEOUT_MS);
        } catch (IOException | RuntimeException ex) {
            finish(request, Result.FAILED, true);
        }
    }

    /** Called by our explicit manifest receiver, on Android's main thread. */
    static void receive(Context context, Intent statusIntent) {
        if (statusIntent == null || !ACTION.equals(statusIntent.getAction())) return;
        final int id;
        final int status;
        try {
            id = statusIntent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
            status = statusIntent.getIntExtra(PackageInstaller.EXTRA_STATUS, Integer.MIN_VALUE);
        } catch (RuntimeException ex) {
            return;
        }
        Request request = active;
        if (request == null || id != request.sessionId || !request.callbackUri.equals(statusIntent.getData())) {
            // A killed process cannot display a fresh consent prompt. If a callback for
            // one of our sessions arrives later, do not resume it.
            if (request == null && id >= 0 && status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                abandon(context, id);
            }
            return;
        }
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (request.confirmationShown || !request.canPresent() || !canInstall(request.app)) {
                finish(request, Result.USER_ACTION_UNAVAILABLE, true);
                return;
            }
            try {
                Intent confirmation;
                if (Build.VERSION.SDK_INT >= 33) {
                    confirmation = statusIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
                } else {
                    confirmation = statusIntent.getParcelableExtra(Intent.EXTRA_INTENT);
                }
                // Accept only the Android-supplied targeted confirmation activity. Never
                // launch an unconstrained nested Intent and never issue a URI grant.
                Intent systemConfirmation = checkedConfirmation(request.activity, confirmation, id);
                if (systemConfirmation == null) {
                    finish(request, Result.FAILED, true);
                    return;
                }
                request.confirmationShown = true;
                // Still in the same resumed Activity which supplied the explicit click.
                request.activity.startActivity(systemConfirmation);
                request.notifyResult(Result.AWAITING_CONFIRMATION);
            } catch (RuntimeException ex) {
                finish(request, Result.FAILED, true);
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            // This process normally dies on a successful self-update. Don't infer success
            // from launching confirmation; only this actual platform status counts.
            finish(request, Result.INSTALLED, false);
        } else {
            finish(request, status == PackageInstaller.STATUS_FAILURE_ABORTED
                    ? Result.CANCELLED : Result.FAILED, true);
        }
    }

    /** Keep only the ordinary session confirmation action, targeted to a trusted system
     * component and bound to the exact committed session. No supplied URLs, URI grants,
     * selectors, clip data, or unknown extras are carried into the launched activity.
     */
    static Intent checkedConfirmation(Context context, Intent confirmation, int sessionId) {
        if (confirmation == null || !CONFIRM_INSTALL.equals(confirmation.getAction())
                || sessionId < 0
                || confirmation.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != sessionId
                || (confirmation.getComponent() == null && confirmation.getPackage() == null)
                || confirmation.getData() != null || confirmation.getClipData() != null
                || confirmation.getSelector() != null
                || (confirmation.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)) != 0) return null;
        // Construct exactly the AOSP confirmation arguments instead of forwarding other
        // parcelled extras supplied by a nested Intent.
        Intent clean = new Intent(CONFIRM_INSTALL)
                .setPackage(confirmation.getPackage())
                .setComponent(confirmation.getComponent())
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
        return restrictToSystem(context, clean);
    }

    private static Intent restrictToSystem(Context context, Intent requested) {
        ResolveInfo info = context.getPackageManager().resolveActivity(requested,
                PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY);
        if (info == null || info.activityInfo == null || info.activityInfo.applicationInfo == null
                || !info.activityInfo.exported || !info.activityInfo.enabled
                || (info.activityInfo.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) return null;
        ComponentName target = new ComponentName(info.activityInfo.packageName, info.activityInfo.name);
        if ((requested.getPackage() != null && !requested.getPackage().equals(target.getPackageName()))
                || (requested.getComponent() != null && !requested.getComponent().equals(target))) return null;
        return requested.setComponent(target);
    }

    private static void finish(Request request, Result result, boolean discardSession) {
        if (active != request) return;
        active = null;
        if (request.timeout != null) MAIN.removeCallbacks(request.timeout);
        if (request.pending != null) request.pending.cancel();
        if (discardSession && request.sessionId >= 0) abandon(request.app, request.sessionId);
        request.notifyResult(result);
    }

    private static void abandon(Context context, int id) {
        try {
            PackageInstaller pi = installer(context);
            PackageInstaller.SessionInfo info = pi.getSessionInfo(id);
            if (info != null && context.getPackageName().equals(info.getInstallerPackageName())
                    && (info.getAppPackageName() == null
                        || context.getPackageName().equals(info.getAppPackageName()))) {
                pi.abandonSession(id);
            }
        } catch (RuntimeException ignored) {
            // Already finalized or removed by Android; remaining stale sessions are
            // discarded on a later explicit attempt.
        }
    }

    private static PackageInstaller installer(Context c) { return c.getPackageManager().getPackageInstaller(); }
    private static long installedVersion(Context c) throws IOException {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException ex) {
            throw new IOException("Current app unavailable", ex);
        }
    }

    private static boolean mainThread() { return Looper.myLooper() == Looper.getMainLooper(); }

    private static final class Request {
        final Activity activity;
        final Context app;
        final BooleanSupplier foreground;
        final Consumer<Result> listener;
        final Uri callbackUri = new Uri.Builder().scheme("radar-install")
                .authority("status").appendPath(UUID.randomUUID().toString()).build();
        int sessionId = -1;
        boolean confirmationShown;
        PendingIntent pending;
        Runnable timeout;

        Request(Activity a, BooleanSupplier gate, Consumer<Result> result) {
            activity = a;
            app = a.getApplicationContext();
            foreground = gate;
            listener = result;
        }

        boolean canPresent() {
            try {
                return !activity.isFinishing() && !activity.isDestroyed() && foreground.getAsBoolean();
            } catch (RuntimeException ex) {
                return false;
            }
        }

        void notifyResult(Result result) {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            try { listener.accept(result); } catch (RuntimeException ignored) {
                // A UI callback must never change the security state of a session.
            }
        }
    }
}
