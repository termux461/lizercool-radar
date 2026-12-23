package com.lizercool.radar;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** No install request is actually committed; only the local callback/safety checks. */
@RunWith(AndroidJUnit4.class)
public final class UpdateInstallerDeviceTest {
    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Test public void receiverIsPrivateAndNoPrivilegedInstallPermission() throws Exception {
        Context c = context();
        PackageManager pm = c.getPackageManager();
        assertFalse(pm.getReceiverInfo(
                new android.content.ComponentName(c, UpdateInstallReceiver.class), 0).exported);
        assertEquals(PackageManager.PERMISSION_DENIED,
                pm.checkPermission("android.permission.INSTALL_PACKAGES", c.getPackageName()));
        assertEquals(PackageManager.PERMISSION_DENIED,
                pm.checkPermission("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION", c.getPackageName()));
    }

    @Test public void refusesImplicitMismatchedAndUriGrantConfirmations() {
        Context c = context();
        Intent i = new Intent(UpdateInstaller.CONFIRM_INSTALL)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, 42);
        assertNull(UpdateInstaller.checkedConfirmation(c, i, 42));
        i.setPackage("android");
        assertNull(UpdateInstaller.checkedConfirmation(c, i, 41));
        assertNull(UpdateInstaller.checkedConfirmation(c,
                new Intent(i).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), 42));
        assertNull(UpdateInstaller.checkedConfirmation(c,
                new Intent(i).setData(Uri.parse("content://example.invalid/apk")), 42));
        assertNull(UpdateInstaller.checkedConfirmation(c,
                new Intent(i).setAction("android.intent.action.VIEW"), 42));
    }

    @Test public void explicitNonSystemTargetIsRejected() {
        Context c = context();
        Intent i = new Intent(UpdateInstaller.CONFIRM_INSTALL)
                .setClass(c, MainActivity.class)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, 42);
        assertNull(UpdateInstaller.checkedConfirmation(c, i, 42));
    }
}
