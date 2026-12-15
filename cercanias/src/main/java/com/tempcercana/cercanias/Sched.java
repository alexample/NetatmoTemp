package com.tempcercana.cercanias;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.text.DateFormat;
import java.util.Date;

/** Comprobación periódica (cada N minutos, 10 por defecto) con alarmas exactas encadenadas. */
final class Sched {
    private Sched() {}

    static final String ACTION = "com.tempcercana.cercanias.ALARMA";

    private static PendingIntent pi(Context c) {
        return PendingIntent.getBroadcast(c, 1, new Intent(c, AlarmReceiver.class).setAction(ACTION),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void schedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        am.cancel(pi(c));
        SharedPreferences p = Check.prefs(c);
        if (!p.getBoolean("enabled", true)) { p.edit().remove("next").apply(); return; }
        long at = System.currentTimeMillis() + Math.max(5, p.getInt("every_min", 5)) * 60_000L;
        try {
            boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c));
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c));
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c));
        }
        p.edit().putString("next", DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(at))).apply();
    }

    static void checkNow(Context c, boolean force) {
        try {
            c.startForegroundService(new Intent(c, CheckService.class).putExtra(CheckService.EXTRA_FORCE, force));
        } catch (Exception e) {
            AppLog.add(c, "Comprobación no permitida ahora (" + e.getClass().getSimpleName() + ")");
        }
    }
}
