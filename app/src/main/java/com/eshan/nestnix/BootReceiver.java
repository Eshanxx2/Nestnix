package com.eshan.nestnix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-arms Auto Backup after reboot / app update. The periodic job is
 * persisted, but re-scheduling here also picks up the current Wi-Fi-only
 * setting and queues a one-off run for when the network rule allows.
 * Public top-level class so Android can instantiate it from the manifest.
 * (No foreground service is started from boot: newer Android versions
 * restrict dataSync FGS starts from BOOT_COMPLETED; the network-constrained
 * job is the reliable path.)
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!AutoBackup.anyEnabled(context)) return;
        AutoBackup.schedulePeriodic(context);
        AutoBackup.scheduleOneOff(context);
    }
}
