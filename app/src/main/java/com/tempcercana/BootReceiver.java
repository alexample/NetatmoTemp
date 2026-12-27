package com.tempcercana;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Vuelve a poner la notificación tras reiniciar el móvil o actualizar la app. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        if (!c.getSharedPreferences(NetatmoClient.PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)) return;
        try {
            c.startForegroundService(new Intent(c, TempService.class));
        } catch (Exception e) {
            // Android no permitió el arranque en segundo plano: aviso para reanudarlo con un toque.
            AppLog.add(c, "Arranque al encender: Android no dejó iniciar el servicio (" + e.getClass().getSimpleName() + ")");
            try {
                android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
                nm.createNotificationChannel(new android.app.NotificationChannel("boot", "Arranque",
                        android.app.NotificationManager.IMPORTANCE_DEFAULT));
                nm.notify(4701, new android.app.Notification.Builder(c, "boot")
                        .setSmallIcon(android.R.drawable.stat_notify_sync)
                        .setContentTitle("NetatmoTemp no se ha podido iniciar solo")
                        .setContentText("Toca para reanudarlo")
                        .setAutoCancel(true)
                        .setContentIntent(android.app.PendingIntent.getActivity(c, 4701, new Intent(c, MainActivity.class),
                                android.app.PendingIntent.FLAG_IMMUTABLE))
                        .build());
            } catch (Exception ignored) {}
        }
    }
}
