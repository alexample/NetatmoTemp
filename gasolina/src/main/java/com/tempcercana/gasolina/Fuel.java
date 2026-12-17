package com.tempcercana.gasolina;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Precios de las gasolineras (Ministerio para la Transición Ecológica, geoportal) y su historial. */
final class Fuel {
    private Fuel() {}

    static final String PREFS = "gasolina";
    static final String G95 = "Precio Gasolina 95 E5";
    static final String GOA = "Precio Gasoleo A";
    /** Mismo servicio en dos servidores del Ministerio: si uno da error se prueba el otro. */
    static final String[] HOSTS = {
            "https://sedeaplicaciones.minetur.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/",
            "https://energia.serviciosmin.gob.es/ServiciosRestCarburantes/PreciosCarburantes/"};

    static final class Station {
        String id = "", brand = "", address = "", town = "";
        double lat, lon;
        float distM;
        Map<String, Double> price = new HashMap<>();
    }

    /** Fila del GIF: gasolinera, precio actual, anterior (o NaN) y desde cuándo está el actual. */
    static final class Row {
        Station st;
        double price, prev = Double.NaN;
        long since;
    }

    // ---------- Descarga ----------

    static String get(String url, boolean json) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(30000);
        con.setReadTimeout(90000);
        boolean min = url.contains("gob.es");
        con.setRequestProperty("User-Agent", min
                ? "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
                : "GasolinaCerca/1.0 (Android)");
        if (json) con.setRequestProperty("Accept", "application/json, text/plain, */*");
        con.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
        try {
            int code = con.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code + " en " + new URL(url).getHost());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            return bos.toString("UTF-8");
        } finally {
            con.disconnect();
        }
    }

    private static double num(String s) {
        if (s == null) return Double.NaN;
        s = s.trim().replace(',', '.');
        if (s.isEmpty()) return Double.NaN;
        try { return Double.parseDouble(s); } catch (Exception e) { return Double.NaN; }
    }

    /** Busca un campo aunque cambien tildes o espacios en el nombre. */
    private static String field(JSONObject o, String... names) {
        for (String n : names) if (o.has(n)) return o.optString(n, "");
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            String nk = norm(k);
            for (String n : names) if (nk.equals(norm(n)) || nk.startsWith(norm(n))) return o.optString(k, "");
        }
        return "";
    }

    private static String norm(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /** Gasolineras de la provincia, con su distancia a (lat, lon). */
    static List<Station> fetch(Context c, String province, double lat, double lon) throws Exception {
        // Dos servidores y tres intentos cada uno (el servicio da 503 a ratos y el de respaldo a veces
        // contesta "bien" pero con la lista vacía: eso también cuenta como fallo).
        JSONArray arr = null;
        Exception last = null;
        for (int attempt = 0; attempt < 3 && arr == null; attempt++) {
            for (String host : HOSTS) {
                String url = host + "EstacionesTerrestres/FiltroProvincia/" + province.trim();
                String h = new URL(url).getHost();
                try {
                    String resp = get(url, true);
                    if (!resp.trim().startsWith("{")) { last = new Exception("respuesta no JSON de " + h); AppLog.add(c, last.getMessage()); continue; }
                    JSONObject root = new JSONObject(resp);
                    JSONArray a = root.optJSONArray("ListaEESSPrecio");
                    if (a == null || a.length() == 0) {
                        last = new Exception(h + " devolvió 0 gasolineras (" + root.optString("ResultadoConsulta", "?")
                                + (root.optString("Nota", "").isEmpty() ? "" : ", " + root.optString("Nota")) + ")");
                        AppLog.add(c, last.getMessage());
                        continue;
                    }
                    AppLog.add(c, "Precios descargados de " + h + " (" + a.length() + " gasolineras, " + root.optString("Fecha", "") + ")");
                    arr = a;
                    break;
                } catch (Exception e) {
                    last = e;
                    AppLog.add(c, "Fallo: " + e.getMessage());
                }
            }
            if (arr == null && attempt < 2) Thread.sleep(20_000);
        }
        if (arr == null) throw last != null ? last : new Exception("Sin respuesta del Ministerio");
        List<Station> out = new ArrayList<>();
        float[] d = new float[1];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Station s = new Station();
            s.id = field(o, "IDEESS");
            s.brand = field(o, "Rótulo", "Rotulo").trim();
            s.address = field(o, "Dirección", "Direccion").trim();
            s.town = field(o, "Municipio").trim();
            s.lat = num(field(o, "Latitud"));
            s.lon = num(field(o, "Longitud (WGS84)", "Longitud"));
            if (Double.isNaN(s.lat) || Double.isNaN(s.lon)) continue;
            for (String f : new String[]{G95, GOA}) {
                double p = num(field(o, f));
                if (!Double.isNaN(p) && p > 0) s.price.put(f, p);
            }
            Location.distanceBetween(lat, lon, s.lat, s.lon, d);
            s.distM = d[0];
            out.add(s);
        }
        return out;
    }

    // ---------- Referencia: coordenadas o dirección ----------

    /** "lat, lon" en el texto (números o enlace de Google Maps). */
    static double[] parseCoords(String txt) {
        if (txt == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(-?\\d{1,2}\\.\\d+)\\s*,\\s*(-?\\d{1,3}\\.\\d+)").matcher(txt);
        if (!m.find()) return null;
        return new double[]{Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2))};
    }

    /** Dirección → coordenadas con OpenStreetMap (se guarda para no repetir la consulta). */
    static double[] geocode(Context c, String q) throws Exception {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (q.equals(p.getString("geo_q", "")) && p.contains("geo_lat"))
            return new double[]{p.getFloat("geo_lat", 0), p.getFloat("geo_lon", 0)};
        String json = get("https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=es&q="
                + URLEncoder.encode(q, "UTF-8"), true);
        JSONArray a = new JSONArray(json);
        if (a.length() == 0) throw new Exception("No se encuentra la dirección: " + q);
        double lat = a.getJSONObject(0).getDouble("lat"), lon = a.getJSONObject(0).getDouble("lon");
        p.edit().putString("geo_q", q).putFloat("geo_lat", (float) lat).putFloat("geo_lon", (float) lon).apply();
        return new double[]{lat, lon};
    }

    // ---------- Historial de precios por gasolinera ----------

    /**
     * Actualiza el historial: si el precio de una gasolinera cambia, el que tenía pasa a "anterior".
     * Devuelve las filas de ese carburante (precio actual, anterior y desde cuándo).
     */
    static List<Row> rows(Context c, List<Station> list, String fuel) throws Exception {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONObject hist = new JSONObject(p.getString("hist", "{}"));
        long now = System.currentTimeMillis();
        List<Row> out = new ArrayList<>();
        for (Station s : list) {
            Double price = s.price.get(fuel);
            if (price == null) continue;
            String key = s.id + "|" + fuel;
            JSONArray h = hist.optJSONArray(key); // [actual, anterior, desde]
            Row r = new Row();
            r.st = s;
            r.price = price;
            if (h == null) {
                h = new JSONArray("[" + price + ",null," + now + "]");
            } else if (Math.abs(h.optDouble(0, price) - price) > 0.0005) {
                h = new JSONArray("[" + price + "," + h.optDouble(0) + "," + now + "]");
            }
            r.prev = h.isNull(1) ? Double.NaN : h.optDouble(1, Double.NaN);
            r.since = h.optLong(2, now);
            hist.put(key, h);
            out.add(r);
        }
        p.edit().putString("hist", hist.toString()).apply();
        out.sort((a, b) -> Double.compare(a.price, b.price));
        return out;
    }
}
