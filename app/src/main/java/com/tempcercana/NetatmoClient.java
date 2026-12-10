package com.tempcercana;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/** Cliente mínimo de la API de Netatmo: renovación de token y getpublicdata. */
public class NetatmoClient {

    static final String PREFS = "cfg";
    private static final String TOKEN_URL = "https://api.netatmo.com/oauth2/token";
    private static final String PUBLIC_URL = "https://api.netatmo.com/api/getpublicdata";
    /** Ignora estaciones cuyo último dato tiene más de 2 horas. */
    private static final long MAX_AGE_S = 2 * 3600;

    public static class Station {
        public double temp;
        public double humidity = Double.NaN;
        public int altitude = Integer.MIN_VALUE;
        public String country = "";
        public String id = "";
        public float distanceM;
        public String city;
        public String street;
        public double lat, lon;
        public long timestamp;
        // Datos adicionales, solo si la estación tiene esos módulos (NaN si no).
        public double pressure = Double.NaN;      // hPa
        public double rain60 = Double.NaN;        // mm en la última hora
        public double rain24 = Double.NaN;        // mm en 24 h
        public double rainLive = Double.NaN;      // mm (lluvia actual)
        public double windStrength = Double.NaN;  // km/h
        public double windAngle = Double.NaN;     // grados
        public double gustStrength = Double.NaN;  // km/h
        public double gustAngle = Double.NaN;     // grados
        /** Estaciones más cercanas descartadas por dato anómalo (descripción). */
        public List<String> discarded = new ArrayList<>();
        /** Temperaturas de las estaciones descartadas, para mostrarlas en la pantalla. */
        public List<Double> discardedTemps = new ArrayList<>();
        /** Mediana de las vecinas con la que se comparó esta estación. */
        public double reference = Double.NaN;
        /** Muy por encima del resto de la zona: no se elige ni cuenta en la mediana. */
        public boolean warmOutlier = false;
        /** Muy por debajo del resto de la zona (sensor roto o mojado): no se elige. */
        public boolean coldOutlier = false;
        /** Cuántas estaciones se han comparado. */
        public int neighbours = 0;
    }

    public static class ApiException extends Exception {
        final int httpCode;
        ApiException(int code, String msg) { super(msg); httpCode = code; }
    }

    /** Busca la estación con temperatura más cercana, ampliando el radio si hace falta. */
    /** Diferencia por defecto con la mediana de las vecinas para considerar anómalo un dato (ajustable). */
    static final double ANOMALY_C = 3.0;
    /** Cuántas estaciones vecinas (las más cercanas) se usan como referencia. */
    private static final int NEIGHBOURS = 6;
    /** Estaciones usadas para calcular la mediana y la dispersión de la zona. */
    private static final int POOL = 12;
    /** Una estación es "caliente" si supera la mediana de la zona en más de WARM_K dispersiones (mín. WARM_MIN_C). */
    private static final double WARM_K = 1.5, WARM_MIN_C = 2.0;

    /**
     * Estación elegida: dentro del radio configurado, se retiran las que se salen de rango (muy por
     * encima o por debajo de la zona) y, de las demás, se elige la de temperatura más baja.
     */
    public static Station nearest(Context c, double lat, double lon) throws Exception {
        // La primera zona de búsqueda cubre al menos el radio configurado (1° de latitud ≈ 111 km).
        double r0 = Math.max(0.03, c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("radius_m", 1000) / 111000.0 * 1.4);
        double[] deltas = {r0, Math.max(0.1, r0 * 2), Math.max(0.3, r0 * 4)};
        List<Station> all = new ArrayList<>();
        for (int k = 0; k < deltas.length; k++) {
            all = query(c, lat, lon, deltas[k]);
            // Hacen falta unas cuantas estaciones para poder comparar; si hay pocas, ampliar la zona.
            if (all.size() >= 5 || (k == deltas.length - 1 && !all.isEmpty())) break;
        }
        if (all.isEmpty()) return null;
        Collections.sort(all, (x, y) -> Float.compare(x.distanceM, y.distanceM));
        int radius = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("radius_m", 1000);

        // 1) Estaciones de nuestro radio (si hay menos de 3, las 5 más cercanas).
        List<Station> zone = new ArrayList<>();
        for (Station st : all) if (st.distanceM <= radius) zone.add(st);
        if (zone.size() < 3) zone = new ArrayList<>(all.subList(0, Math.min(5, all.size())));

        // 2) Fuera de rango: mediana y dispersión robusta (desviación mediana absoluta x 1,4826).
        //    Se retira la que se aparte de la mediana más de 1,5 dispersiones (mínimo 2 °C), por arriba
        //    (sensor al sol) o por abajo (sensor roto o mojado). Dos pasadas.
        for (int pass = 0; pass < 2; pass++) {
            List<Double> t = new ArrayList<>();
            for (Station st : zone) if (!st.warmOutlier && !st.coldOutlier) t.add(st.temp);
            if (t.size() < 4) break; // con muy pocas no hay estadística fiable
            double med = median(t);
            List<Double> dev = new ArrayList<>();
            for (double v : t) dev.add(Math.abs(v - med));
            double band = Math.max(WARM_MIN_C, WARM_K * 1.4826 * median(dev));
            for (Station st : zone) {
                if (st.temp > med + band) st.warmOutlier = true;
                if (st.temp < med - band) st.coldOutlier = true;
                st.reference = med;
            }
        }

        // 3) De las que quedan, la de temperatura más baja (si empatan, la más cercana).
        Station best = null;
        List<String> discarded = new ArrayList<>();
        List<Double> discardedTemps = new ArrayList<>();
        for (Station st : zone) {
            if (st.warmOutlier || st.coldOutlier) {
                discarded.add(String.format(Locale.getDefault(), "%.1f °C a %.0f m (%s)", st.temp, st.distanceM,
                        st.warmOutlier ? "demasiado alta" : "demasiado baja"));
                discardedTemps.add(st.temp);
                continue;
            }
            if (best == null || st.temp < best.temp) best = st;
        }
        if (best == null) best = zone.get(0);
        best.discarded = discarded;
        best.discardedTemps = discardedTemps;
        best.neighbours = zone.size();
        saveComparison(c, zone, best, radius);
        return best;
    }

    /** Guarda la comparación para verla en Ajustes: estaciones cercanas, elegida y descartadas. */
    private static void saveComparison(Context c, List<Station> all, Station chosen, int radius) {
        Locale l = Locale.getDefault();
        StringBuilder b = new StringBuilder();
        b.append(String.format(l, "Comprobado a las %tR · radio %d m · %d estaciones", new java.util.Date(), radius, all.size()));
        if (!Double.isNaN(chosen.reference)) {
            b.append(String.format(l, "\nMediana de la zona: %.1f °C · se elige la más baja en rango", chosen.reference));
        }
        int shown = 0;
        for (Station s : all) {
            if (shown++ >= 15) break;
            String mark = s == chosen ? "  ← ELEGIDA"
                    : s.warmOutlier ? "  ↑ retirada (alta)"
                    : s.coldOutlier ? "  ↓ retirada (baja)" : "";
            b.append(String.format(l, "\n%5.0f m   %5.1f °C%s", s.distanceM, s.temp, mark));
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("last_compare", b.toString()).apply();
    }

    private static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2.0;
    }

    /** Todas las estaciones con temperatura reciente de la zona, con sus datos. */
    private static List<Station> query(Context c, double lat, double lon, double d) throws Exception {
        String url = PUBLIC_URL
                + "?lat_ne=" + fmt(lat + d) + "&lon_ne=" + fmt(lon + d)
                + "&lat_sw=" + fmt(lat - d) + "&lon_sw=" + fmt(lon - d)
                + "&required_data=temperature&filter=true";
        String resp = fetch(c, url);
        List<Station> out = new ArrayList<>();

        JSONArray body = new JSONObject(resp).optJSONArray("body");
        if (body == null) return out;

        long now = System.currentTimeMillis() / 1000;
        float[] dist = new float[1];

        for (int i = 0; i < body.length(); i++) {
            JSONObject st = body.optJSONObject(i);
            if (st == null) continue;
            JSONObject place = st.optJSONObject("place");
            JSONObject measures = st.optJSONObject("measures");
            if (place == null || measures == null) continue;
            JSONArray loc = place.optJSONArray("location");
            if (loc == null || loc.length() < 2) continue;
            double sLon = loc.optDouble(0), sLat = loc.optDouble(1);

            Iterator<String> keys = measures.keys();
            while (keys.hasNext()) {
                JSONObject m = measures.optJSONObject(keys.next());
                if (m == null) continue;
                JSONArray types = m.optJSONArray("type");
                JSONObject res = m.optJSONObject("res");
                if (types == null || res == null) continue;
                int idx = -1, hIdx = -1;
                for (int t = 0; t < types.length(); t++) {
                    if ("temperature".equals(types.optString(t))) idx = t;
                    else if ("humidity".equals(types.optString(t))) hIdx = t;
                }
                if (idx < 0) continue;

                long ts = 0;
                Iterator<String> tsKeys = res.keys();
                while (tsKeys.hasNext()) {
                    try { ts = Math.max(ts, Long.parseLong(tsKeys.next())); } catch (NumberFormatException ignored) {}
                }
                if (ts == 0 || now - ts > MAX_AGE_S) continue;
                JSONArray vals = res.optJSONArray(String.valueOf(ts));
                if (vals == null || vals.length() <= idx || vals.isNull(idx)) continue;

                Location.distanceBetween(lat, lon, sLat, sLon, dist);
                Station s = new Station();
                s.temp = vals.optDouble(idx);
                s.distanceM = dist[0];
                s.city = place.optString("city", "");
                s.street = place.optString("street", "");
                if (hIdx >= 0 && vals.length() > hIdx && !vals.isNull(hIdx)) s.humidity = vals.optDouble(hIdx);
                if (place.has("altitude")) s.altitude = place.optInt("altitude");
                s.country = place.optString("country", "");
                s.id = st.optString("_id", "");
                s.lat = sLat;
                s.lon = sLon;
                s.timestamp = ts;
                fillExtras(s, measures);
                out.add(s);
                break; // un módulo de temperatura por estación
            }
        }
        return out;
    }

    /**
     * Estación más cercana que tenga pluviómetro ("rain") o anemómetro ("wind"), para completar
     * el parte cuando la estación principal no mide esos datos. Amplía el radio hasta ~50 km.
     */
    public static Station nearestWith(Context c, double lat, double lon, String kind) throws Exception {
        double[] deltas = {0.05, 0.15, 0.45};
        for (double d : deltas) {
            String url = PUBLIC_URL
                    + "?lat_ne=" + fmt(lat + d) + "&lon_ne=" + fmt(lon + d)
                    + "&lat_sw=" + fmt(lat - d) + "&lon_sw=" + fmt(lon - d)
                    + "&required_data=" + kind + "&filter=true";
            JSONArray body = new JSONObject(fetch(c, url)).optJSONArray("body");
            if (body == null) continue;
            long now = System.currentTimeMillis() / 1000;
            Station best = null;
            float[] dist = new float[1];
            for (int i = 0; i < body.length(); i++) {
                JSONObject st = body.optJSONObject(i);
                if (st == null) continue;
                JSONObject place = st.optJSONObject("place");
                JSONObject measures = st.optJSONObject("measures");
                if (place == null || measures == null) continue;
                JSONArray loc = place.optJSONArray("location");
                if (loc == null || loc.length() < 2) continue;
                Station cand = new Station();
                fillExtras(cand, measures);
                long ts = "wind".equals(kind) ? windTs(measures) : rainTs(measures);
                if (ts > 0 && now - ts > MAX_AGE_S) continue; // dato viejo
                boolean has = "wind".equals(kind) ? !Double.isNaN(cand.windStrength)
                        : !Double.isNaN(cand.rain60) || !Double.isNaN(cand.rain24) || !Double.isNaN(cand.rainLive);
                if (!has) continue;
                cand.lon = loc.optDouble(0);
                cand.lat = loc.optDouble(1);
                Location.distanceBetween(lat, lon, cand.lat, cand.lon, dist);
                cand.distanceM = dist[0];
                cand.city = place.optString("city", "");
                cand.street = place.optString("street", "");
                cand.id = st.optString("_id", "");
                if (best == null || cand.distanceM < best.distanceM) best = cand;
            }
            if (best != null) return best;
        }
        return null;
    }

    private static long windTs(JSONObject measures) { return modTs(measures, "wind_timeutc"); }
    private static long rainTs(JSONObject measures) { return modTs(measures, "rain_timeutc"); }

    private static long modTs(JSONObject measures, String key) {
        Iterator<String> keys = measures.keys();
        while (keys.hasNext()) {
            JSONObject m = measures.optJSONObject(keys.next());
            if (m != null && m.has(key)) return m.optLong(key, 0);
        }
        return 0;
    }

    /** GET autenticado, renovando el token si Netatmo lo rechaza. */
    private static String fetch(Context c, String url) throws Exception {
        try {
            return get(url, accessToken(c, false));
        } catch (ApiException e) {
            if (e.httpCode == 401 || e.httpCode == 403) return get(url, accessToken(c, true));
            throw e;
        }
    }

    /** Presión, lluvia y viento de los demás módulos de la estación, si los tiene. */
    private static void fillExtras(Station b, JSONObject measures) {
        Iterator<String> keys = measures.keys();
        while (keys.hasNext()) {
            JSONObject m = measures.optJSONObject(keys.next());
            if (m == null) continue;
            if (m.has("rain_60min") || m.has("rain_24h") || m.has("rain_live")) {
                b.rain60 = m.optDouble("rain_60min", Double.NaN);
                b.rain24 = m.optDouble("rain_24h", Double.NaN);
                b.rainLive = m.optDouble("rain_live", Double.NaN);
            }
            if (m.has("wind_strength")) {
                b.windStrength = m.optDouble("wind_strength", Double.NaN);
                b.windAngle = m.optDouble("wind_angle", Double.NaN);
                b.gustStrength = m.optDouble("gust_strength", Double.NaN);
                b.gustAngle = m.optDouble("gust_angle", Double.NaN);
            }
            JSONArray types = m.optJSONArray("type");
            JSONObject res = m.optJSONObject("res");
            if (types == null || res == null) continue;
            int pIdx = -1;
            for (int t = 0; t < types.length(); t++) {
                if ("pressure".equals(types.optString(t))) pIdx = t;
            }
            if (pIdx < 0) continue;
            long ts = 0;
            Iterator<String> tsKeys = res.keys();
            while (tsKeys.hasNext()) {
                try { ts = Math.max(ts, Long.parseLong(tsKeys.next())); } catch (NumberFormatException ignored) {}
            }
            JSONArray vals = res.optJSONArray(String.valueOf(ts));
            if (vals != null && vals.length() > pIdx && !vals.isNull(pIdx)) b.pressure = vals.optDouble(pIdx);
        }
    }

    /** Devuelve un access token válido, renovándolo con el refresh token si hace falta. */
    static synchronized String accessToken(Context c, boolean force) throws Exception {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String at = p.getString("access_token", null);
        long exp = p.getLong("expires_at", 0);
        if (!force && at != null && System.currentTimeMillis() < exp - 60_000) return at;

        String id = p.getString("client_id", "");
        String secret = p.getString("client_secret", "");
        String rt = p.getString("refresh_token", "");
        if (id.isEmpty() || secret.isEmpty() || rt.isEmpty()) {
            throw new Exception("Faltan credenciales de Netatmo");
        }
        String form = "grant_type=refresh_token"
                + "&refresh_token=" + enc(rt)
                + "&client_id=" + enc(id)
                + "&client_secret=" + enc(secret);
        JSONObject j = new JSONObject(post(TOKEN_URL, form));
        if (j.has("error")) throw new Exception("Token: " + j.optString("error"));

        String newAt = j.getString("access_token");
        // Netatmo rota el refresh token: hay que guardar el nuevo siempre.
        p.edit()
                .putString("access_token", newAt)
                .putString("refresh_token", j.optString("refresh_token", rt))
                .putLong("expires_at", System.currentTimeMillis() + j.optLong("expires_in", 10800) * 1000)
                .apply();
        return newAt;
    }

    private static String get(String url, String token) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        con.setRequestProperty("Authorization", "Bearer " + token);
        return read(con);
    }

    private static String post(String url, String form) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        con.setRequestMethod("POST");
        con.setDoOutput(true);
        con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
        try (OutputStream os = con.getOutputStream()) {
            os.write(form.getBytes(StandardCharsets.UTF_8));
        }
        return read(con);
    }

    private static String read(HttpURLConnection con) throws Exception {
        try {
            int code = con.getResponseCode();
            InputStream is = code >= 400 ? con.getErrorStream() : con.getInputStream();
            String text = "";
            if (is != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                is.close();
                text = bos.toString("UTF-8");
            }
            if (code >= 400) {
                String msg = "HTTP " + code;
                try {
                    JSONObject e = new JSONObject(text);
                    Object err = e.opt("error");
                    if (err instanceof JSONObject) msg += ": " + ((JSONObject) err).optString("message");
                    else if (err != null) msg += ": " + err;
                } catch (Exception ignored) {}
                throw new ApiException(code, msg);
            }
            return text;
        } finally {
            con.disconnect();
        }
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static String fmt(double v) {
        return String.format(Locale.US, "%.5f", v);
    }
}
