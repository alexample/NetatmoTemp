package com.tempcercana.trafico;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.location.Location;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Datos de tráfico: tiempos de viaje e incidencias (TomTom), mapa de tráfico y cámaras de la DGT. */
final class Traffic {
    private Traffic() {}

    static final String PREFS = "trafico";

    static final class Dest {
        String name = "", where = "";
        double lat = Double.NaN, lon = Double.NaN;
        int liveMin = -1, usualMin = -1, delayMin = 0;
        int backMin = -1, backUsual = -1, backDelay = 0; // vuelta: del destino al punto de salida
        String error = "";
        /** Valores del último cálculo bueno (TomTom no respondió ahora). */
        boolean cached;
    }

    static final class Incident {
        String id = "", icon = "⚠️", what = "", road = "", where = "", type = "Incidencia";
        int delayMin = 0, magnitude = 0;
        float distM;
        double lat = Double.NaN, lon = Double.NaN;
    }

    // ---------- HTTP ----------

    private static final Object TT_LOCK = new Object();
    private static long ttLast = 0;

    /**
     * TomTom (plan gratuito) admite pocas consultas por segundo: se espacian 400 ms y, si responde
     * 429 (demasiadas consultas), se espera y se reintenta hasta 3 veces.
     */
    static byte[] getBytes(String url) throws Exception {
        if (!url.contains("api.tomtom.com")) return getBytesOnce(url);
        for (int attempt = 0; ; attempt++) {
            synchronized (TT_LOCK) {
                long wait = ttLast + 400 - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                ttLast = System.currentTimeMillis();
            }
            try {
                return getBytesOnce(url);
            } catch (Exception e) {
                if (attempt < 3 && String.valueOf(e.getMessage()).startsWith("HTTP 429")) {
                    Thread.sleep(2000L * (attempt + 1));
                    continue;
                }
                throw e;
            }
        }
    }

    private static byte[] getBytesOnce(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(40000);
        con.setRequestProperty("User-Agent", "TraficoCerca/1.0 (Android)");
        try {
            int code = con.getResponseCode();
            if (code != 200) {
                String msg = "";
                try (InputStream es = con.getErrorStream()) {
                    if (es != null) { byte[] b = new byte[300]; int n = es.read(b); if (n > 0) msg = new String(b, 0, n, "UTF-8"); }
                } catch (Exception ignored) {}
                throw new Exception("HTTP " + code + " en " + new URL(url).getHost() + (msg.isEmpty() ? "" : ": " + msg.replace('\n', ' ')));
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) > 0 && bos.size() < 20_000_000) bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            con.disconnect();
        }
    }

    static String get(String url) throws Exception {
        return new String(getBytes(url), "UTF-8");
    }

    // ---------- Lugares ----------

    static double[] parseCoords(String txt) {
        if (txt == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(-?\\d{1,2}\\.\\d+)\\s*,\\s*(-?\\d{1,3}\\.\\d+)").matcher(txt);
        if (!m.find()) return null;
        return new double[]{Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2))};
    }

    /** Dirección o nombre de un sitio → coordenadas (OpenStreetMap; se guarda para no repetir). */
    static double[] locate(Context c, String q) throws Exception {
        return locate(c, q, "", Double.NaN, Double.NaN);
    }

    /**
     * Dirección o nombre de un sitio → coordenadas. Con clave de TomTom se usa su buscador (encuentra
     * hospitales, estaciones, centros comerciales…), cerca del punto dado; si no, OpenStreetMap.
     */
    static double[] locate(Context c, String q, String ttKey, double nearLat, double nearLon) throws Exception {
        double[] at = parseCoords(q);
        if (at != null) return at;
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = "geo2:" + q.trim().toLowerCase(Locale.ROOT);
        String cached = p.getString(key, "");
        if (!cached.isEmpty()) return parseCoords(cached);
        if (ttKey != null && !ttKey.isEmpty()) {
            try {
                String url = "https://api.tomtom.com/search/2/search/" + URLEncoder.encode(q, "UTF-8").replace("+", "%20")
                        + ".json?key=" + URLEncoder.encode(ttKey, "UTF-8") + "&countrySet=ES&language=es-ES&limit=1"
                        + (Double.isNaN(nearLat) ? "" : String.format(Locale.US, "&lat=%.5f&lon=%.5f&radius=15000", nearLat, nearLon));
                JSONArray r = new JSONObject(get(url)).optJSONArray("results");
                if (r != null && r.length() > 0) {
                    JSONObject pos = r.getJSONObject(0).getJSONObject("position");
                    double lat = pos.getDouble("lat"), lon = pos.getDouble("lon");
                    p.edit().putString(key, String.format(Locale.US, "%.6f, %.6f", lat, lon)).apply();
                    return new double[]{lat, lon};
                }
            } catch (Exception e) {
                AppLog.add(c, "Buscador TomTom («" + q + "»): " + e.getMessage());
            }
        }
        String json = get("https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=es&q="
                + URLEncoder.encode(q, "UTF-8"));
        JSONArray a = new JSONArray(json);
        if (a.length() == 0) throw new Exception("no se encuentra «" + q + "» (pon sus coordenadas)");
        double lat = a.getJSONObject(0).getDouble("lat"), lon = a.getJSONObject(0).getDouble("lon");
        p.edit().putString(key, String.format(Locale.US, "%.6f, %.6f", lat, lon)).apply();
        Thread.sleep(1100); // Nominatim pide como mucho una consulta por segundo
        return new double[]{lat, lon};
    }

    /** Destinos: una línea por destino, "Nombre | dirección o lat, lon". */
    static List<Dest> parseDests(String txt) {
        List<Dest> out = new ArrayList<>();
        for (String line : txt.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            Dest d = new Dest();
            int bar = line.indexOf('|');
            d.name = (bar > 0 ? line.substring(0, bar) : line).trim();
            d.where = (bar > 0 ? line.substring(bar + 1) : line).trim();
            out.add(d);
        }
        return out;
    }

    // ---------- TomTom ----------

    /** Tiempo de viaje con el tráfico de ahora y el habitual a esta hora (minutos). */
    static void travel(String key, double fLat, double fLon, Dest d) throws Exception {
        int[] r = route(key, fLat, fLon, d.lat, d.lon);
        d.liveMin = r[0];
        d.usualMin = r[1];
        d.delayMin = r[2];
    }

    /** Vuelta: del destino al punto de salida. */
    static void travelBack(String key, double fLat, double fLon, Dest d) throws Exception {
        int[] r = route(key, d.lat, d.lon, fLat, fLon);
        d.backMin = r[0];
        d.backUsual = r[1];
        d.backDelay = r[2];
    }

    /** {minutos ahora, minutos sin tráfico, retraso}. */
    private static int[] route(String key, double aLat, double aLon, double bLat, double bLon) throws Exception {
        String url = String.format(Locale.US,
                "https://api.tomtom.com/routing/1/calculateRoute/%.6f,%.6f:%.6f,%.6f/json?key=%s"
                        + "&traffic=true&travelMode=car&routeType=fastest&computeTravelTimeFor=all",
                aLat, aLon, bLat, bLon, URLEncoder.encode(key, "UTF-8"));
        JSONObject sum = new JSONObject(get(url)).getJSONArray("routes").getJSONObject(0).getJSONObject("summary");
        int live = sum.optInt("liveTrafficIncidentsTravelTimeInSeconds", sum.optInt("travelTimeInSeconds", -1));
        // Se compara con el trayecto sin tráfico: el "habitual a esta hora" de TomTom ya incluye los atascos de la hora punta.
        int usual = sum.optInt("noTrafficTravelTimeInSeconds", sum.optInt("historicTrafficTravelTimeInSeconds", -1));
        int liveMin = live < 0 ? -1 : Math.max(1, Math.round(live / 60f));
        int usualMin = usual < 0 ? -1 : Math.max(1, Math.round(usual / 60f));
        int delay = sum.optInt("trafficDelayInSeconds", Math.max(0, live - usual));
        int delayMin = usualMin > 0 ? Math.max(0, liveMin - usualMin) : Math.round(delay / 60f);
        return new int[]{liveMin, usualMin, delayMin};
    }

    /** Incidencias en un recuadro de ~r km alrededor de (lat, lon), las más importantes primero. */
    static List<Incident> incidents(String key, double lat, double lon, double rKm) throws Exception {
        double dLat = rKm / 111.0, dLon = rKm / (111.0 * Math.cos(Math.toRadians(lat)));
        String fields = "{incidents{type,geometry{type,coordinates},properties{id,iconCategory,magnitudeOfDelay,"
                + "events{description,code},from,to,length,delay,roadNumbers}}}";
        String url = String.format(Locale.US,
                "https://api.tomtom.com/traffic/services/5/incidentDetails?key=%s&bbox=%.5f,%.5f,%.5f,%.5f"
                        + "&language=es-ES&timeValidityFilter=present&fields=%s",
                URLEncoder.encode(key, "UTF-8"), lon - dLon, lat - dLat, lon + dLon, lat + dLat,
                URLEncoder.encode(fields, "UTF-8"));
        JSONArray arr = new JSONObject(get(url)).optJSONArray("incidents");
        List<Incident> out = new ArrayList<>();
        if (arr == null) return out;
        float[] dist = new float[1];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            JSONObject pr = f.optJSONObject("properties");
            if (pr == null) continue;
            Incident in = new Incident();
            int cat = pr.optInt("iconCategory", 0);
            in.icon = icon(cat);
            JSONArray ev = pr.optJSONArray("events");
            in.type = category(cat);
            // Todos los sucesos que comunica TomTom (p. ej. "Accidente, Carril cortado"), sin repetir.
            java.util.LinkedHashSet<String> evs = new java.util.LinkedHashSet<>();
            if (ev != null) for (int k = 0; k < ev.length(); k++) {
                JSONObject e = ev.optJSONObject(k);
                String t = e == null ? "" : e.optString("description", "").trim();
                if (!t.isEmpty() && !t.equalsIgnoreCase(in.type)) evs.add(t);
            }
            in.what = String.join(", ", evs);
            JSONArray roads = pr.optJSONArray("roadNumbers");
            in.road = roads != null && roads.length() > 0 ? roads.optString(0, "") : "";
            String from = pr.optString("from", ""), to = pr.optString("to", "");
            in.where = from.isEmpty() ? to : (to.isEmpty() || to.equals(from) ? from : from + " → " + to);
            in.delayMin = Math.round(pr.optInt("delay", 0) / 60f);
            in.magnitude = pr.optInt("magnitudeOfDelay", 0);
            // Distancia: el punto de la incidencia más cercano a casa (una retención es un tramo largo).
            JSONObject g = f.optJSONObject("geometry");
            double iLat = lat, iLon = lon;
            float best = Float.MAX_VALUE;
            if (g != null) {
                JSONArray co = g.optJSONArray("coordinates");
                if (co != null && co.length() > 0) {
                    if (co.opt(0) instanceof JSONArray) {
                        for (int k = 0; k < co.length(); k++) {
                            JSONArray pk = co.optJSONArray(k);
                            if (pk == null || pk.length() < 2) continue;
                            Location.distanceBetween(lat, lon, pk.optDouble(1), pk.optDouble(0), dist);
                            if (dist[0] < best) { best = dist[0]; iLat = pk.optDouble(1); iLon = pk.optDouble(0); }
                        }
                    } else if (co.length() >= 2) { iLon = co.optDouble(0); iLat = co.optDouble(1); }
                }
            }
            Location.distanceBetween(lat, lon, iLat, iLon, dist);
            in.distM = dist[0];
            in.lat = iLat;
            in.lon = iLon;
            in.id = pr.optString("id", "");
            if (in.id.isEmpty()) in.id = in.road + "|" + in.type + "|" + in.what + "|" + in.where;
            out.add(in);
        }
        // Radio de verdad (círculo), no el recuadro de la consulta.
        out.removeIf(x -> x.distM > rKm * 1000);
        // Primero los cortes y accidentes, luego por retraso y por cercanía.
        out.sort((a, b) -> {
            int pa = priority(a), pb = priority(b);
            if (pa != pb) return pb - pa;
            if (a.delayMin != b.delayMin) return b.delayMin - a.delayMin;
            return Float.compare(a.distM, b.distM);
        });
        return out;
    }

    /** "Accidente · Tráfico lento": tipo de incidencia y, si lo hay, el detalle de TomTom. */
    static String label(Incident i) {
        return i.what.isEmpty() ? i.type : i.type + " · " + i.what;
    }

    /** Gravedad según TomTom (magnitudeOfDelay). */
    static String severity(Incident i) {
        switch (i.magnitude) {
            case 1: return "leve";
            case 2: return "moderada";
            case 3: return "grave";
            case 4: return i.icon.equals("⛔") ? "corte" : "";
            default: return "";
        }
    }

    private static int priority(Incident i) {
        if (i.icon.equals("⛔")) return 5;
        if (i.icon.equals("💥")) return 4;
        return i.magnitude;
    }

    static String icon(int cat) {
        switch (cat) {
            case 1: return "💥";      // accidente
            case 6: return "🚗";      // atasco
            case 7: return "🚧";      // carril cortado
            case 8: return "⛔";      // carretera cortada
            case 9: return "🚧";      // obras
            case 2: return "🌫️";     // niebla
            case 3: return "⚠️";      // condiciones peligrosas
            case 4: return "🌧️";     // lluvia
            case 5: return "🧊";      // hielo
            case 10: return "💨";     // viento
            case 11: return "🌊";     // inundación
            case 14: return "🚙";     // vehículo averiado
            default: return "⚠️";
        }
    }

    static String category(int cat) {
        switch (cat) {
            case 1: return "Accidente";
            case 6: return "Retención";
            case 7: return "Carril cortado";
            case 8: return "Carretera cortada";
            case 9: return "Obras";
            case 14: return "Vehículo averiado";
            case 2: return "Niebla";
            case 3: return "Condiciones peligrosas";
            case 4: return "Lluvia";
            case 5: return "Hielo";
            case 10: return "Viento fuerte";
            case 11: return "Inundación";
            default: return "Incidencia";
        }
    }

    /** Mapa de tráfico (TomTom, estilo oscuro + flujo) de w x h centrado en (lat, lon). */
    static Bitmap map(String key, double lat, double lon, int zoom, int w, int h) throws Exception {
        return map(key, lat, lon, zoom, w, h, 0xFF2D7DFF);
    }

    /** Igual, con el punto del centro del color indicado (rojo para una incidencia). */
    static Bitmap map(String key, double lat, double lon, int zoom, int w, int h, int dotColor) throws Exception {
        double n = Math.pow(2, zoom);
        double xt = (lon + 180) / 360 * n;
        double yt = (1 - Math.log(Math.tan(Math.toRadians(lat)) + 1 / Math.cos(Math.toRadians(lat))) / Math.PI) / 2 * n;
        int cx = (int) Math.floor(xt), cy = (int) Math.floor(yt);
        // Píxel del centro dentro del mosaico de 3x3 teselas (256 px).
        // Teselas de 512 px (TomTom las sirve con tileSize=512): más detalle para GIF anchos.
        final int T = 512;
        double px = (xt - cx + 1) * T, py = (yt - cy + 1) * T;
        Bitmap mosaic = Bitmap.createBitmap(3 * T, 3 * T, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(mosaic);
        cv.drawColor(0xFF1B1F24);
        Paint flowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        String k = URLEncoder.encode(key, "UTF-8");
        for (int dy = -1; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++) {
                int tx = cx + dx, ty = cy + dy;
                RectF dst = new RectF((dx + 1) * T, (dy + 1) * T, (dx + 2) * T, (dy + 2) * T);
                try {
                    byte[] b = getBytes("https://api.tomtom.com/map/1/tile/basic/night/" + zoom + "/" + tx + "/" + ty + ".png?tileSize=512&key=" + k);
                    Bitmap t = BitmapFactory.decodeByteArray(b, 0, b.length);
                    if (t != null) cv.drawBitmap(t, null, dst, flowPaint);
                } catch (Exception ignored) {}
                try {
                    byte[] b = getBytes("https://api.tomtom.com/traffic/map/4/tile/flow/relative0-dark/" + zoom + "/" + tx + "/" + ty + ".png?tileSize=512&key=" + k);
                    Bitmap t = BitmapFactory.decodeByteArray(b, 0, b.length);
                    if (t != null) cv.drawBitmap(t, null, dst, flowPaint);
                } catch (Exception ignored) {}
            }
        // Recorte centrado (2 teselas de lado como máximo), escalado para cubrir w x h.
        float scale = Math.max(w / (2f * T), h / (2f * T));
        float sw = w / scale, sh = h / scale;
        int left = (int) Math.max(0, Math.min(3 * T - sw, px - sw / 2)), top = (int) Math.max(0, Math.min(3 * T - sh, py - sh / 2));
        Bitmap crop = Bitmap.createBitmap(mosaic, left, top, (int) sw, (int) sh);
        Bitmap out = Bitmap.createScaledBitmap(crop, w, h, true);
        crop.recycle();
        mosaic.recycle();
        // Marca del punto de referencia.
        Canvas oc = new Canvas(out);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        float mx = (float) ((px - left) * scale), my = (float) ((py - top) * scale);
        float r = (dotColor == 0xFF2D7DFF ? 1f : 1.8f) * w / 600f;
        if (dotColor != 0xFF2D7DFF) { dot.setColor(0x55FF3B3B); oc.drawCircle(mx, my, 26 * w / 600f, dot); }
        dot.setColor(0xFFFFFFFF);
        oc.drawCircle(mx, my, 9 * r, dot);
        dot.setColor(dotColor);
        oc.drawCircle(mx, my, 6 * r, dot);
        return out;
    }

    /** Una imagen de cámara (cualquier tamaño) ajustada a w x h. */
    static Bitmap camera(String url, int w, int h) throws Exception {
        byte[] b = getBytes(url + (url.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis());
        Bitmap bm = BitmapFactory.decodeByteArray(b, 0, b.length);
        if (bm == null) throw new Exception("imagen no válida");
        Bitmap s = Bitmap.createScaledBitmap(bm, w, h, true);
        Bitmap out = s.copy(Bitmap.Config.RGB_565, false); // la mitad de memoria
        if (s != bm) s.recycle();
        bm.recycle();
        return out;
    }
}
