package com.tempcercana.trafico;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarma de hora programada, arranque del móvil u orden externa (MacroDroid: com.tempcercana.trafico.GENERAR). */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (!Sched.ACTION_WATCH.equals(a)) AppLog.add(c, "Recibido: " + (a == null ? "?" : a.replace("com.tempcercana.trafico.", "").replace("android.intent.action.", "")));
        if (Sched.ACTION_WATCH.equals(a)) {
            Sched.watchNow(c);
            Sched.scheduleWatch(c);
            return;
        }
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)) Sched.runNow(c);
        else Sched.scheduleWatch(c);
        Sched.schedule(c);
    }
}
