package com.eshan.nestnix;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Minimal foreground service that keeps transfers alive with a quiet
 *  notification while uploads/offline downloads run. */
public class TransferService extends Service {
    private static final String CH = "nestnix_transfers";
    public static void start(Context c, String text) {
        Intent i = new Intent(c, TransferService.class);
        i.putExtra("text", text);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }
    public static void stop(Context c) {
        try { c.stopService(new Intent(c, TransferService.class)); }
        catch (Exception ignored) {}
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null
                && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH,
                    "Nestnix transfers", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        String text = intent != null ? intent.getStringExtra("text") : null;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        Notification n = b.setContentTitle("Nestnix")
                .setContentText(text == null ? "Transfer চলছে…" : text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true).build();
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(7105, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(7105, n);
        } catch (Exception e) { stopSelf(); }
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent i) { return null; }
}
