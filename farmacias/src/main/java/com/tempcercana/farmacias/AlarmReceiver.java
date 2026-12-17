package com.tempcercana.farmacias;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarma de hora programada, arranque del móvil u orden externa (MacroDroid: com.tempcercana.farmacias.GENERAR). */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        AppLog.add(c, "Recibido: " + (a == null ? "?" : a.replace("com.tempcercana.farmacias.", "").replace("android.intent.action.", "")));
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)) Sched.runNow(c);
        Sched.schedule(c);
    }
}
