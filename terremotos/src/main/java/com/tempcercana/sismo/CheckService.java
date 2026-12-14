package com.tempcercana.sismo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Comprobación en primer plano unos segundos (para que Android no la corte en segundo plano). */
public class CheckService extends Service {
    static final String EXTRA_FORCE = "force";
    private static volatile boolean busy;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("check", "Comprobación", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "check")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Terremotos España")
                .setContentText("Comprobando terremotos nuevos…")
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(9, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(9, n);
        } catch (Exception e) {
            AppLog.add(this, "No se pudo poner en primer plano (" + e.getClass().getSimpleName() + ")");
        }
        if (busy) return START_NOT_STICKY;
        busy = true;
        boolean force = intent != null && intent.getBooleanExtra(EXTRA_FORCE, false);
        new Thread(() -> {
            PowerManager.WakeLock wl = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sismo:check");
            wl.acquire(5 * 60_000L);
            try {
                Check.run(this, force);
            } catch (Throwable e) {
                AppLog.add(this, "ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage());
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
