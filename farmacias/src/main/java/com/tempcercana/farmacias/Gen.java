package com.tempcercana.farmacias;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Consulta las farmacias de guardia, genera el GIF y el texto y los guarda junto a los de NetatmoTemp. */
final class Gen {
    private Gen() {}

    static final String DEFAULT_REF = "Calle José Saramago, Alcorcón";
    static final String DEFAULT_TAG = "#Ensanchesur";
    static final String DEFAULT_TOWNS = "Alcorcón, Móstoles";
    static final String GIF = "farmacias.gif", TXT = "farmacias.txt";
    static final int GW = 900;
    private static final Object LOCK = new Object();

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(Pharm.PREFS, Context.MODE_PRIVATE);
    }

    static String run(Context c) throws Exception {
        synchronized (LOCK) {
            SharedPreferences p = prefs(c);
            AppLog.add(c, "Consultando farmacias de guardia…");
            String ref = p.getString("ref", DEFAULT_REF).trim();
            double[] at = Pharm.refPoint(c, ref.isEmpty() ? DEFAULT_REF : ref);
            int radius = Math.max(500, p.getInt("radius_m", 3000));
            boolean debug = p.getBoolean("debug_html", true);

            List<Pharm.Item> all = new ArrayList<>();
            int blockedTowns = 0;
            for (String town : p.getString("towns", DEFAULT_TOWNS).split(",")) {
                if (town.trim().isEmpty()) continue;
                String param = Pharm.townParam(town);
                for (int page = 1; page <= 5; page++) {
                    String url = String.format(Locale.ROOT, Pharm.BASE, java.net.URLEncoder.encode(param, "UTF-8"), page);
                    Pharm.Page r = Pharm.fetch(url);
                    if (debug && page == 1) {
                        try { GifWriter.saveDownload(c, r.body.getBytes("UTF-8"), "farmacias_debug_" + param.replace(' ', '_') + ".html", "text/html"); }
                        catch (Exception ignored) {}
                    }
                    if (Pharm.blocked(r)) {
                        AppLog.add(c, town.trim() + ": el Colegio de Farmacéuticos bloquea la consulta (Cloudflare, HTTP " + r.code + "). No se puede leer desde la app.");
                        blockedTowns++;
                        break;
                    }
                    if (r.code != 200) { AppLog.add(c, town.trim() + ": HTTP " + r.code); break; }
                    List<String> ls = Pharm.lines(r.body);
                    List<Pharm.Item> found = Pharm.parse(ls, town.trim());
                    AppLog.add(c, String.format(Locale.getDefault(), "%s (página %d): HTTP 200, %d KB, %d farmacias leídas",
                            town.trim(), page, r.body.length() / 1024, found.size()));
                    if (found.isEmpty() && page == 1) {
                        // Pista para ajustar la lectura: el texto que hay cerca de "guardia".
                        String txt = String.join(" | ", ls);
                        int k = txt.toLowerCase(Locale.ROOT).indexOf("guardia");
                        AppLog.add(c, "Texto de la página: " + txt.substring(Math.max(0, k - 100), Math.min(txt.length(), Math.max(0, k) + 400)));
                    }
                    all.addAll(found);
                    if (found.isEmpty() || !r.body.contains("paginaActual=" + (page + 1))) break;
                }
            }
            if (all.isEmpty()) {
                String m = blockedTowns > 0 ? "Bloqueado por Cloudflare: no se pudo leer el buscador del Colegio"
                        : "No se encontró ninguna farmacia en la página (manda el fichero farmacias_debug_*.html de Descargas/NetatmoTemp)";
                AppLog.add(c, m);
                throw new Exception(m);
            }
            // Distancias (dirección → coordenadas con OpenStreetMap).
            List<Pharm.Item> near = new ArrayList<>();
            int noGeo = 0;
            for (Pharm.Item it : all) {
                Pharm.geocode(c, it);
                if (Double.isNaN(it.lat)) { noGeo++; continue; }
                it.distM = Pharm.dist(at[0], at[1], it.lat, it.lon);
                if (it.distM <= radius) near.add(it);
            }
            near.sort((x, y) -> Float.compare(x.distM, y.distM));
            AppLog.add(c, all.size() + " de guardia, " + near.size() + " a menos de " + radius + " m" + (noGeo > 0 ? " (" + noGeo + " sin localizar)" : ""));

            String tag = p.getString("tag", DEFAULT_TAG).trim();
            String where = (tag.isEmpty() ? "" : tag + " · ") + "a menos de " + fmtKm(radius);
            int max = Math.max(1, Math.min(8, p.getInt("max", 6)));
            Bitmap pg = PharmGif.page(where, near, max, GW);
            List<Bitmap> pages = new ArrayList<>();
            pages.add(pg);
            pages.add(pg); // X no acepta bien un GIF de un solo fotograma
            byte[] gif = GifWriter.encodeFlat(pages, 500);
            Uri u = GifWriter.save(c, gif, GIF);
            GifWriter.saveDownload(c, gif, GIF, "image/gif");
            String txt = tweet(tag, near);
            GifWriter.saveDownload(c, txt.getBytes("UTF-8"), TXT, "text/plain");
            p.edit().putString("last_text", txt).putString("last_uri", u == null ? "" : u.toString())
                    .putLong("last_ok", System.currentTimeMillis()).apply();
            final Context app = c.getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    app.getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Farmacias", txt));
                    AppLog.add(app, "Texto copiado al portapapeles");
                } catch (Exception ignored) {}
            });
            String m = "GIF y texto guardados en Descargas/NetatmoTemp (" + near.size() + " farmacias)";
            AppLog.add(c, m);
            return m;
        }
    }

    private static String fmtKm(int m) {
        return m % 1000 == 0 ? (m / 1000) + " km" : String.format(Locale.getDefault(), "%.1f km", m / 1000f);
    }

    static String tweet(String tag, List<Pharm.Item> items) {
        Locale l = new Locale("es", "ES");
        String head = "💊 Farmacias de guardia " + new SimpleDateFormat("dd/MM", l).format(new Date())
                + (tag.isEmpty() ? "" : " cerca de " + tag);
        if (items.isEmpty()) return head + "\nNinguna en el radio elegido";
        for (int n = Math.min(4, items.size()); n >= 1; n--) {
            for (int detail = 2; detail >= 0; detail--) {
                StringBuilder b = new StringBuilder(head);
                for (int i = 0; i < n; i++) {
                    Pharm.Item it = items.get(i);
                    b.append("\n📍 ").append(PharmGif.cap1(it.address)).append(" (").append(PharmGif.cap1(it.town))
                            .append(String.format(l, ", %.1f km)", it.distM / 1000f));
                    if (detail >= 2 && !it.hours.isEmpty()) b.append(" ").append(it.hours);
                    if (detail >= 1 && !it.phone.isEmpty()) b.append(" ☎ ").append(it.phone);
                }
                b.append("\n#farmaciasdeguardia #Alcorcón");
                if (xLength(b.toString()) <= 280) return b.toString();
            }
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
