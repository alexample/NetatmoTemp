package com.tempcercana.cercanias;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Comprobación de la línea: si hay un aviso nuevo de Renfe o trenes con retraso, genera el GIF y el
 * texto. Los retrasos no se vuelven a publicar en una hora salvo que empeoren 5 min o más.
 */
final class Check {
    private Check() {}

    static final String GIF = "cercanias.gif", TXT = "cercanias.txt";
    static final String DEFAULT_STATIONS = "Alcorcón, Las Retamas";
    private static final Object LOCK = new Object();

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("cercanias", Context.MODE_PRIVATE);
    }

    static String run(Context c, boolean force) throws Exception {
        synchronized (LOCK) {
            SharedPreferences p = prefs(c);
            String line = p.getString("line", "C5").trim().toUpperCase(Locale.ROOT).replace("-", "");
            String nucleus = p.getString("nucleus", "10").trim();
            int minDelay = Math.max(1, p.getInt("min_delay", 5));
            List<Renfe.Alert> alerts = Renfe.alerts(nucleus, line);
            List<Renfe.Train> trains = Renfe.trains(nucleus, line);
            // Paso por las estaciones vigiladas (con el horario oficial); si no se puede, toda la línea.
            String targets = p.getString("stations", DEFAULT_STATIONS);
            List<Stations.Arrival> arr = null;
            try {
                arr = Stations.upcoming(Stations.load(c, nucleus, line, targets), trains, 60);
            } catch (Exception e) {
                AppLog.add(c, "Horario de estaciones no disponible (" + e.getMessage() + "): se vigila toda la línea");
            }
            int late = 0, canceled = 0, maxMin = 0;
            if (arr != null) {
                for (Stations.Arrival a : arr) {
                    if (a.canceled) canceled++;
                    else if (a.delayMin >= minDelay) late++;
                    maxMin = Math.max(maxMin, a.delayMin);
                }
            } else {
                for (Renfe.Train t : trains) {
                    if (t.canceled) canceled++;
                    else if (t.delaySec >= minDelay * 60) late++;
                    maxMin = Math.max(maxMin, t.delaySec / 60);
                }
            }
            long now = System.currentTimeMillis();
            AppLog.add(c, String.format(Locale.getDefault(), "%s: %d avisos, %d trenes en la línea%s; %d con retraso ≥ %d min, %d cancelados, máx. %d min",
                    line, alerts.size(), trains.size(), arr == null ? "" : ", " + arr.size() + " pasan por " + targets + " en la próxima hora",
                    late, minDelay, canceled, maxMin));
            // Avisos nuevos.
            JSONObject seen = new JSONObject(p.getString("seen", "{}"));
            for (Iterator<String> it = seen.keys(); it.hasNext(); ) if (now - seen.optLong(it.next(), 0) > 7 * 86400_000L) it.remove();
            boolean baseline = !p.getBoolean("seen_init", false);
            int fresh = 0;
            for (Renfe.Alert a : alerts) {
                if (!seen.has(a.id)) fresh++;
                seen.put(a.id, now);
            }
            p.edit().putString("seen", seen.toString()).putBoolean("seen_init", true).putLong("check_last", now).apply();
            if (baseline) fresh = 0;
            // Retrasos: publicar si los hay y no se publicaron en la última hora (o han empeorado).
            boolean delayNews = false;
            if (late + canceled > 0) {
                long lastPub = p.getLong("delay_pub", 0);
                int lastMax = p.getInt("delay_max", 0);
                delayNews = now - lastPub > 60 * 60_000L || maxMin >= lastMax + 5;
            } else if (p.getLong("delay_pub", 0) > 0) {
                p.edit().putLong("delay_pub", 0).putInt("delay_max", 0).apply(); // vuelta a la normalidad
            }
            if (!force && fresh == 0 && !delayNews) {
                String m = baseline ? "Vigilancia iniciada (los avisos actuales quedan como vistos)" : "Nada nuevo que publicar";
                AppLog.add(c, m);
                return m;
            }
            if (delayNews) p.edit().putLong("delay_pub", now).putInt("delay_max", maxMin).apply();
            List<Bitmap> pages = new ArrayList<>();
            pages.add(arr != null ? CardGif.stationsCard(line, targets, alerts, arr, minDelay) : CardGif.card(line, alerts, trains, minDelay));
            // X no acepta bien un GIF de un solo fotograma: se repite la tarjeta (sigue viéndose fija).
            if (pages.size() == 1) pages.add(pages.get(0));
            byte[] gif = GifWriter.encodeFlat(pages, 500);
            try (java.io.FileOutputStream os = new java.io.FileOutputStream(new java.io.File(c.getFilesDir(), "ultimo.gif"))) {
                os.write(gif);
            } catch (Exception ignored) {}
            GifWriter.save(c, gif, GIF);
            GifWriter.saveDownload(c, gif, GIF, "image/gif");
            String txt = arr != null ? CardGif.stationsTweet(line, targets, alerts, arr, minDelay) : CardGif.tweet(line, alerts, trains, minDelay);
            GifWriter.saveDownload(c, txt.getBytes("UTF-8"), TXT, "text/plain");
            final Context app = c.getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    app.getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Cercanías", txt));
                    AppLog.add(app, "Texto copiado al portapapeles");
                } catch (Exception ignored) {}
            });
            p.edit().putString("last_text", txt).putLong("last_ok", now).apply();
            if (!force) notify(c, fresh > 0 ? "Aviso de Renfe en la " + line : "Retrasos en la " + line,
                    fresh > 0 ? alerts.get(0).full() : late + " trenes con retraso por " + targets + " (máx. " + maxMin + " min)");
            String m = (fresh > 0 ? fresh + " aviso(s) nuevo(s); " : "") + (delayNews ? "retrasos; " : "")
                    + "GIF y texto guardados en Descargas/NetatmoTemp/" + GIF;
            AppLog.add(c, m);
            return m;
        }
    }

    private static void notify(Context c, String title, String text) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("aviso", "Incidencias de la línea", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent pi = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            nm.notify(100, new Notification.Builder(c, "aviso")
                    .setSmallIcon(android.R.drawable.ic_menu_directions)
                    .setContentTitle(title).setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi).setAutoCancel(true).build());
        } catch (Exception ignored) {}
    }
}
