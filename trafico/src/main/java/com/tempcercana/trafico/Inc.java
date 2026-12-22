package com.tempcercana.trafico;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Vigilancia de incidencias: cada media hora mira el tráfico y, si hay incidencias nuevas en
 * autovías, autopistas o carreteras (A-5, M-50, R-5, M-506…), escribe incidencia.gif e incidencia.txt.
 */
final class Inc {
    private Inc() {}

    static final String GIF = "incidencia.gif", TXT = "incidencia.txt";
    /** Autopistas, autovías, radiales, nacionales y carreteras autonómicas/comarcales. */
    private static final Pattern ROAD = Pattern.compile("(?i)^(AP|A|R|N|E|M|C|CM|CL)-?\\d+.*");
    private static final Object LOCK = new Object();

    /** Importante: accidente, corte, carril cortado, vehículo averiado o retención con 5 min o más de retraso. */
    static boolean important(Traffic.Incident i) {
        switch (i.icon) {
            case "💥": case "⛔": case "🚙": return true;
            case "🚧": return i.type.equals("Carretera cortada") || i.what.toLowerCase(Locale.ROOT).contains("cerrad") || i.what.toLowerCase(Locale.ROOT).contains("cortad")
                    || i.delayMin >= 5;
            default: return i.delayMin >= 5 || i.magnitude >= 3;
        }
    }

    static final String DEFAULT_ROADS = "A-5, M-40, M-50, R-5, M-506, M-406, M-501, M-503, M-45, M-30";

    private static String norm(String r) {
        return r == null ? "" : r.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
    }

    /**
     * ¿Se publica? Carretera de la lista vigilada (o cualquier carretera si la lista está vacía) y
     * con retraso (TomTom estima minutos perdidos).
     */
    static boolean publishable(android.content.SharedPreferences p, Traffic.Incident i) {
        if (!isRoad(i)) return false;
        if (i.delayMin < 1) return false;
        String list = p.getString("roads", DEFAULT_ROADS).trim();
        if (list.isEmpty()) return true;
        String r = norm(i.road);
        for (String s : list.split("[,;\\s]+")) if (!s.isEmpty() && norm(s).equals(r)) return true;
        return false;
    }

    static boolean isRoad(Traffic.Incident i) {
        return i.road != null && ROAD.matcher(i.road.trim()).matches();
    }

    static String check(Context c) throws Exception {
        Backup.maybeExport(c); // copia de seguridad cada 6 h
        synchronized (LOCK) {
            SharedPreferences p = Gen.prefs(c);
            String key = p.getString("tomtom_key", "").trim();
            if (key.isEmpty()) throw new Exception("Vigilancia: falta la clave de TomTom");
            double[] at = Traffic.locate(c, p.getString("ref", Gen.DEFAULT_REF));
            List<Traffic.Incident> all = Traffic.incidents(key, at[0], at[1], Math.max(1, p.getInt("inc_km", 8)));
            // Incidencias ya vistas (se olvidan a las 24 h).
            if (!p.getBoolean("seen_v2", false)) // claves nuevas: se vuelve a tomar la situación actual como base
                p.edit().putString("seen", "{}").putBoolean("seen_init", false).putBoolean("seen_v2", true).apply();
            JSONObject seen = new JSONObject(p.getString("seen", "{}"));
            boolean baseline = !p.getBoolean("seen_init", false);
            long now = System.currentTimeMillis();
            for (Iterator<String> it = seen.keys(); it.hasNext(); ) {
                String k = it.next();
                if (now - seen.optLong(k, 0) > 24 * 3600_000L) it.remove();
            }
            List<Traffic.Incident> fresh = new ArrayList<>();
            java.util.Set<String> current = new java.util.HashSet<>();
            int roads = 0;
            boolean onlyMajor = p.getBoolean("inc_major", true);
            for (Traffic.Incident i : all) {
                if (!publishable(p, i)) continue;
                current.add(i.road + "|" + i.icon + "|" + i.where);
                if (onlyMajor && !important(i)) continue;
                roads++;
                // Clave estable (carretera + tipo + tramo): TomTom cambia a veces el identificador de
                // una misma incidencia; así no se repite el aviso mientras siga activa.
                String k = i.road + "|" + i.icon + "|" + i.where;
                if (!seen.has(k)) { fresh.add(i); }
                seen.put(k, now);
            }
            p.edit().putString("seen", seen.toString()).putBoolean("seen_init", true)
                    .putLong("watch_last", now).apply();
            // Si ya no queda ninguna de las incidencias publicadas, se borran incidencia.gif/txt.
            org.json.JSONArray pub = new org.json.JSONArray(p.getString("inc_pub", "[]"));
            if (pub.length() > 0) {
                boolean alive = false;
                for (int k = 0; k < pub.length() && !alive; k++) alive = current.contains(pub.optString(k));
                if (!alive) {
                    int n = GifWriter.delete(c, GIF) + GifWriter.delete(c, TXT);
                    p.edit().putString("inc_pub", "[]").apply();
                    AppLog.add(c, "Incidencia terminada: " + (n > 0 ? "borrados " + GIF + " y " + TXT
                            : "no se pudieron borrar " + GIF + "/" + TXT + " (activa «Acceso a todos los archivos»)"));
                }
            }
            if (baseline) {
                String m = "Vigilancia iniciada: " + roads + " incidencias actuales en carreteras (a partir de ahora solo avisa de las nuevas)";
                AppLog.add(c, m);
                return m;
            }
            if (fresh.isEmpty()) {
                String m = "Vigilancia: sin incidencias nuevas (" + roads + (onlyMajor ? " importantes" : "") + " en carreteras, " + all.size() + " en total)";
                AppLog.add(c, m);
                return m;
            }
            AppLog.add(c, "¡" + fresh.size() + " incidencia(s) nueva(s)! Generando " + GIF);
            org.json.JSONArray pubNew = new org.json.JSONArray();
            for (Traffic.Incident i : fresh) pubNew.put(i.road + "|" + i.icon + "|" + i.where);
            p.edit().putString("inc_pub", pubNew.toString()).apply();
            String tag = p.getString("tag", Gen.DEFAULT_TAG).trim();
            List<Bitmap> pages = new ArrayList<>();
            int zoom = Math.max(10, Math.min(16, p.getInt("map_zoom", 14)));
            for (int n = 0; n < Math.min(4, fresh.size()); n++) {
                Traffic.Incident i = fresh.get(n);
                Bitmap map = null;
                try {
                    map = Traffic.map(key, Double.isNaN(i.lat) ? at[0] : i.lat, Double.isNaN(i.lon) ? at[1] : i.lon, zoom, 900, 450, 0xFFFF3B3B);
                } catch (Exception e) {
                    AppLog.add(c, "Mapa de la incidencia: " + e.getMessage());
                }
                if (map == null) { map = Bitmap.createBitmap(900, 450, Bitmap.Config.ARGB_8888); map.eraseColor(0xFF1B1F24); }
                pages.add(page(i, map, tag, n + 1, Math.min(4, fresh.size()), 900));
                // Si hay una cámara de la DGT cerca (menos de 3 km), su imagen en otra página.
                try {
                    Cams.Cam cam = Cams.nearest(c, Double.isNaN(i.lat) ? at[0] : i.lat, Double.isNaN(i.lon) ? at[1] : i.lon, i.road, 3000, true);
                    if (cam != null) {
                        android.graphics.Bitmap shot = Traffic.camera(cam.img, 900, 450);
                        String lab = "📷 Cámara DGT " + (cam.road.isEmpty() ? "" : cam.road + " ") + (cam.km.isEmpty() ? "" : "km " + cam.km + " ")
                                + String.format(Locale.getDefault(), "· a %.1f km · %s", cam.distM / 1000f,
                                new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
                        pages.add(page(i, TrafficGif.label(shot, lab), tag, n + 1, Math.min(4, fresh.size()), 900));
                        AppLog.add(c, "Cámara para la incidencia: " + cam.id + " (" + cam.road + ") a " + Math.round(cam.distM) + " m");
                    } else {
                        AppLog.add(c, "Sin cámara de la DGT de la " + i.road + " a menos de 3 km de la incidencia");
                    }
                } catch (Exception e) {
                    AppLog.add(c, "Cámara de la incidencia: " + e.getMessage());
                }
            }
            byte[] gif = GifWriter.encodeFlat(pages, pages.size() > 1 ? 500 : 100);
            GifWriter.save(c, gif, GIF);
            GifWriter.saveDownload(c, gif, GIF, "image/gif");
            String txt = tweet(tag, fresh);
            GifWriter.saveDownload(c, txt.getBytes("UTF-8"), TXT, "text/plain");
            final Context app = c.getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    app.getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Incidencia", txt));
                    AppLog.add(app, "Texto de la incidencia copiado al portapapeles");
                } catch (Exception ignored) {}
            });
            p.edit().putString("inc_text", txt).putLong("inc_ok", now).apply();
            String m = "Incidencia nueva guardada en Descargas/NetatmoTemp/" + GIF;
            AppLog.add(c, m);
            return m;
        }
    }

    /** Página de una incidencia: mapa arriba con el punto en rojo y la ficha bien visible abajo. */
    static Bitmap page(Traffic.Incident i, Bitmap map, String tag, int num, int total, int w) {
        float u = w / 600f;
        int mapH = map != null ? map.getHeight() : 0;
        int h = mapH + Math.round(250 * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(TrafficGif.BG);
        if (map != null) c.drawBitmap(map, 0, 0, null);
        Locale l = new Locale("es", "ES");
        float pad = 24 * u, y0 = mapH;
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        // Franja roja de aviso.
        Paint red = new Paint();
        red.setColor(0xFFE53935);
        c.drawRect(0, y0, w, y0 + 40 * u, red);
        Paint al = TrafficGif.text(med, 18 * u, 0xFFFFFFFF);
        al.setLetterSpacing(0.08f);
        c.drawText("🚨 NUEVA INCIDENCIA" + (total > 1 ? "  " + num + "/" + total : ""), pad, y0 + 27 * u, al);
        Paint tm = TrafficGif.text(med, 15 * u, 0xFFFFFFFF);
        tm.setTextAlign(Paint.Align.RIGHT);
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", l).format(new Date()), w - pad, y0 + 27 * u, tm);
        // Carretera y qué pasa, grande.
        String road = i.road.isEmpty() ? "" : i.road;
        Paint big = TrafficGif.text(med, 40 * u, TrafficGif.FG);
        float x = pad;
        c.drawText(i.icon, x, y0 + 96 * u, big);
        x += big.measureText(i.icon) + 12 * u;
        if (!road.isEmpty()) {
            Paint rb = new Paint(Paint.ANTI_ALIAS_FLAG);
            rb.setColor(0xFF1E5BD8);
            Paint rt = TrafficGif.text(med, 30 * u, 0xFFFFFFFF);
            float rw = rt.measureText(road);
            c.drawRoundRect(new RectF(x, y0 + 62 * u, x + rw + 20 * u, y0 + 104 * u), 8 * u, 8 * u, rb);
            c.drawText(road, x + 10 * u, y0 + 94 * u, rt);
            x += rw + 32 * u;
        }
        Paint what = TrafficGif.text(med, 26 * u, TrafficGif.FG);
        c.drawText(TrafficGif.ellipsize(i.type, what, w - pad - x), x, y0 + 94 * u, what);
        // Detalle de TomTom y gravedad, debajo del tipo.
        String sev = Traffic.severity(i);
        String det = (i.what.isEmpty() ? "" : i.what) + (sev.isEmpty() ? "" : (i.what.isEmpty() ? "" : " · ") + "gravedad " + sev);
        if (!det.isEmpty()) c.drawText(TrafficGif.ellipsize(det, TrafficGif.text(reg, 18 * u, TrafficGif.FG), w - 2 * pad),
                pad, y0 + 124 * u, TrafficGif.text(reg, 18 * u, TrafficGif.FG));
        Paint where = TrafficGif.text(reg, 18 * u, TrafficGif.SUB);
        if (!i.where.isEmpty()) c.drawText(TrafficGif.ellipsize("📍 " + i.where, where, w - 2 * pad), pad, y0 + 154 * u, where);
        // Retraso y distancia.
        Paint badge = TrafficGif.text(med, 22 * u, i.delayMin >= 5 ? TrafficGif.BAD : i.delayMin >= 1 ? TrafficGif.WARN : TrafficGif.SUB);
        String d = i.delayMin > 0 ? String.format(l, "⏱️ Retraso +%d min", i.delayMin) : "⏱️ Sin retraso estimado";
        c.drawText(d, pad, y0 + 190 * u, badge);
        Paint dist = TrafficGif.text(reg, 17 * u, TrafficGif.SUB);
        dist.setTextAlign(Paint.Align.RIGHT);
        c.drawText(String.format(l, "a %.1f km de %s", i.distM / 1000f, tag.isEmpty() ? "ti" : tag), w - pad, y0 + 190 * u, dist);
        Paint foot = TrafficGif.text(reg, 11 * u, TrafficGif.DIM);
        c.drawText("Fuente: TomTom Traffic · aviso automático de incidencias nuevas", pad, h - 14 * u, foot);
        return b;
    }

    static String tweet(String tag, List<Traffic.Incident> fresh) {
        Locale l = new Locale("es", "ES");
        String head = "🚨 Nueva" + (fresh.size() > 1 ? "s incidencias" : " incidencia") + " de tráfico"
                + (tag.isEmpty() ? "" : " cerca de " + tag) + " · " + new SimpleDateFormat("HH:mm", l).format(new Date());
        for (int n = Math.min(4, fresh.size()); n >= 1; n--) {
            for (int detail = 1; detail >= 0; detail--) {
                for (int t = 1; t >= 0; t--) {
                    StringBuilder b = new StringBuilder(head);
                    for (int k = 0; k < n; k++) {
                        Traffic.Incident i = fresh.get(k);
                        b.append("\n\n").append(i.icon).append(' ').append(i.road.isEmpty() ? "" : i.road + " · ").append(Traffic.label(i));
                        String sev = Traffic.severity(i);
                        if (detail == 1 && !sev.isEmpty()) b.append(" (").append(sev).append(")");
                        if (detail == 1 && !i.where.isEmpty()) b.append("\n📍 ").append(i.where);
                        if (i.delayMin > 0) b.append(String.format(l, "\n⏱️ Retraso +%d min", i.delayMin));
                    }
                    if (t == 1) b.append("\n\n#tráfico #Alcorcón");
                    if (Gen.xLength(b.toString()) <= 280) return b.toString();
                }
            }
        }
        return head;
    }
}
