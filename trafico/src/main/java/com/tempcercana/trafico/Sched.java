package com.tempcercana.trafico;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.text.DateFormat;
import java.util.Calendar;
import java.util.Date;

/** Horas programadas: alarma exacta → receptor → tarea (con red) que genera el GIF. */
final class Sched {
    private Sched() {}

    static final String ACTION_ALARM = "com.tempcercana.trafico.ALARMA";
    static final String ACTION_WATCH = "com.tempcercana.trafico.VIGILAR";

    private static PendingIntent watchIntent(Context c) {
        return PendingIntent.getBroadcast(c, 2, new Intent(c, AlarmReceiver.class).setAction(ACTION_WATCH),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Siguiente comprobación de incidencias (cada N minutos, 30 por defecto). */
    static void scheduleWatch(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        am.cancel(watchIntent(c));
        SharedPreferences p = Gen.prefs(c);
        if (!p.getBoolean("watch", true)) { AppLog.add(c, "Vigilancia de incidencias: desactivada"); return; }
        long at = System.currentTimeMillis() + Math.max(10, p.getInt("watch_min", 30)) * 60_000L;
        try {
            boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, watchIntent(c));
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, watchIntent(c));
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, watchIntent(c));
        }
        p.edit().putString("watch_next", DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(at))).apply();
    }

    static void watchNow(Context c) {
        try {
            c.startForegroundService(new Intent(c, WatchService.class));
        } catch (Exception e) {
            AppLog.add(c, "Vigilancia no permitida ahora (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static PendingIntent alarmIntent(Context c) {
        return PendingIntent.getBroadcast(c, 1, new Intent(c, AlarmReceiver.class).setAction(ACTION_ALARM),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void schedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        am.cancel(alarmIntent(c));
        SharedPreferences p = Gen.prefs(c);
        if (!p.getBoolean("enabled", true)) { p.edit().remove("next").apply(); AppLog.add(c, "Horas programadas: desactivadas"); return; }
        long now = System.currentTimeMillis(), next = Long.MAX_VALUE;
        for (String part : p.getString("times", Gen.DEFAULT_TIMES).split("[,;\\s]+")) {
            String[] hm = part.trim().split("[:.h]");
            try {
                int h = Integer.parseInt(hm[0].trim()), m = hm.length > 1 && !hm[1].isEmpty() ? Integer.parseInt(hm[1].trim()) : 0;
                if (h < 0 || h > 23 || m < 0 || m > 59) continue;
                Calendar cal = Calendar.getInstance();
                cal.set(Calendar.HOUR_OF_DAY, h);
                cal.set(Calendar.MINUTE, m);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);
                if (cal.getTimeInMillis() <= now + 30_000) cal.add(Calendar.DAY_OF_MONTH, 1);
                next = Math.min(next, cal.getTimeInMillis());
            } catch (Exception ignored) {}
        }
        if (next == Long.MAX_VALUE) { p.edit().remove("next").apply(); AppLog.add(c, "Horas programadas: ninguna hora válida"); return; }
        String txt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(next));
        p.edit().putString("next", txt).apply();
        try {
            boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarmIntent(c));
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarmIntent(c));
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarmIntent(c));
        }
        AppLog.add(c, "Horas programadas: próxima " + txt);
    }

    /** Lanza la generación: servicio en primer plano (fiable) y, si Android no lo deja, una tarea. */
    static void runNow(Context c) {
        try {
            c.startForegroundService(new Intent(c, GenService.class));
        } catch (Exception e) {
            AppLog.add(c, "Servicio no permitido ahora (" + e.getClass().getSimpleName() + "); se usa una tarea");
            runAsJob(c);
        }
    }

    /** Generación en una tarea del sistema (espera a que haya red; Android puede retrasarla). */
    static void runAsJob(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        JobInfo job = new JobInfo.Builder(42, new ComponentName(c, GenJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setOverrideDeadline(60_000)
                .build();
        js.schedule(job);
    }
}
