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

/**
 * Servicio en primer plano que genera el GIF. El timelapse tarda varios minutos y, en segundo
 * plano, Android corta o retrasa las tareas normales; con un aviso visible no lo hace.
 */
public class GenService extends Service {
    private static final int ID = 7;
    private static volatile boolean busy;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("gen", "Generando el GIF", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "gen")
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle("Tráfico cerca")
                .setContentText("Generando el GIF de tráfico (timelapse en curso)…")
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, n);
        } catch (Exception e) {
            AppLog.add(this, "No se pudo poner en primer plano: " + e.getClass().getSimpleName() + "; se usa una tarea");
            Sched.runAsJob(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (busy) {
            AppLog.add(this, "Ya se está generando; se ignora la orden repetida");
            return START_NOT_STICKY;
        }
        busy = true;
        new Thread(() -> {
            PowerManager.WakeLock wl = getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "trafico:gen");
            wl.acquire(70 * 60_000L); // hasta 10 tomas x 4-6 min
            try {
                Gen.run(this);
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
