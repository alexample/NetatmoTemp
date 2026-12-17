package com.tempcercana.sismo;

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

/** Comprobación: si hay un terremoto nuevo en España de la magnitud mínima o más, genera el GIF. */
final class Check {
    private Check() {}

    static final String GIF = "terremoto.gif", TXT = "terremoto.txt";
    private static final Object LOCK = new Object();

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("sismo", Context.MODE_PRIVATE);
    }

    /** force: genera el GIF del último terremoto aunque ya se hubiera avisado (botón de prueba). */
    static String run(Context c, boolean force) throws Exception {
        Backup.maybeExport(c); // copia de seguridad cada 6 h
        synchronized (LOCK) {
            SharedPreferences p = prefs(c);
            double minMag = p.getFloat("min_mag", 2.5f);
            List<Quakes.Quake> ign = Quakes.ign();
            List<Quakes.Quake> spain = new ArrayList<>();
            for (Quakes.Quake q : ign) if (Quakes.inSpain(q) && q.mag >= minMag - 1e-6) spain.add(q);
            JSONObject seen = new JSONObject(p.getString("seen", "{}"));
            long now = System.currentTimeMillis();
            for (Iterator<String> it = seen.keys(); it.hasNext(); ) if (now - seen.optLong(it.next(), 0) > 15 * 86400_000L) it.remove();
            boolean baseline = !p.getBoolean("seen_init", false);
            List<Quakes.Quake> fresh = new ArrayList<>();
            for (Quakes.Quake q : spain) if (!seen.has(q.id)) { fresh.add(q); seen.put(q.id, now); }
            // Terremotos fuertes en cualquier parte del mundo (USGS), 5,5 o más por defecto.
            double worldMin = p.getFloat("world_min", 5.5f);
            List<Quakes.Quake> world = new ArrayList<>();
            try {
                for (Quakes.Quake q : Quakes.usgs(worldMin)) {
                    if (Quakes.inSpain(q)) continue; // los de España ya llegan por el IGN
                    world.add(q);
                    if (!seen.has(q.id)) { fresh.add(q); seen.put(q.id, now); }
                }
            } catch (Exception e) {
                AppLog.add(c, "USGS (mundo): " + e.getMessage());
            }
            p.edit().putString("seen", seen.toString()).putBoolean("seen_init", true).putLong("check_last", now).apply();
            if (force && fresh.isEmpty() && !spain.isEmpty()) fresh.add(spain.get(0));
            if (force && fresh.isEmpty() && !world.isEmpty()) fresh.add(world.get(0));
            if (baseline && !force) {
                String m = "Vigilancia iniciada: " + spain.size() + " terremotos recientes en España y " + world.size()
                        + " en el mundo de " + worldMin + " o más (a partir de ahora solo avisa de los nuevos)";
                AppLog.add(c, m);
                return m;
            }
            if (fresh.isEmpty()) {
                String m = String.format(Locale.getDefault(), "Sin terremotos nuevos de magnitud %.1f o más (%d en el canal del IGN)", minMag, ign.size());
                AppLog.add(c, m);
                return m;
            }
            // El más fuerte de los nuevos.
            Quakes.Quake q = fresh.get(0);
            for (Quakes.Quake f : fresh) if (f.mag > q.mag) q = f;
            AppLog.add(c, String.format(Locale.getDefault(), "¡Terremoto nuevo%s! M %.1f %s", q.world ? " (mundo)" : "", q.mag,
                    q.world ? q.place : q.place + " · " + q.ignTime));
            List<Quakes.Quake> hist = new ArrayList<>();
            if (!q.world) {
                try {
                    hist = Quakes.emsc(1.5, 30, 2000);
                    Quakes.enrich(q, hist);
                } catch (Exception e) {
                    AppLog.add(c, "EMSC (profundidad e historial): " + e.getMessage());
                }
            }
            // Páginas: mapa cercano, mapa de España (o del mundo) y gráfica.
            List<Bitmap> pages = new ArrayList<>();
            pages.add(QuakeGif.page(Quakes.map(q.lat, q.lon, q.world ? 6 : 8, QuakeGif.W, QuakeGif.MAP_H), q, "📍 Epicentro", true));
            if (q.world) {
                pages.add(QuakeGif.page(Quakes.map(Math.max(-55, Math.min(65, q.lat)), q.lon, 2, QuakeGif.W, QuakeGif.MAP_H), q, "🗺️ Mundo", false));
            } else {
                Quakes.MapImg spainMap = Quakes.canarias(q)
                        ? Quakes.mapBox(27.4, 29.5, -18.3, -13.3, QuakeGif.W, QuakeGif.MAP_H)
                        : Quakes.mapBox(35.8, 43.9, -9.6, 4.4, QuakeGif.W, QuakeGif.MAP_H);
                pages.add(QuakeGif.page(spainMap, q, Quakes.canarias(q) ? "🗺️ Canarias" : "🗺️ España", false));
            }
            List<Quakes.Quake> zone = new ArrayList<>();
            for (Quakes.Quake e : hist) {
                String r = e.place.toUpperCase(Locale.ROOT);
                if (r.contains("ALGERIA") || r.contains("MOROCCO") || r.contains("PORTUGAL") || r.contains("FRANCE")) continue;
                zone.add(e);
            }
            // Forma de onda real de la estación sísmica abierta más cercana (si la hay).
            if (p.getBoolean("wave", true)) {
                try {
                    pages.add(Wave.page(Wave.fetch(c, q), q));
                } catch (Exception e) {
                    AppLog.add(c, "Forma de onda no disponible: " + e.getMessage());
                }
            }
            if (!zone.isEmpty()) pages.add(QuakeGif.chart(zone, q, 30));
            byte[] gif = GifWriter.encodeFlat(pages, 500);
            try (java.io.FileOutputStream os = new java.io.FileOutputStream(new java.io.File(c.getFilesDir(), "ultimo.gif"))) {
                os.write(gif);
            } catch (Exception ignored) {}
            GifWriter.save(c, gif, GIF);
            GifWriter.saveDownload(c, gif, GIF, "image/gif");
            String txt = QuakeGif.tweet(q);
            GifWriter.saveDownload(c, txt.getBytes("UTF-8"), TXT, "text/plain");
            final Context app = c.getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    app.getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Terremoto", txt));
                    AppLog.add(app, "Texto copiado al portapapeles");
                } catch (Exception ignored) {}
            });
            p.edit().putString("last_text", txt).putLong("last_ok", now).apply();
            notify(c, q);
            String m = "GIF y texto guardados en Descargas/NetatmoTemp/" + GIF;
            AppLog.add(c, m);
            return m;
        }
    }

    private static void notify(Context c, Quakes.Quake q) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("quake", "Terremotos nuevos", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent pi = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            nm.notify(100, new Notification.Builder(c, "quake")
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(String.format(Locale.getDefault(), "Terremoto M %.1f", q.mag))
                    .setContentText(QuakeGif.place(q) + " · " + QuakeGif.when(q))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build());
        } catch (Exception ignored) {}
    }
}
