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
        /** ID de los módulos de la estación (separados por espacios). */
        public String modules = "";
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
        /** Si es mayor que 0, la temperatura es la media de este número de estaciones (estás parado). */
        public int averageCount = 0;
        /** Centro de las estaciones promediadas. */
        public double centerLat = Double.NaN, centerLon = Double.NaN;

        Station copy() {
            Station s = new Station();
            s.temp = temp; s.distanceM = distanceM; s.city = city; s.street = street; s.timestamp = timestamp;
            s.humidity = humidity; s.altitude = altitude; s.country = country; s.id = id; s.lat = lat; s.lon = lon;
            s.pressure = pressure; s.rain60 = rain60; s.rain24 = rain24; s.rainLive = rainLive;
            s.windStrength = windStrength; s.windAngle = windAngle; s.gustStrength = gustStrength; s.gustAngle = gustAngle;
            s.reference = reference;
            return s;
        }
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
    /** Radio máximo de búsqueda: nunca se usan estaciones a más de 1 km. */
    static final int MAX_RADIUS_M = 1000;
    /** Cuántas estaciones vecinas (las más cercanas) se usan como referencia. */
    private static final int NEIGHBOURS = 6;
    /** Estaciones usadas para calcular la mediana y la dispersión de la zona. */
    private static final int POOL = 12;

    /**
     * Estación elegida: dentro del radio configurado, se retiran las que se salen de rango (muy por
     * encima o por debajo de la zona) y, de las demás, se elige la de temperatura más baja.
     */
    public static Station nearest(Context c, double lat, double lon) throws Exception {
        return nearest(c, lat, lon, false);
    }

    /**
     * Igual, pero con {@code average} (estás parado) devuelve la MEDIA de todas las estaciones de la
     * zona que están dentro de la tolerancia, en vez de la más fría.
     */
    /** Tipos de visualización: media de la zona, estación más cercana o estación más fría. */
    public static final int MODE_AVERAGE = 1, MODE_NEAREST = 2, MODE_COLDEST = 3;

    public static Station nearest(Context c, double lat, double lon, boolean average) throws Exception {
        return select(c, lat, lon, average ? MODE_AVERAGE : MODE_COLDEST);
    }

    public static Station select(Context c, double lat, double lon, int mode) throws Exception {
        String fixed = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("fixed_station", "").trim();
        if (!fixed.isEmpty()) return selectFixed(c, lat, lon, fixed);
        boolean average = mode == MODE_AVERAGE;
        // "Sin dispersión" (por defecto): retirar las estaciones fuera de la tolerancia.
        boolean filter = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("filter_outliers", true);
        // Solo estaciones a 1 km como máximo: una única consulta que cubre ese radio
        // (1° de latitud ≈ 111 km; se deja margen para la longitud) y nunca se busca más lejos.
        int radius = Math.min(MAX_RADIUS_M, c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("radius_m", MAX_RADIUS_M));
        // Misma petición que la primera versión: recuadro de 0,03° (~3 km) alrededor de ti.
        // El límite de 1 km se aplica después, sobre las estaciones que devuelve Netatmo.
        List<Station> all = query(c, lat, lon, 0.03);
        if (all.isEmpty()) return null;
        Collections.sort(all, (x, y) -> Float.compare(x.distanceM, y.distanceM));
        // 1) Estaciones de nuestro radio; si no hay ninguna, no se busca más lejos.
        List<Station> zone = new ArrayList<>();
        for (Station st : all) if (st.distanceM <= radius) zone.add(st);
        if (zone.isEmpty()) return null;

        // 2) Fuera de rango: se retira la que se aparte de la mediana de la zona más de la tolerancia
        //    elegida en Ajustes, por arriba (sensor al sol) o por abajo (sensor roto o mojado).
        //    Dos pasadas: la segunda con la mediana ya sin las retiradas.
        double band = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("tolerance_c", 3f);
        for (int pass = 0; filter && pass < 2; pass++) {
            List<Double> t = new ArrayList<>();
            for (Station st : zone) if (!st.warmOutlier && !st.coldOutlier) t.add(st.temp);
            if (t.size() < 3) break; // con muy pocas no se puede saber cuál está mal
            double med = median(t);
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
            // Más fría o, en el modo "más cercana", la primera (la zona está ordenada por distancia).
            if (best == null || (mode != MODE_NEAREST && st.temp < best.temp)) best = st;
        }
        if (best == null) best = zone.get(0);

        // Parado: media de las estaciones en rango (sin las retiradas). Los demás datos (calle,
        // posición, presión, viento…) son los de la más cercana de ellas.
        if (average) {
            Station near = null;
            double sumT = 0, sumH = 0, sumTs = 0, sumLat = 0, sumLon = 0;
            int n = 0, nh = 0;
            for (Station st : zone) {
                if (st.warmOutlier || st.coldOutlier) continue;
                if (near == null) near = st; // la zona está ordenada por distancia
                sumT += st.temp;
                sumTs += st.timestamp;
                sumLat += st.lat;
                sumLon += st.lon;
                n++;
                if (!Double.isNaN(st.humidity)) { sumH += st.humidity; nh++; }
            }
            if (near != null && n >= 2) {
                Station avg = near.copy();
                avg.temp = sumT / n;
                avg.humidity = nh > 0 ? sumH / nh : Double.NaN;
                avg.timestamp = Math.round(sumTs / n);
                avg.averageCount = n;
                avg.centerLat = sumLat / n; // centro de las estaciones de la media, para el nombre del barrio
                avg.centerLon = sumLon / n;
                avg.discarded = discarded;
                avg.discardedTemps = discardedTemps;
                avg.neighbours = zone.size();
                saveComparison(c, zone, avg, radius, band);
                return avg;
            }
        }

        best.discarded = discarded;
        best.discardedTemps = discardedTemps;
        best.neighbours = zone.size();
        saveComparison(c, zone, best, radius, band);
        return best;
    }

    /**
     * Seguir siempre la misma estación (por su ID de Netatmo). Se busca alrededor de su última
     * posición conocida; si aún no se conoce, alrededor de ti. No se le aplica el límite de 1 km.
     */
    private static Station selectFixed(Context c, double lat, double lon, String id) throws Exception {
        android.content.SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        id = id.trim().toLowerCase(Locale.ROOT);
        boolean known = p.contains("fixed_lat") && id.equals(p.getString("fixed_for", ""));
        // Sin el filtro de Netatmo y aceptando datos de hasta 24 h (se avisa si son antiguos).
        // Vale el ID de la estación o el de cualquiera de sus módulos.
        Station found = null;
        // Ubicación indicada a mano (para estaciones lejos de ti): se busca primero ahí.
        double[] at = parseCoords(p.getString("fixed_coords", ""));
        if (at != null) {
            found = findId(query(c, at[0], at[1], 0.01, false, 86400), id);
            if (found == null) found = findId(query(c, at[0], at[1], 0.05, false, 86400), id);
        }
        if (found == null && known) found = findId(query(c, p.getFloat("fixed_lat", 0f), p.getFloat("fixed_lon", 0f), 0.01, false, 86400), id);
        if (found == null) found = findId(query(c, lat, lon, 0.05, false, 86400), id);
        if (found == null) found = findId(query(c, lat, lon, 0.15, false, 86400), id);
        if (found == null) {
            p.edit().putString("last_compare", "Estación fija " + id + ": no encontrada "
                    + (at != null ? "en la ubicación indicada ni " : "") + "a unos 15 km de ti. "
                    + "Si está lejos, pon su ubicación en Ajustes. Comprueba también el ID "
                    + "(vale el de la estación o el de un módulo) y que la estación sea pública.").apply();
            throw new Exception("Estación fija " + id + " no encontrada");
        }
        p.edit().putFloat("fixed_lat", (float) found.lat).putFloat("fixed_lon", (float) found.lon)
                .putString("fixed_for", id).apply();
        float[] d = new float[1];
        Location.distanceBetween(lat, lon, found.lat, found.lon, d);
        found.distanceM = d[0];
        found.neighbours = 1;
        long ageMin = (System.currentTimeMillis() / 1000 - found.timestamp) / 60;
        p.edit().putString("last_compare", String.format(Locale.getDefault(),
                "Comprobado a las %tR · estación fija\n%5.0f m   %5.1f °C  ← ELEGIDA\nID %s%s\nDato de hace %d min%s",
                new java.util.Date(), found.distanceM, found.temp, found.id,
                found.street == null || found.street.isEmpty() ? "" : " · " + found.street, ageMin,
                ageMin > 120 ? " (¡antiguo!)" : "")).apply();
        return found;
    }

    /** Saca "lat, lon" de un texto: números sueltos o un enlace de Google Maps (…@40.41,-3.70… o ?q=40.41,-3.70). */
    static double[] parseCoords(String txt) {
        if (txt == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(-?\\d{1,2}\\.\\d+)\\s*,\\s*(-?\\d{1,3}\\.\\d+)").matcher(txt);
        if (!m.find()) return null;
        double la = Double.parseDouble(m.group(1)), lo = Double.parseDouble(m.group(2));
        if (Math.abs(la) > 90 || Math.abs(lo) > 180) return null;
        return new double[]{la, lo};
    }

    private static Station findId(List<Station> list, String id) {
        for (Station st : list)
            if (id.equalsIgnoreCase(st.id) || (" " + st.modules).contains(" " + id + " ")) return st;
        return null;
    }

    /** Guarda la comparación para verla en Ajustes: estaciones cercanas, elegida y descartadas. */
    private static void saveComparison(Context c, List<Station> all, Station chosen, int radius, double band) {
        Locale l = Locale.getDefault();
        StringBuilder b = new StringBuilder();
        b.append(String.format(l, "Comprobado a las %tR · radio %d m · %d estaciones · tolerancia ±%.1f °C",
                new java.util.Date(), radius, all.size(), band));
        if (chosen.averageCount > 0) {
            b.append(String.format(l, "\nMedia de %d estaciones = %.1f °C", chosen.averageCount, chosen.temp));
        } else if (!Double.isNaN(chosen.reference)) {
            b.append(String.format(l, "\nMediana de la zona: %.1f °C", chosen.reference));
        }
        int shown = 0;
        for (Station s : all) {
            if (shown++ >= 15) break;
            String mark = chosen.averageCount > 0
                    ? (s.warmOutlier ? "  ↑ retirada (alta)" : s.coldOutlier ? "  ↓ retirada (baja)" : "  · en la media")
                    : s == chosen ? "  ← ELEGIDA"
                    : s.warmOutlier ? "  ↑ retirada (alta)"
                    : s.coldOutlier ? "  ↓ retirada (baja)" : "";
            b.append(String.format(l, "\n%5.0f m   %5.1f °C%s\n          ID %s", s.distanceM, s.temp, mark, s.id));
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
        return query(c, lat, lon, d, true, MAX_AGE_S);
    }

    private static List<Station> query(Context c, double lat, double lon, double d, boolean filter, long maxAge) throws Exception {
        String url = PUBLIC_URL
                + "?lat_ne=" + fmt(lat + d) + "&lon_ne=" + fmt(lon + d)
                + "&lat_sw=" + fmt(lat - d) + "&lon_sw=" + fmt(lon - d)
                + "&required_data=temperature&filter=" + filter;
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
                if (ts == 0 || now - ts > maxAge) continue;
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
                StringBuilder mods = new StringBuilder();
                for (Iterator<String> mk = measures.keys(); mk.hasNext(); ) mods.append(mk.next().toLowerCase(Locale.ROOT)).append(' ');
                s.modules = mods.toString();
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
    private static final java.util.Map<String, Object[]> extraCache = new java.util.HashMap<>();

    /** Igual que nearestWithUncached, pero guardando el resultado 30 min (salvo que te muevas más de 2 km). */
    public static Station nearestWith(Context c, double lat, double lon, String kind) throws Exception {
        return nearestWith(c, lat, lon, kind, null);
    }

    /** Igual, sin contar la estación {@code excludeId} (p. ej. la elegida, si su barómetro falla). */
    public static Station nearestWith(Context c, double lat, double lon, String kind, String excludeId) throws Exception {
        String key = kind + "|" + (excludeId == null ? "" : excludeId);
        synchronized (extraCache) {
            Object[] e = extraCache.get(key);
            if (e != null && System.currentTimeMillis() - (Long) e[1] < 30 * 60_000L) {
                float[] d = new float[1];
                Location.distanceBetween(lat, lon, (Double) e[2], (Double) e[3], d);
                if (d[0] < 2000) return e[0] == null ? null : ((Station) e[0]).copy();
            }
        }
        Station s = nearestWithUncached(c, lat, lon, kind, excludeId);
        synchronized (extraCache) {
            extraCache.put(key, new Object[]{s == null ? null : s.copy(), System.currentTimeMillis(), lat, lon});
        }
        return s;
    }

    private static Station nearestWithUncached(Context c, double lat, double lon, String kind, String excludeId) throws Exception {
        double[] deltas = {0.05}; // una sola consulta (~5 km): no ampliar la zona con más peticiones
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
                if (excludeId != null && !excludeId.isEmpty() && excludeId.equals(st.optString("_id", ""))) continue;
                long ts = "wind".equals(kind) ? windTs(measures) : "rain".equals(kind) ? rainTs(measures) : 0;
                if (ts > 0 && now - ts > MAX_AGE_S) continue; // dato viejo
                boolean has = "wind".equals(kind) ? !Double.isNaN(cand.windStrength)
                        : "pressure".equals(kind) ? !Double.isNaN(cand.pressure) && cand.pressure > 950 && cand.pressure < 1060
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

    /** Se mantiene por compatibilidad: ya no hay pausas ni caché que reiniciar. */
    static void resetThrottle() {}

    /** Igual que en la primera versión: petición directa y, si el token ha caducado, renovarlo y repetir. */
    private static String fetch(Context c, String url) throws Exception {
        try {
            return get(url, accessToken(c, false));
        } catch (ApiException e) {
            if (e.httpCode == 401 || e.httpCode == 403) return get(url, accessToken(c, true)); // token caducado
            if (e.httpCode >= 500) {
                // Fallo pasajero de Netatmo (su servidor interno no contestó): esperar 20 s y repetir una vez.
                Thread.sleep(20_000L);
                return get(url, accessToken(c, false));
            }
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
    /** ¿Este refresh token ya se usó (Netatmo lo ha sustituido por otro)? */
    static boolean isUsedRefresh(Context c, String rt) {
        if (rt == null || rt.isEmpty()) return false;
        for (String u : c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("used_refresh", "").split("\n"))
            if (u.equals(rt)) return true;
        return false;
    }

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
        String newRt = j.optString("refresh_token", rt);
        // Netatmo rota el refresh token: hay que guardar el nuevo siempre y recordar el anterior
        // como gastado, para no volver a usarlo nunca (Netatmo lo rechaza).
        String used = p.getString("used_refresh", "");
        if (!newRt.equals(rt)) {
            used = rt + "\n" + used;
            if (used.length() > 4000) used = used.substring(0, 4000);
        }
        p.edit()
                .putString("access_token", newAt)
                .putString("refresh_token", newRt)
                .putString("used_refresh", used)
                .putLong("expires_at", System.currentTimeMillis() + j.optLong("expires_in", 10800) * 1000)
                .apply();
        return newAt;
    }

    // --- Cola única: nunca dos peticiones a Netatmo a la vez y al menos 5 s entre una y otra ---
    private static final Object NET_LOCK = new Object();
    private static long lastRequestAt = 0;
    private static final long REQUEST_GAP_MS = 5_000L;

    private static String send(HttpURLConnection con) throws Exception {
        synchronized (NET_LOCK) {
            long wait = lastRequestAt + REQUEST_GAP_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            try {
                return read(con);
            } finally {
                lastRequestAt = System.currentTimeMillis();
            }
        }
    }

    private static String get(String url, String token) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(60000); // Netatmo a veces tarda en responder
        con.setRequestProperty("Authorization", "Bearer " + token);
        return send(con);
    }

    private static String post(String url, String form) throws Exception {
        synchronized (NET_LOCK) { // la petición del token también va por la cola
            long wait = lastRequestAt + REQUEST_GAP_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            try {
                con.setConnectTimeout(15000);
                con.setReadTimeout(60000); // Netatmo a veces tarda en responder
                con.setRequestMethod("POST");
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
                try (OutputStream os = con.getOutputStream()) {
                    os.write(form.getBytes(StandardCharsets.UTF_8));
                }
                return read(con);
            } finally {
                lastRequestAt = System.currentTimeMillis();
            }
        }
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
                // Indicar qué petición ha fallado: el token o la de estaciones (getpublicdata).
                String path = con.getURL().getPath();
                String what = path.contains("oauth2") ? "token" : path.contains("getpublicdata") ? "estaciones" : path;
                String msg = "Netatmo (" + what + ") HTTP " + code;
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
