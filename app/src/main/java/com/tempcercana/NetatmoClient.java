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
import java.util.Iterator;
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
    }

    public static class ApiException extends Exception {
        final int httpCode;
        ApiException(int code, String msg) { super(msg); httpCode = code; }
    }

    /** Busca la estación con temperatura más cercana, ampliando el radio si hace falta. */
    public static Station nearest(Context c, double lat, double lon) throws Exception {
        double[] deltas = {0.03, 0.1, 0.3}; // ~3 km, ~10 km, ~30 km
        for (double d : deltas) {
            Station s = query(c, lat, lon, d);
            if (s != null) return s;
        }
        return null;
    }

    private static Station query(Context c, double lat, double lon, double d) throws Exception {
        String url = PUBLIC_URL
                + "?lat_ne=" + fmt(lat + d) + "&lon_ne=" + fmt(lon + d)
                + "&lat_sw=" + fmt(lat - d) + "&lon_sw=" + fmt(lon - d)
                + "&required_data=temperature&filter=true";
        String resp = fetch(c, url);

        JSONArray body = new JSONObject(resp).optJSONArray("body");
        if (body == null) return null;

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
            double sLon = loc.optDouble(0), sLat = loc.optDouble(1);

            boolean chosenHere = false;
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
                if (best == null || dist[0] < best.distanceM) {
                    best = new Station();
                    best.temp = vals.optDouble(idx);
                    best.distanceM = dist[0];
                    best.city = place.optString("city", "");
                    best.street = place.optString("street", "");
                    if (hIdx >= 0 && vals.length() > hIdx && !vals.isNull(hIdx)) best.humidity = vals.optDouble(hIdx);
                    if (place.has("altitude")) best.altitude = place.optInt("altitude");
                    best.country = place.optString("country", "");
                    best.id = st.optString("_id", "");
                    best.lat = sLat;
                    best.lon = sLon;
                    best.timestamp = ts;
                    chosenHere = true;
                }
            }
            if (chosenHere) fillExtras(best, measures);
        }
        return best;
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
