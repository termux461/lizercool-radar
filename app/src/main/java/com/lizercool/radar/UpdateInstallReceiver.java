package com.lizercool.radar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Explicit PackageInstaller status callback. Not exported and no intent filters. */
public final class UpdateInstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        UpdateInstaller.receive(context, intent);
    }
}
