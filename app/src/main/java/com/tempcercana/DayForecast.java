package com.tempcercana;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Previsión en texto del día (Open-Meteo) para un tuit: por la mañana, el día entero; por la tarde,
 * lo que queda de tarde y noche; a última hora, el día siguiente. Siempre ≤ 280 caracteres de X.
 */
final class DayForecast {
    private DayForecast() {}

    static final class H {
        int hour, code, prob;
        double temp, rain, wind, gust, windDir;
        String date;
    }

    static List<H> fetch(double lat, double lon) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,wind_direction_10m"
                        + "&forecast_days=2&timezone=Europe%%2FMadrid", lat, lon);
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        try {
            if (con.getResponseCode() != 200) throw new Exception("Open-Meteo HTTP " + con.getResponseCode());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            JSONObject h = new JSONObject(bos.toString("UTF-8")).getJSONObject("hourly");
            JSONArray t = h.getJSONArray("time");
            List<H> out = new ArrayList<>();
            for (int i = 0; i < t.length(); i++) {
                H x = new H();
                String ts = t.getString(i); // 2026-12-17T15:00
                x.date = ts.substring(0, 10);
                x.hour = Integer.parseInt(ts.substring(11, 13));
                x.temp = h.getJSONArray("temperature_2m").optDouble(i, Double.NaN);
                x.prob = h.getJSONArray("precipitation_probability").optInt(i, 0);
                x.rain = h.getJSONArray("precipitation").optDouble(i, 0);
                x.code = h.getJSONArray("weather_code").optInt(i, 0);
                x.wind = h.getJSONArray("wind_speed_10m").optDouble(i, Double.NaN);
                x.gust = h.getJSONArray("wind_gusts_10m").optDouble(i, Double.NaN);
                x.windDir = h.getJSONArray("wind_direction_10m").optDouble(i, Double.NaN);
                out.add(x);
            }
            return out;
        } finally {
            con.disconnect();
        }
    }

    private static final String[] PERIOD = {"madrugada", "mañana", "tarde", "noche"};

    private static int period(int hour) {
        return hour < 7 ? 0 : hour < 13 ? 1 : hour < 20 ? 2 : 3;
    }

    /** Gravedad para elegir el estado que manda en un tramo (lluvia > niebla > nubes > sol). */
    private static int weight(int c) {
        if (c >= 95) return 9;
        if (c >= 71 && c <= 77 || c == 85 || c == 86) return 8;
        if (c >= 51) return 7;
        if (c == 45 || c == 48) return 6;
        return c; // 0 despejado … 3 cubierto
    }

    private static String sky(int c) {
        switch (c) {
            case 0: return "despejado";
            case 1: return "poco nuboso";
            case 2: return "intervalos nubosos";
            case 3: return "cubierto";
            case 45: case 48: return "niebla";
            default:
                if (c >= 95) return "tormentas";
                if (c >= 71 && c <= 77 || c == 85 || c == 86) return "nieve";
                if (c >= 80) return "chubascos";
                if (c >= 61) return "lluvia";
                return "llovizna";
        }
    }

    private static String compass(double deg) {
        if (Double.isNaN(deg)) return "";
        String[] d = {"N", "NE", "E", "SE", "S", "SO", "O", "NO"};
        return d[(int) Math.round(((deg % 360) + 360) % 360 / 45.0) % 8];
    }

    /**
     * @param place etiqueta del lugar (p. ej. "#Alcorcón")
     * @return texto ≤ 280 (contando como X: emojis y símbolos valen 2)
     */
    static String text(List<H> all, String place) {
        return text(all, place, Calendar.getInstance());
    }

    static String text(List<H> all, String place, Calendar now) {
        int hNow = now.get(Calendar.HOUR_OF_DAY);
        String today = String.format(Locale.US, "%04d-%02d-%02d", now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH));
        boolean tomorrow = hNow >= 20;
        Calendar d = (Calendar) now.clone();
        if (tomorrow) d.add(Calendar.DAY_OF_MONTH, 1);
        String day = String.format(Locale.US, "%04d-%02d-%02d", d.get(Calendar.YEAR), d.get(Calendar.MONTH) + 1, d.get(Calendar.DAY_OF_MONTH));
        List<H> hs = new ArrayList<>();
        for (H x : all) {
            if (!x.date.equals(day)) continue;
            if (!tomorrow && day.equals(today) && x.hour < hNow) continue; // solo lo que queda de hoy
            hs.add(x);
        }
        if (hs.isEmpty()) return null;

        Locale es = new Locale("es", "ES");
        String dayName = new java.text.SimpleDateFormat("EEEE d", es).format(d.getTime());
        String title;
        if (tomorrow) title = "Previsión para mañana, " + dayName;
        else if (hNow < 12) title = "Previsión para hoy, " + dayName;
        else title = "Previsión para lo que queda de " + (hNow < 20 ? "tarde y noche" : "noche");

        // Cielo por tramos (madrugada, mañana, tarde, noche), juntando los que coinciden.
        int[] best = {-1, -1, -1, -1};
        boolean[] has = new boolean[4];
        for (H x : hs) {
            int p = period(x.hour);
            has[p] = true;
            if (best[p] < 0 || weight(x.code) > weight(best[p])) best[p] = x.code;
        }
        List<String> segSky = new ArrayList<>(), segName = new ArrayList<>();
        for (int p = 0; p < 4; p++) {
            if (!has[p]) continue;
            if (p == 0 && (has[1] || has[2] || has[3])) continue; // la madrugada solo si es lo único que queda
            String s = sky(best[p]);
            int last = segSky.size() - 1;
            if (last >= 0 && segSky.get(last).equals(s)) segName.set(last, segName.get(last) + " y la " + PERIOD[p]);
            else { segSky.add(s); segName.add("la " + PERIOD[p]); }
        }
        StringBuilder cielo = new StringBuilder();
        if (segSky.size() == 1) {
            cielo.append(cap(segSky.get(0))).append(hs.size() >= 16 ? " todo el día" : " por " + segName.get(0));
        } else {
            for (int i = 0; i < segSky.size(); i++) {
                if (i > 0) cielo.append(i == segSky.size() - 1 ? " y " : ", ");
                cielo.append(i == 0 ? cap(segSky.get(i)) : segSky.get(i)).append(" por ").append(segName.get(i));
            }
        }
        cielo.append(".");

        // Temperaturas.
        H mx = hs.get(0), mn = hs.get(0);
        for (H x : hs) {
            if (x.temp > mx.temp) mx = x;
            if (x.temp < mn.temp) mn = x;
        }
        String temps = String.format(es, "🌡️ Máx. %d° hacia las %dh, mín. %d°", Math.round(mx.temp) + 0, mx.hour, Math.round(mn.temp) + 0);

        // Lluvia.
        int pMax = 0, pHour = 0;
        double rainSum = 0;
        for (H x : hs) {
            rainSum += x.rain;
            if (x.prob > pMax) { pMax = x.prob; pHour = x.hour; }
        }
        String lluvia = pMax < 25 && rainSum < 0.2 ? "☂️ Sin lluvia prevista"
                : String.format(es, "🌧️ Lluvia: hasta %d%% de probabilidad (%s)%s", pMax, PERIOD[period(pHour)],
                rainSum >= 0.2 ? String.format(es, ", unos %.1f mm", rainSum) : "");

        // Viento.
        H wMax = hs.get(0);
        double dirSum = 0;
        int n = 0;
        for (H x : hs) {
            if (!Double.isNaN(x.gust) && (Double.isNaN(wMax.gust) || x.gust > wMax.gust)) wMax = x;
            if (!Double.isNaN(x.windDir)) { dirSum += x.windDir; n++; }
        }
        double avgWind = 0;
        int nw = 0;
        for (H x : hs) if (!Double.isNaN(x.wind)) { avgWind += x.wind; nw++; }
        avgWind = nw > 0 ? avgWind / nw : Double.NaN;
        String fuerza = Double.isNaN(avgWind) ? "" : avgWind < 12 ? "flojo" : avgWind < 30 ? "moderado" : "fuerte";
        String viento = fuerza.isEmpty() ? "" : "💨 Viento " + fuerza + (Double.isNaN(wMax.windDir) ? "" : " del " + compass(wMax.windDir))
                + (!Double.isNaN(wMax.gust) && wMax.gust >= 30 ? String.format(es, ", rachas de %.0f km/h", wMax.gust) : "");

        // Avisos sencillos.
        String aviso = "";
        if (mn.temp <= 0) aviso = "❄️ Ojo: heladas";
        else if (mx.temp >= 36) aviso = "🥵 Ojo: mucho calor";
        else if (!Double.isNaN(wMax.gust) && wMax.gust >= 60) aviso = "⚠️ Ojo: rachas muy fuertes";

        String icon = WeatherClient.emoji(mx.code, true);
        String head = icon + " " + title + (place == null || place.isEmpty() ? "" : " en " + place) + ":";
        String[] parts = {head, cielo.toString(), temps, lluvia, viento, aviso, "#tiempo"};
        // Si no cabe: fuera el hashtag, el aviso, el viento.
        int[] drop = {6, 5, 4};
        for (int k = 0; k <= drop.length; k++) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                boolean skip = parts[i].isEmpty();
                for (int j = 0; j < k; j++) if (drop[j] == i) skip = true;
                if (skip) continue;
                if (b.length() > 0) b.append(i == 1 ? " " : "\n");
                b.append(parts[i]);
            }
            if (xLength(b.toString()) <= 280) return b.toString();
        }
        return head + " " + cielo;
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static int xLength(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            n += cp > 0x2000 ? 2 : 1;
            i += Character.charCount(cp);
        }
        return n;
    }
}
