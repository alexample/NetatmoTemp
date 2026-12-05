package com.tempcercana;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Cierra las notificaciones de otras apps que llevan más de X horas.
 * Solo toca las que el usuario podría quitar deslizando (no las fijas) y nunca las de esta app.
 */
public class CleanerService extends NotificationListenerService {

    private static final long CHECK_EVERY_MS = 10 * 60_000L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean connected = false;

    private final Runnable sweep = new Runnable() {
        @Override public void run() {
            clean();
            handler.postDelayed(this, CHECK_EVERY_MS);
        }
    };

    @Override
    public void onListenerConnected() {
        connected = true;
        handler.removeCallbacks(sweep);
        handler.post(sweep);
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        handler.removeCallbacks(sweep);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        // Aprovechar cada notificación nueva para hacer limpieza (barato y sin esperar al temporizador).
        clean();
    }

    private void clean() {
        if (!connected) return;
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (!p.getBoolean("clean_enabled", false)) return;
        long maxAge = Math.max(1, p.getInt("clean_hours", 2)) * 3_600_000L;
        long now = System.currentTimeMillis();
        StatusBarNotification[] active;
        try {
            active = getActiveNotifications();
        } catch (Exception e) {
            return;
        }
        if (active == null) return;
        for (StatusBarNotification sbn : active) {
            if (getPackageName().equals(sbn.getPackageName())) continue;
            if (!sbn.isClearable()) continue;
            if (now - sbn.getPostTime() < maxAge) continue;
            try { cancelNotification(sbn.getKey()); } catch (Exception ignored) {}
        }
    }
}
