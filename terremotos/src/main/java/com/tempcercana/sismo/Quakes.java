package com.tempcercana.sismo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.location.Location;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Mapas: teselas de OpenStreetMap (CARTO ya pide clave). Terremotos: IGN (canal RSS de los últimos 10 días en España) y EMSC (profundidad, hora UTC, historial). */
final class Quakes {
    private Quakes() {}

    static final String IGN_RSS = "https://www.ign.es/ign/RssTools/sismologia.xml";
    static final String EMSC = "https://www.seismicportal.eu/fdsnws/event/1/query?format=json&orderby=time";

    static final class Quake {
        String id = "", place = "", link = "", ignTime = "";
        double lat, lon, mag, depth = Double.NaN;
        long timeUtc = 0; // ms, si se conoce (de EMSC)
        String magType = "";
        boolean world, tsunami; // fuera de España (USGS) / USGS marca posible tsunami
    }

    static byte[] getBytes(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(40000);
        con.setRequestProperty("User-Agent", "TerremotosEspana/1.1 (app Android de uso personal; avisos de terremotos)");
        try {
            int code = con.getResponseCode();
            if (code == 204) return new byte[0];
            if (code != 200) throw new Exception("HTTP " + code + " en " + new URL(url).getHost());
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

    private static String tag(String item, String name) {
        Matcher m = Pattern.compile("<" + Pattern.quote(name) + "[^>]*>(.*?)</" + Pattern.quote(name) + ">", Pattern.DOTALL).matcher(item);
        if (!m.find()) return "";
        return m.group(1).replace("<![CDATA[", "").replace("]]>", "").trim();
    }

    /** Terremotos del canal del IGN (últimos 10 días). */
    static List<Quake> ign() throws Exception {
        String xml = get(IGN_RSS);
        List<Quake> out = new ArrayList<>();
        Matcher it = Pattern.compile("<item>(.*?)</item>", Pattern.DOTALL).matcher(xml);
        Pattern magP = Pattern.compile("magnitud\\s+([0-9]+[.,][0-9]+|[0-9]+)", Pattern.CASE_INSENSITIVE);
        Pattern placeP = Pattern.compile("magnitud\\s+[0-9.,]+\\s+en\\s+(.*?)\\s+en la fecha", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Pattern dateP = Pattern.compile("(\\d{1,2}/\\d{1,2}/\\d{4}\\s+\\d{1,2}:\\d{2}:\\d{2})");
        while (it.find()) {
            String item = it.group(1);
            Quake q = new Quake();
            q.link = tag(item, "link");
            Matcher ev = Pattern.compile("evid=([A-Za-z0-9]+)").matcher(q.link);
            q.id = ev.find() ? ev.group(1) : tag(item, "guid");
            String desc = tag(item, "description");
            Matcher mm = magP.matcher(desc);
            if (!mm.find()) continue;
            q.mag = Double.parseDouble(mm.group(1).replace(',', '.'));
            Matcher pm = placeP.matcher(desc);
            q.place = pm.find() ? pm.group(1).trim() : "";
            Matcher dm = dateP.matcher(tag(item, "title") + " " + desc);
            q.ignTime = dm.find() ? dm.group(1) : "";
            try {
                q.lat = Double.parseDouble(tag(item, "geo:lat").replace(',', '.'));
                q.lon = Double.parseDouble(tag(item, "geo:long").replace(',', '.'));
            } catch (Exception e) {
                continue;
            }
            out.add(q);
        }
        return out;
    }

    /** Terremotos de todo el mundo del último día (USGS) de magnitud mínima dada. */
    static List<Quake> usgs(double minMag) throws Exception {
        JSONArray fs = new JSONObject(get("https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/4.5_day.geojson"))
                .optJSONArray("features");
        List<Quake> out = new ArrayList<>();
        if (fs == null) return out;
        for (int i = 0; i < fs.length(); i++) {
            JSONObject f = fs.getJSONObject(i), pr = f.optJSONObject("properties");
            JSONArray co = f.optJSONObject("geometry") == null ? null : f.getJSONObject("geometry").optJSONArray("coordinates");
            if (pr == null || co == null || co.length() < 2) continue;
            Quake q = new Quake();
            q.mag = pr.optDouble("mag", 0);
            if (q.mag < minMag - 1e-6) continue;
            q.id = "usgs:" + f.optString("id", pr.optString("code", ""));
            q.world = true;
            q.place = pr.optString("place", "");
            q.timeUtc = pr.optLong("time", 0);
            q.tsunami = pr.optInt("tsunami", 0) == 1;
            q.magType = pr.optString("magType", "");
            q.lon = co.optDouble(0);
            q.lat = co.optDouble(1);
            q.depth = co.length() > 2 ? co.optDouble(2, Double.NaN) : Double.NaN;
            out.add(q);
        }
        return out;
    }

    /** ¿En España o en su mar cercano? Fuera los que el IGN marca en otro país (.ARG, .MAR, .POR…). */
    static boolean inSpain(Quake q) {
        String p = q.place.toUpperCase(Locale.ROOT);
        if (p.matches(".*\\.(ARG|MAR|POR|FRA|AND|TUN|ARGELIA|MARRUECOS|PORTUGAL|FRANCIA)$")) return false;
        if (p.contains("ARGELIA") || p.contains("MARRUECOS") || p.contains("PORTUGAL") || p.contains("FRANCIA")
                || p.contains("ANDORRA") || p.contains("AZORES") || p.contains("MADEIRA")
                || p.contains("MOROCCO") || p.contains("ALGERIA") || p.contains("FRANCE") || p.contains("TUNISIA")) return false;
        if (p.matches(".*\\.[A-ZÑ]{1,2}$")) return true; // provincia española (.MU, .GR, .TF…)
        boolean pen = q.lat >= 35.0 && q.lat <= 44.5 && q.lon >= -10.5 && q.lon <= 5.0;
        boolean can = q.lat >= 27.0 && q.lat <= 30.0 && q.lon >= -19.0 && q.lon <= -12.5;
        return pen || can;
    }

    static boolean canarias(Quake q) {
        return q.lat < 31 && q.lon < -12;
    }

    private static long parseUtc(String s) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(s.length() > 19 ? s.substring(0, 19) : s).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Terremotos de EMSC en el recuadro de España (incluye Canarias) desde hace "days" días. */
    static List<Quake> emsc(double minMag, int days, int limit) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        String start = f.format(new java.util.Date(System.currentTimeMillis() - days * 86400_000L));
        String url = EMSC + String.format(Locale.US, "&minlat=26.5&maxlat=44.5&minlon=-19.5&maxlon=5.0&minmag=%.1f&limit=%d&start=%s",
                minMag, limit, start);
        byte[] b = getBytes(url);
        List<Quake> out = new ArrayList<>();
        if (b.length == 0) return out;
        JSONArray fs = new JSONObject(new String(b, "UTF-8")).optJSONArray("features");
        if (fs == null) return out;
        for (int i = 0; i < fs.length(); i++) {
            JSONObject pr = fs.getJSONObject(i).optJSONObject("properties");
            if (pr == null) continue;
            Quake q = new Quake();
            q.id = pr.optString("unid", fs.getJSONObject(i).optString("id", ""));
            q.lat = pr.optDouble("lat");
            q.lon = pr.optDouble("lon");
            q.depth = pr.optDouble("depth", Double.NaN);
            q.mag = pr.optDouble("mag", 0);
            q.magType = pr.optString("magtype", "");
            q.place = pr.optString("flynn_region", "");
            q.timeUtc = parseUtc(pr.optString("time", ""));
            out.add(q);
        }
        return out;
    }

    /** Completa un terremoto del IGN con la profundidad y la hora UTC del mismo evento en EMSC. */
    static void enrich(Quake q, List<Quake> emsc) {
        long ign = 0;
        try {
            SimpleDateFormat f = new SimpleDateFormat("d/M/yyyy H:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            ign = f.parse(q.ignTime).getTime();
        } catch (Exception ignored) {}
        float[] d = new float[1];
        Quake best = null;
        long bestDt = Long.MAX_VALUE;
        for (Quake e : emsc) {
            Location.distanceBetween(q.lat, q.lon, e.lat, e.lon, d);
            if (d[0] > 60_000) continue;
            if (Math.abs(e.mag - q.mag) > 0.8) continue;
            long dt = Long.MAX_VALUE;
            // La hora del IGN puede venir en UTC o en hora peninsular: se prueba 0, 1 y 2 h.
            for (int off = 0; off <= 2 && ign > 0; off++) dt = Math.min(dt, Math.abs(e.timeUtc - (ign - off * 3600_000L)));
            if (ign == 0) dt = 0;
            if (dt < 180_000 && dt < bestDt) { best = e; bestDt = dt; }
        }
        if (best != null) {
            q.depth = best.depth;
            q.timeUtc = best.timeUtc;
            q.magType = best.magType;
        }
    }

    // ---------- Mapas (teselas de OpenStreetMap con estilo oscuro de CARTO) ----------

    static double tx(double lon, int z) { return (lon + 180) / 360 * (1 << z) * 256; }

    static double ty(double lat, int z) {
        double r = Math.toRadians(lat);
        return (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * (1 << z) * 256;
    }

    /** Mapa w x h centrado en (lat, lon) con zoom z. Devuelve también el origen para situar puntos. */
    static final class MapImg {
        Bitmap bmp;
        int zoom;
        double ox, oy; // píxel mundial de la esquina superior izquierda

        float x(double lon) { return (float) (tx(lon, zoom) - ox); }
        float y(double lat) { return (float) (ty(lat, zoom) - oy); }
    }

    static MapImg map(double lat, double lon, int z, int w, int h) {
        MapImg m = new MapImg();
        m.zoom = z;
        m.ox = tx(lon, z) - w / 2.0;
        m.oy = ty(lat, z) - h / 2.0;
        m.bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(m.bmp);
        c.drawColor(0xFF1B1F24);
        int x0 = (int) Math.floor(m.ox / 256), y0 = (int) Math.floor(m.oy / 256);
        int x1 = (int) Math.floor((m.ox + w) / 256), y1 = (int) Math.floor((m.oy + h) / 256);
        int n = 1 << z;
        // Teselas de OpenStreetMap (sin clave), pasadas a tonos oscuros: invertidas y desaturadas.
        android.graphics.ColorMatrix inv = new android.graphics.ColorMatrix(new float[]{
                -1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0});
        android.graphics.ColorMatrix sat = new android.graphics.ColorMatrix();
        sat.setSaturation(0.25f);
        inv.postConcat(sat);
        android.graphics.ColorMatrix dim = new android.graphics.ColorMatrix();
        dim.setScale(0.85f, 0.9f, 1.0f, 1f);
        inv.postConcat(dim);
        android.graphics.Paint dark = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        dark.setColorFilter(new android.graphics.ColorMatrixColorFilter(inv));
        for (int ty = y0; ty <= y1; ty++) {
            if (ty < 0 || ty >= n) continue;
            for (int tx = x0; tx <= x1; tx++) {
                int wx = ((tx % n) + n) % n;
                try {
                    byte[] b = getBytes("https://tile.openstreetmap.org/" + z + "/" + wx + "/" + ty + ".png");
                    Bitmap t = BitmapFactory.decodeByteArray(b, 0, b.length);
                    if (t != null) c.drawBitmap(t, (float) (tx * 256 - m.ox), (float) (ty * 256 - m.oy), dark);
                } catch (Exception ignored) {}
            }
        }
        return m;
    }

    /** Mapa que abarca el recuadro dado (el mayor zoom en que cabe). */
    static MapImg mapBox(double latMin, double latMax, double lonMin, double lonMax, int w, int h) {
        int z = 1;
        for (int k = 9; k >= 1; k--) {
            if (tx(lonMax, k) - tx(lonMin, k) <= w && ty(latMin, k) - ty(latMax, k) <= h) { z = k; break; }
        }
        return map((latMin + latMax) / 2, (lonMin + lonMax) / 2, z, w, h);
    }
}
