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
        } catch (Exception ignored) {
            // Android no permitió el arranque; se reanudará al abrir la app.
        }
    }
}
