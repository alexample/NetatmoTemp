package com.tempcercana;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Estado del cielo y previsión por horas de Open-Meteo (gratuito, sin registro).
 * Netatmo solo da mediciones, no el tiempo que hace ni previsiones.
 */
public class WeatherClient {

    public static class Forecast {
        public int code;          // código WMO del tiempo actual
        public boolean day;       // de día o de noche
        public int[] hours;       // hora local de cada punto
        public double[] temps;    // °C
        public int[] probs;       // probabilidad de lluvia, %
        public long fetchedAt;
        public double lat, lon;
        // Tiempo actual de Open-Meteo, para cuando la estación no mide viento o lluvia.
        public double curPrecip = Double.NaN;    // mm en la última hora
        public double curWind = Double.NaN;      // km/h
        public double curWindDir = Double.NaN;   // grados
        public double curGust = Double.NaN;      // km/h
        public double curTemp = Double.NaN;      // °C (estimación del modelo, no una estación)
        public double curHum = Double.NaN;       // %
    }

    public static Forecast fetch(double lat, double lon) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,weather_code,is_day,precipitation,wind_speed_10m,wind_direction_10m,wind_gusts_10m&hourly=temperature_2m,precipitation_probability"
                        + "&forecast_hours=12&timezone=auto", lat, lon);
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        try {
            if (con.getResponseCode() != 200) throw new Exception("Open-Meteo HTTP " + con.getResponseCode());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            JSONObject j = new JSONObject(bos.toString("UTF-8"));
            Forecast f = new Forecast();
            JSONObject cur = j.getJSONObject("current");
            f.code = cur.optInt("weather_code", -1);
            f.day = cur.optInt("is_day", 1) == 1;
            f.curPrecip = cur.optDouble("precipitation", Double.NaN);
            f.curWind = cur.optDouble("wind_speed_10m", Double.NaN);
            f.curWindDir = cur.optDouble("wind_direction_10m", Double.NaN);
            f.curGust = cur.optDouble("wind_gusts_10m", Double.NaN);
            f.curTemp = cur.optDouble("temperature_2m", Double.NaN);
            f.curHum = cur.optDouble("relative_humidity_2m", Double.NaN);
            JSONObject h = j.getJSONObject("hourly");
            JSONArray time = h.getJSONArray("time");
            JSONArray t = h.getJSONArray("temperature_2m");
            JSONArray p = h.optJSONArray("precipitation_probability");
            int n = Math.min(time.length(), t.length());
            f.hours = new int[n];
            f.temps = new double[n];
            f.probs = new int[n];
            for (int i = 0; i < n; i++) {
                String ts = time.getString(i); // "2026-12-07T01:00"
                f.hours[i] = Integer.parseInt(ts.substring(11, 13));
                f.temps[i] = t.optDouble(i, Double.NaN);
                f.probs[i] = p == null || p.isNull(i) ? 0 : p.optInt(i, 0);
            }
            f.fetchedAt = System.currentTimeMillis();
            f.lat = lat;
            f.lon = lon;
            return f;
        } finally {
            con.disconnect();
        }
    }

    /** Icono según el código WMO. */
    public static String icon(int code, boolean day) {
        if (code == 0) return day ? "clear_d" : "clear_n";
        if (code == 1 || code == 2) return day ? "partly_d" : "partly_n";
        if (code == 3) return "cloud";
        if (code == 45 || code == 48) return "fog";
        if (code >= 51 && code <= 57) return "drizzle";
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return "rain";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "snow";
        if (code >= 95) return "storm";
        return null;
    }
}
