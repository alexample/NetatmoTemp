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
        public int[] codes;       // estado del cielo de cada hora (código WMO)
        public boolean[] days;    // si esa hora es de día
        public long fetchedAt;
        public double lat, lon;
        // Tiempo actual de Open-Meteo, para cuando la estación no mide viento o lluvia.
        public double curPrecip = Double.NaN;    // mm en la última hora
        public double curWind = Double.NaN;      // km/h
        public double curWindDir = Double.NaN;   // grados
        public double curGust = Double.NaN;      // km/h
        public double curTemp = Double.NaN;      // °C (estimación del modelo, no una estación)
        public double curHum = Double.NaN;       // %
        public double curPres = Double.NaN;      // hPa (nivel del mar)
        public double rainToday = Double.NaN;    // mm desde las 00:00 (modelo)
        // Previsión por días (hasta 7): fecha "aaaa-mm-dd", estado, máx/mín, prob. y mm de lluvia.
        public String[] dDates;
        public int[] dCodes, dProbs;
        public double[] dMax, dMin, dRain;
    }

    public static Forecast fetch(double lat, double lon) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,weather_code,is_day,precipitation,wind_speed_10m,wind_direction_10m,wind_gusts_10m,pressure_msl&hourly=temperature_2m,precipitation_probability,weather_code,is_day"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum"
                        + "&forecast_hours=25&forecast_days=7&timezone=auto", lat, lon);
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
            f.curPres = cur.optDouble("pressure_msl", Double.NaN);

            JSONObject h = j.getJSONObject("hourly");
            JSONArray time = h.getJSONArray("time");
            JSONArray t = h.getJSONArray("temperature_2m");
            JSONArray p = h.optJSONArray("precipitation_probability");
            int n = Math.min(time.length(), t.length());
            f.hours = new int[n];
            f.temps = new double[n];
            f.probs = new int[n];
            f.codes = new int[n];
            f.days = new boolean[n];
            JSONArray wc = h.optJSONArray("weather_code"), dy = h.optJSONArray("is_day");
            for (int i = 0; i < n; i++) {
                String ts = time.getString(i); // "2026-12-07T01:00"
                f.hours[i] = Integer.parseInt(ts.substring(11, 13));
                f.temps[i] = t.optDouble(i, Double.NaN);
                f.probs[i] = p == null || p.isNull(i) ? 0 : p.optInt(i, 0);
                f.codes[i] = wc == null || wc.isNull(i) ? -1 : wc.optInt(i, -1);
                f.days[i] = dy == null || dy.optInt(i, 1) == 1;
            }
            JSONObject dl = j.optJSONObject("daily");
            if (dl != null && dl.optJSONArray("time") != null) {
                JSONArray dt = dl.getJSONArray("time");
                int m = dt.length();
                f.dDates = new String[m];
                f.dCodes = new int[m];
                f.dProbs = new int[m];
                f.dMax = new double[m];
                f.dMin = new double[m];
                f.dRain = new double[m];
                JSONArray a1 = dl.optJSONArray("weather_code"), a2 = dl.optJSONArray("temperature_2m_max"),
                        a3 = dl.optJSONArray("temperature_2m_min"), a4 = dl.optJSONArray("precipitation_probability_max"),
                        a5 = dl.optJSONArray("precipitation_sum");
                for (int i = 0; i < m; i++) {
                    f.dDates[i] = dt.optString(i, "");
                    f.dCodes[i] = a1 == null || a1.isNull(i) ? -1 : a1.optInt(i, -1);
                    f.dMax[i] = a2 == null || a2.isNull(i) ? Double.NaN : a2.optDouble(i);
                    f.dMin[i] = a3 == null || a3.isNull(i) ? Double.NaN : a3.optDouble(i);
                    f.dProbs[i] = a4 == null || a4.isNull(i) ? 0 : a4.optInt(i, 0);
                    f.dRain[i] = a5 == null || a5.isNull(i) ? 0 : a5.optDouble(i, 0);
                }
            }
            f.fetchedAt = System.currentTimeMillis();
            f.lat = lat;
            f.lon = lon;
            return f;
        } finally {
            con.disconnect();
        }
    }

    /** Diferencia de temperatura del modelo entre esta hora y la misma hora de ayer (°C). */
    public static double yesterdayDelta(double lat, double lon) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&hourly=temperature_2m&past_hours=24&forecast_hours=1&timezone=auto", lat, lon);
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
            JSONArray t = new JSONObject(bos.toString("UTF-8")).getJSONObject("hourly").getJSONArray("temperature_2m");
            if (t.length() < 25) return Double.NaN;
            return t.getDouble(t.length() - 1) - t.getDouble(t.length() - 25);
        } finally {
            con.disconnect();
        }
    }

    /** Lluvia de hoy desde las 00:00 hasta ahora (mm, modelo de Open-Meteo). */
    public static double rainTodaySoFar(double lat, double lon) throws Exception {
        String url = String.format(Locale.US, "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                + "&hourly=precipitation&past_hours=24&forecast_hours=1&timezone=Europe%%2FMadrid", lat, lon);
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
            JSONObject hh = new JSONObject(bos.toString("UTF-8")).getJSONObject("hourly");
            JSONArray ht = hh.getJSONArray("time"), hp = hh.getJSONArray("precipitation");
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
            double sum = 0;
            for (int i = 0; i < ht.length(); i++) if (ht.getString(i).startsWith(today) && !hp.isNull(i)) sum += hp.getDouble(i);
            return sum;
        } finally {
            con.disconnect();
        }
    }

    /** Lluvia diaria (mm) del modelo entre dos fechas "yyyy-MM-dd" (para completar el histórico de la estación). */
    public static java.util.Map<String, Double> dailyPrecip(double lat, double lon, String from, String to) throws Exception {
        String url = String.format(Locale.US,
                "https://historical-forecast-api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&daily=precipitation_sum&timezone=Europe%%2FMadrid&start_date=%s&end_date=%s", lat, lon, from, to);
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        try {
            if (con.getResponseCode() != 200) throw new Exception("Open-Meteo HTTP " + con.getResponseCode());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            JSONObject d = new JSONObject(bos.toString("UTF-8")).getJSONObject("daily");
            JSONArray t = d.getJSONArray("time"), v = d.getJSONArray("precipitation_sum");
            java.util.Map<String, Double> out = new java.util.HashMap<>();
            for (int i = 0; i < t.length(); i++) if (!v.isNull(i)) out.put(t.getString(i), v.getDouble(i));
            return out;
        } finally {
            con.disconnect();
        }
    }

    /** Descripción en español del código WMO. */
    public static String describe(int code) {
        if (code == 0) return "Despejado";
        if (code == 1) return "Poco nuboso";
        if (code == 2) return "Parcialmente nublado";
        if (code == 3) return "Cubierto";
        if (code == 45 || code == 48) return "Niebla";
        if (code >= 51 && code <= 55) return "Llovizna";
        if (code == 56 || code == 57) return "Llovizna helada";
        if (code == 61) return "Lluvia débil";
        if (code == 63) return "Lluvia";
        if (code == 65) return "Lluvia fuerte";
        if (code == 66 || code == 67) return "Lluvia helada";
        if (code >= 71 && code <= 75) return "Nieve";
        if (code == 77) return "Granizo fino";
        if (code >= 80 && code <= 82) return "Chubascos";
        if (code == 85 || code == 86) return "Chubascos de nieve";
        if (code == 95) return "Tormenta";
        if (code == 96 || code == 99) return "Tormenta con granizo";
        return "";
    }

    /** Emoji del estado del cielo. */
    public static String emoji(int code, boolean day) {
        if (code == 0) return day ? "☀️" : "🌙";
        if (code == 1 || code == 2) return day ? "⛅" : "☁️";
        if (code == 3) return "☁️";
        if (code == 45 || code == 48) return "🌫️";
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return "🌧️";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "🌨️";
        if (code >= 95) return "⛈️";
        return "";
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
