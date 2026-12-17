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
        Backup.maybeExport(c); // copia de seguridad cada 6 h
        synchronized (LOCK) {
            SharedPreferences p = prefs(c);
            AppLog.add(c, "Consultando farmacias de guardia…");
            String ref = p.getString("ref", DEFAULT_REF).trim();
            double[] at = Pharm.refPoint(c, ref.isEmpty() ? DEFAULT_REF : ref);
            int radius = Math.max(500, p.getInt("radius_m", 3000));
            java.util.Set<String> towns = new java.util.HashSet<>();
            for (String t : p.getString("towns", DEFAULT_TOWNS).split(",")) if (!t.trim().isEmpty()) towns.add(Pharm.townParam(t));
            StringBuilder info = new StringBuilder();
            List<Pharm.Item> near = Pharm.onDuty(c, at[0], at[1], radius, towns,
                    Math.max(0, p.getInt("ahead_h", 12)), p.getBoolean("with24h", true), info);
            AppLog.add(c, info.toString());
            String tag = p.getString("tag", DEFAULT_TAG).trim();
            String where = (tag.isEmpty() ? "" : tag + " · ") + "a menos de " + fmtKm(radius);
            int max = Math.max(1, Math.min(8, p.getInt("max", 6)));
            Bitmap pg = PharmGif.page(where, near, max, GW);
            int ph = pg.getHeight();
            // Segunda página: mapa (con las mismas farmacias numeradas) e información útil.
            Bitmap infoPg;
            int n = Math.min(max, near.size());
            Tiles.MapImg map = null;
            if (n > 0) {
                double a0 = 90, a1 = -90, o0 = 180, o1 = -180;
                for (int i = 0; i < n; i++) {
                    Pharm.Item it = near.get(i);
                    a0 = Math.min(a0, it.lat); a1 = Math.max(a1, it.lat); o0 = Math.min(o0, it.lon); o1 = Math.max(o1, it.lon);
                }
                float u = GW / 600f;
                int mw = Math.round(GW - 48 * u), mh = Math.round(ph - 108 * u - (5 * 30 * u + 12 * u) - 34 * u);
                try { map = Tiles.box(a0, a1, o0, o1, mw, mh); } catch (Exception e) { AppLog.add(c, "Mapa no disponible: " + e.getMessage()); }
            }
            infoPg = PharmGif.infoPage(where, near, n, map, GW, ph);
            List<Bitmap> pages = new ArrayList<>();
            pages.add(pg);
            pages.add(infoPg);
            byte[] gif = GifWriter.encodeFlat(pages, 700);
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
                    b.append("\n").append(it.guardNow ? "🟢 " : it.from != null ? "🕘 " : "⏺️ ")
                            .append(PharmGif.cap1(it.address)).append(" (").append(PharmGif.cap1(it.town))
                            .append(String.format(l, ", %.1f km)", it.distM / 1000f));
                    if (detail >= 2 && !it.hours.isEmpty()) b.append(" · ").append(it.hours);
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
