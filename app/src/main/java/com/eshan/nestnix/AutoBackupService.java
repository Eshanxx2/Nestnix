package com.eshan.nestnix;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service (dataSync type) that runs one Auto Backup pass.
 * Public top-level class so Android can instantiate it from the manifest.
 * Started from the foreground app (Backup now / app open) or from
 * BackupJobService; progress + a Cancel action live in the notification.
 */
public class AutoBackupService extends Service {
    public static final String ACTION_CANCEL = "com.eshan.nestnix.BACKUP_CANCEL";
    private static final String CHANNEL_ID = "autobackup";
    private static final int NOTIFICATION_ID = 7103;
    private volatile boolean workerStarted = false;
    private long lastNotifyMs = 0;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            AutoBackup.requestCancel();
            return START_NOT_STICKY;
        }
        createChannel();
        startForegroundWith(notification(0, 0, "Backup শুরু হচ্ছে…"));
        if (!AutoBackup.anyEnabled(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        synchronized (this) {
            if (workerStarted) return START_STICKY;
            workerStarted = true;
        }
        new Thread(() -> {
            try {
                AutoBackup.runBackup(this, (done, total, name) -> {
                    long now = System.currentTimeMillis();
                    if (now - lastNotifyMs < 1000 && done < total) return;
                    lastNotifyMs = now;
                    NotificationManager nm = (NotificationManager)
                            getSystemService(NOTIFICATION_SERVICE);
                    if (nm != null) nm.notify(NOTIFICATION_ID,
                            notification(done, total, name));
                });
            } finally {
                synchronized (AutoBackupService.this) { workerStarted = false; }
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }, "nestnix-autobackup").start();
        // If the system kills us mid-run, restart and resume: dedupe means
        // already-backed-up files are skipped.
        return START_STICKY;
    }

    private void startForegroundWith(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                    "Auto Backup", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private Notification notification(int done, int total, String name) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent cancel = new Intent(this, AutoBackupService.class)
                .setAction(ACTION_CANCEL);
        PendingIntent cancelPi = PendingIntent.getService(this, 1, cancel,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID);
        String text = total > 0
                ? done + "/" + total + (name == null || name.isEmpty() ? "" : " — " + name)
                : (name == null ? "" : name);
        b.setContentTitle("☁️ Nestnix Auto Backup")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this,
                                android.R.drawable.ic_menu_close_clear_cancel),
                        "Pause / Cancel", cancelPi).build());
        if (total > 0) b.setProgress(total, done, false);
        else b.setProgress(0, 0, true);
        return b.build();
    }
}
