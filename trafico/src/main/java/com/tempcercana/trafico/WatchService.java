package com.tempcercana.trafico;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Comprobación rápida de incidencias nuevas (cada media hora), en primer plano unos segundos. */
public class WatchService extends Service {
    private static final int ID = 8;
    private static volatile boolean busy;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("watch", "Vigilancia de incidencias", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "watch")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Tráfico cerca")
                .setContentText("Comprobando incidencias nuevas…")
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, n);
        } catch (Exception e) {
            AppLog.add(this, "Vigilancia: no se pudo poner en primer plano (" + e.getClass().getSimpleName() + ")");
        }
        if (busy) return START_NOT_STICKY;
        busy = true;
        new Thread(() -> {
            PowerManager.WakeLock wl = getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "trafico:watch");
            wl.acquire(5 * 60_000L);
            try {
                Inc.check(this);
            } catch (Throwable e) {
                AppLog.add(this, "Vigilancia: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                if (wl.isHeld()) wl.release();
                busy = false;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }).start();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
