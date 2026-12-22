package com.tempcercana.trafico;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Genera el GIF de tráfico: cámaras en timelapse y mapa arriba; tiempos de viaje e incidencias abajo. */
final class Gen {
    private Gen() {}

    static final String DEFAULT_REF = "Calle José Saramago, Alcorcón";
    static final String DEFAULT_TAG = "#Ensanchesur";
    static final String DEFAULT_TIMES = "07:30, 08:30, 14:30, 18:30";
    static final String DEFAULT_CAMS = "https://etraffic.dgt.es/camarasEtraffic/799.jpg\nhttps://etraffic.dgt.es/camarasEtraffic/796.jpg";
    /** Añadidos después: se suman también a una lista ya guardada. */
    static final String EXTRA_DESTS =
            "Madrid (Sol) | Puerta del Sol, Madrid\n"
            + "Carabanchel | Carabanchel, Madrid\n"
            + "Pozuelo de Alarcón | Pozuelo de Alarcón\n"
            + "Majadahonda | Majadahonda\n"
            + "Getafe | Getafe\n"
            + "Navalcarnero | Navalcarnero";
    static final String DEFAULT_DESTS =
            "Hospital Fundación Alcorcón | Hospital Universitario Fundación Alcorcón, Alcorcón\n"
            + "Alcorcón Central (Cercanías y Metro) | Estación de Alcorcón Central, Alcorcón\n"
            + "Ayuntamiento | Plaza de España 1, Alcorcón\n"
            + "Universidad Rey Juan Carlos | Universidad Rey Juan Carlos, Avenida de Atenas, Alcorcón\n"
            + "C.C. Tres Aguas | Centro Comercial Tres Aguas, Alcorcón\n"
            + "X-Madrid | X-Madrid, Alcorcón\n"
            + EXTRA_DESTS;
    /** Centro del mapa: A-5 hacia el km 12 (aprox.). Se puede cambiar en Ajustes. */
    static final String DEFAULT_MAP_CENTER = "IKEA Alcorcón";
    static final String OLD_MAP_CENTER = "40.3610, -3.8090";

    /** Ajustes guardados con valores de versiones anteriores: se ponen al día una vez. */
    static void migrate(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean("migr_v2", false)) return;
        SharedPreferences.Editor e = p.edit();
        if (OLD_MAP_CENTER.equals(p.getString("map_center", OLD_MAP_CENTER))) e.putString("map_center", DEFAULT_MAP_CENTER);
        if (p.getInt("map_zoom", 13) == 13) e.putInt("map_zoom", 14); // más cerca, sobre X-Madrid
        if (p.contains("dests")) {
            StringBuilder d = new StringBuilder(p.getString("dests", "").trim());
            for (String line : EXTRA_DESTS.split("\n")) {
                String name = line.substring(0, line.indexOf('|')).trim();
                if (!d.toString().toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT))) d.append('\n').append(line);
            }
            e.putString("dests", d.toString());
        }
        e.putBoolean("migr_v2", true).apply();
    }

    /** v5/v6: el radio de incidencias pasa a 8 km (círculo): entra el tramo de la M-40 más cercano. */
    static void migrate5(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean("migr_v6", false)) return;
        SharedPreferences.Editor e = p.edit();
        int r = p.getInt("inc_km", 5);
        if (r == 5 || r == 12) e.putInt("inc_km", 8);
        e.putBoolean("migr_v5", true).putBoolean("migr_v6", true).apply();
    }

    /** v3: el centro del mapa pasa de X-Madrid a IKEA (si no se había cambiado a mano). */
    static void migrate3(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean("migr_v4", false)) return;
        SharedPreferences.Editor e = p.edit();
        String mc = p.getString("map_center", "");
        if (mc.isEmpty() || mc.equals("X-Madrid, Alcorcón") || mc.equals(OLD_MAP_CENTER)) e.putString("map_center", DEFAULT_MAP_CENTER);
        if (p.getInt("every_s", 60) == 60) e.putInt("every_s", 240); // 4 min entre tomas
        e.putBoolean("migr_v3", true).putBoolean("migr_v4", true).apply();
    }
    static final String GIF = "trafico.gif", TXT = "trafico.txt";
    private static final Object LOCK = new Object();
    private static final int W = 900, TOP_H = 507;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(Traffic.PREFS, Context.MODE_PRIVATE);
    }

    static String run(Context c) throws Exception {
        Backup.maybeExport(c); // copia de seguridad cada 6 h
        synchronized (LOCK) {
            migrate(c);
            migrate3(c);
            migrate5(c);
            SharedPreferences p = prefs(c);
            AppLog.add(c, "Generando…");
            String key = p.getString("tomtom_key", "").trim();
            double[] at = Traffic.locate(c, p.getString("ref", DEFAULT_REF));
            AppLog.add(c, String.format(Locale.US, "Referencia: %.5f, %.5f", at[0], at[1]));

            // 1) Cámaras en timelapse: varias capturas separadas un intervalo.
            List<String> camUrls = new ArrayList<>();
            for (String s : p.getString("cams", DEFAULT_CAMS).split("[\\s,;]+")) if (s.startsWith("http")) camUrls.add(s.trim());
            int shots = Math.max(1, Math.min(10, p.getInt("shots", 6)));
            int every = Math.max(10, Math.min(600, p.getInt("every_s", 240)));
            List<List<Bitmap>> cams = new ArrayList<>();
            for (int i = 0; i < camUrls.size(); i++) cams.add(new ArrayList<>());
            for (int s = 0; s < shots; s++) {
                String time = new java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(new java.util.Date());
                for (int i = 0; i < camUrls.size(); i++) {
                    try {
                        cams.get(i).add(TrafficGif.label(Traffic.camera(camUrls.get(i), W, TOP_H), "📷 Cámara DGT " + (i + 1) + " · " + time));
                    } catch (Exception e) {
                        AppLog.add(c, "Cámara " + (i + 1) + ": " + e.getMessage());
                    }
                }
                AppLog.add(c, "Timelapse: captura " + (s + 1) + " de " + shots);
                if (s < shots - 1) Thread.sleep(every * 1000L);
            }

            // 2) Tiempos de viaje e incidencias (TomTom).
            List<Traffic.Dest> dests = Traffic.parseDests(p.getString("dests", DEFAULT_DESTS));
            List<Traffic.Incident> inc = new ArrayList<>();
            Bitmap map = null;
            String note;
            if (key.isEmpty()) {
                note = "Sin clave de TomTom: pon la tuya en Ajustes para ver tiempos, incidencias y mapa";
                AppLog.add(c, note);
            } else {
                note = "Tiempos e incidencias: TomTom · cámaras: DGT · retraso frente al trayecto sin tráfico";
                for (Traffic.Dest d : dests) {
                    for (int attempt = 0; attempt < 2; attempt++) {
                        try {
                            if (attempt > 0) Thread.sleep(3000);
                            double[] to = Traffic.locate(c, d.where, key, at[0], at[1]);
                            d.lat = to[0];
                            d.lon = to[1];
                            Traffic.travel(key, at[0], at[1], d);
                            try { Traffic.travelBack(key, at[0], at[1], d); } catch (Exception e) {
                                AppLog.add(c, d.name + " (vuelta): " + e.getMessage());
                            }
                            d.error = "";
                            AppLog.add(c, d.name + ": ida " + d.liveMin + " min (sin tráfico " + d.usualMin + "), vuelta "
                                    + d.backMin + " min (sin tráfico " + d.backUsual + ")");
                            p.edit().putString("rt_" + d.name, System.currentTimeMillis() + "," + d.liveMin + "," + d.usualMin + ","
                                    + d.delayMin + "," + d.backMin + "," + d.backUsual + "," + d.backDelay).apply();
                            break;
                        } catch (Exception e) {
                            d.error = e.getMessage() == null ? "error" : e.getMessage();
                            AppLog.add(c, d.name + (attempt == 0 ? ": " + d.error + " (reintento)" : ": " + d.error));
                        }
                    }
                    if (!d.error.isEmpty()) {
                        // Último dato bueno de menos de 2 h, marcado con «≈».
                        String[] v = p.getString("rt_" + d.name, "").split(",");
                        if (v.length == 7 && System.currentTimeMillis() - Long.parseLong(v[0]) < 2 * 3600_000L) {
                            d.liveMin = Integer.parseInt(v[1]); d.usualMin = Integer.parseInt(v[2]); d.delayMin = Integer.parseInt(v[3]);
                            d.backMin = Integer.parseInt(v[4]); d.backUsual = Integer.parseInt(v[5]); d.backDelay = Integer.parseInt(v[6]);
                            d.cached = true;
                            AppLog.add(c, d.name + ": uso el último dato bueno (" + d.liveMin + " min)");
                        }
                    }
                }
                try {
                    // Solo incidencias de carreteras (autovías, autopistas, nacionales y autonómicas), no de calles.
                    for (Traffic.Incident in : Traffic.incidents(key, at[0], at[1], Math.max(1, p.getInt("inc_km", 8))))
                        if (Inc.publishable(p, in)) inc.add(in);
                    AppLog.add(c, "Incidencias: " + inc.size());
                } catch (Exception e) {
                    AppLog.add(c, "Incidencias: " + e.getMessage());
                }
                try {
                    double[] mc = Traffic.locate(c, p.getString("map_center", DEFAULT_MAP_CENTER), key, at[0], at[1]);
                    int zoom = Math.max(10, Math.min(16, p.getInt("map_zoom", 14)));
                    map = TrafficGif.label(Traffic.map(key, mc[0], mc[1], zoom, W, TOP_H), "🗺️ Tráfico ahora");
                } catch (Exception e) {
                    AppLog.add(c, "Mapa: " + e.getMessage());
                }
            }

            // 3) GIF.
            String tag = p.getString("tag", DEFAULT_TAG).trim();
            // Abajo se alternan los tiempos de viaje y las incidencias (~6 s cada página).
            int ph = TrafficGif.height(dests.size(), inc.size(), W);
            Bitmap pTimes = TrafficGif.times(tag, dests, note, W, ph);
            Bitmap pInc = TrafficGif.incidents(tag, inc, note, W, ph);
            List<List<Bitmap>> tops = new ArrayList<>();
            for (List<Bitmap> fr : cams) {
                if (fr.isEmpty()) continue;
                // Cada captura se ve ~0,35 s (5 fotogramas de 70 ms).
                List<Bitmap> slow = new ArrayList<>();
                for (Bitmap bm : fr) for (int k = 0; k < 5; k++) slow.add(bm);
                tops.add(slow);
            }
            if (map != null) tops.add(java.util.Collections.singletonList(map));
            byte[] gif;
            if (tops.isEmpty()) {
                List<Bitmap> two = new ArrayList<>();
                two.add(pTimes);
                two.add(pInc);
                gif = GifWriter.encode(two, 600);
            } else {
                int speed = 42, trans = tops.size() > 1 ? (W + speed - 1) / speed : 0, cycle = 0;
                int[] holds = new int[tops.size()];
                for (int i = 0; i < tops.size(); i++) {
                    holds[i] = Math.max(43, tops.get(i).size()) + (tops.get(i).size() == 1 ? 14 : 0);
                    cycle += holds[i] + trans;
                }
                // Vueltas completas de arriba que cubran las dos páginas de abajo (se repite sin saltos).
                int block = 86, total = cycle * (int) Math.ceil(2.0 * block / cycle), half = total / 2;
                List<Bitmap> frames = new ArrayList<>();
                for (int i = 0; i < total; i++) frames.add(i < half ? pTimes : pInc);
                gif = GifWriter.encodeAnimatedTops(frames, 7, tops, holds, speed);
            }
            // Copia propia para verla en la pantalla de la app.
            try (java.io.FileOutputStream os = new java.io.FileOutputStream(new java.io.File(c.getFilesDir(), "ultimo.gif"))) {
                os.write(gif);
            } catch (Exception ignored) {}
            Uri u = GifWriter.save(c, gif, GIF);
            GifWriter.saveDownload(c, gif, GIF, "image/gif");

            // 4) Texto (280) a fichero y portapapeles.
            String txt = tweet(tag, dests, inc);
            GifWriter.saveDownload(c, txt.getBytes("UTF-8"), TXT, "text/plain");
            final Context app = c.getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    app.getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Tráfico", txt));
                    AppLog.add(app, "Texto copiado al portapapeles");
                } catch (Exception e) {
                    AppLog.add(app, "No se pudo copiar al portapapeles: " + e.getClass().getSimpleName());
                }
            });
            p.edit().putString("last_text", txt).putString("last_uri", u == null ? "" : u.toString())
                    .putLong("last_ok", System.currentTimeMillis()).apply();
            String sum = String.format(Locale.getDefault(), "GIF (%d KB) y texto guardados en Descargas/NetatmoTemp", gif.length / 1024);
            AppLog.add(c, sum);
            return sum;
        }
    }

    /**
     * Tuit ordenado: cabecera con la hora, un destino por línea (los que van con retraso primero)
     * y después las incidencias. Se recorta quitando destinos e incidencias hasta caber en 280.
     */
    static String tweet(String tag, List<Traffic.Dest> dests, List<Traffic.Incident> inc) {
        Locale l = new Locale("es", "ES");
        String head = "🚦 Tráfico" + (tag.isEmpty() ? "" : " desde " + tag) + " · "
                + new java.text.SimpleDateFormat("HH:mm", l).format(new java.util.Date());
        List<Traffic.Dest> ok = new ArrayList<>();
        for (Traffic.Dest d : dests) if (d.liveMin >= 0) ok.add(d);
        List<Traffic.Dest> sorted = new ArrayList<>(ok);
        sorted.sort((x, y) -> Integer.compare(Math.max(y.delayMin, y.backDelay), Math.max(x.delayMin, x.backDelay)));
        List<String> items = new ArrayList<>();
        for (Traffic.Dest d : sorted) {
            String n = d.name.replaceAll("\\s*\\(.*\\)", "").trim();
            int worst = Math.max(d.delayMin, d.backMin >= 0 ? d.backDelay : 0);
            String back = d.backMin < 0 ? "" : " ↔ " + d.backMin + (d.backDelay >= 1 ? String.format(l, " (+%d)", d.backDelay) : "");
            items.add((worst >= 5 ? "🔴 " : worst >= 2 ? "🟠 " : "🟢 ") + n + ": " + d.liveMin
                    + (d.delayMin >= 1 ? String.format(l, " (+%d)", d.delayMin) : "") + back + " min");
        }
        List<String> incs = new ArrayList<>();
        for (Traffic.Incident in : inc) {
            if (in.delayMin < 1 || !Inc.isRoad(in)) continue;
            incs.add(in.icon + " " + (in.road.isEmpty() ? "" : in.road + " ") + Traffic.label(in)
                    + (in.delayMin > 0 ? String.format(l, " (+%d min)", in.delayMin) : ""));
            if (incs.size() == 3) break;
        }
        for (int ni = incs.size(); ni >= 0; ni--)
            for (int n = items.size(); n >= 0; n--)
                for (int t = 1; t >= 0; t--) {
                    StringBuilder b = new StringBuilder(head);
                    if (n > 0) b.append("\n\n⏱️ Tiempos (ida ↔ vuelta)\n").append(String.join("\n", items.subList(0, n)));
                    if (ni > 0) b.append("\n\n⚠️ Incidencias\n").append(String.join("\n", incs.subList(0, ni)));
                    else if (n > 0 && incs.isEmpty()) b.append("\n\n✅ Sin incidencias en carreteras");
                    if (t == 1) b.append("\n\n#tráfico #Alcorcón");
                    if (xLength(b.toString()) <= 280) return b.toString();
                }
        return head;
    }

    static int xLength(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            n += (cp > 0x2000) ? 2 : 1;
            i += Character.charCount(cp);
        }
        return n;
    }
}
