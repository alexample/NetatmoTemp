package com.tempcercana;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Avisos meteorológicos de AEMET para una zona, leídos del feed público de MeteoAlarm (sin clave).
 * Zona por defecto: ES219 «Metropolitana y Henares» (Alcorcón).
 */
final class Alerts {
    private Alerts() {}

    static final String FEED = "https://feeds.meteoalarm.org/feeds/meteoalarm-legacy-atom-spain";
    static final String DEFAULT_ZONE = "ES219";

    static final class Alert {
        String id = "", zone = "", event = "", headline = "", description = "", instruction = "", capUrl = "";
        int level;          // 1 verde, 2 amarillo, 3 naranja, 4 rojo
        int type;           // tipo MeteoAlarm (1 viento, 2 nieve, 3 tormentas, 4 niebla, 5 calor, 6 frío, 7 costeros, 8 incendios, 10 lluvia…)
        long onset, expires;

        String levelName() { return level >= 4 ? "rojo" : level == 3 ? "naranja" : level == 2 ? "amarillo" : "verde"; }
        String levelEmoji() { return level >= 4 ? "🔴" : level == 3 ? "🟠" : level == 2 ? "🟡" : "🟢"; }
        int color() { return level >= 4 ? 0xFFE5322D : level == 3 ? 0xFFFF8A1F : level == 2 ? 0xFFFFD21F : 0xFF3DDC84; }
        String typeName() { return Alerts.typeName(type); }
        String typeEmoji() { return Alerts.typeEmoji(type); }
    }

    static String typeName(int t) {
        switch (t) {
            case 1: return "viento";
            case 2: return "nieve y hielo";
            case 3: return "tormentas";
            case 4: return "nieblas";
            case 5: return "temperaturas máximas";
            case 6: return "temperaturas mínimas";
            case 7: return "fenómenos costeros";
            case 8: return "riesgo de incendios";
            case 9: return "aludes";
            case 10: return "lluvias";
            case 12: case 13: return "inundaciones";
            default: return "fenómenos meteorológicos";
        }
    }

    static String typeEmoji(int t) {
        switch (t) {
            case 1: return "💨";
            case 2: return "❄️";
            case 3: return "⛈️";
            case 4: return "🌫️";
            case 5: return "🥵";
            case 6: return "🥶";
            case 7: return "🌊";
            case 8: return "🔥";
            case 9: return "🏔️";
            case 10: return "🌧️";
            case 12: case 13: return "🌊";
            default: return "⚠️";
        }
    }

    /** Tipo a partir del texto en inglés del feed ("Yellow Wind Warning…"). */
    private static int typeFromTitle(String t) {
        String s = t.toLowerCase(Locale.ROOT);
        if (s.contains("wind")) return 1;
        if (s.contains("snow") || s.contains("ice")) return 2;
        if (s.contains("thunder")) return 3;
        if (s.contains("fog")) return 4;
        if (s.contains("high-temp") || s.contains("high temp") || s.contains("heat")) return 5;
        if (s.contains("low-temp") || s.contains("low temp") || s.contains("cold")) return 6;
        if (s.contains("coast")) return 7;
        if (s.contains("fire")) return 8;
        if (s.contains("avalanche")) return 9;
        if (s.contains("flood")) return 12;
        if (s.contains("rain")) return 10;
        return 0;
    }

    private static int levelFromTitle(String t) {
        String s = t.toLowerCase(Locale.ROOT);
        if (s.startsWith("red")) return 4;
        if (s.startsWith("orange")) return 3;
        if (s.startsWith("yellow")) return 2;
        return 1;
    }

    /** Avisos en vigor o próximos (amarillo o superior) para la zona. */
    static List<Alert> fetch(Context c, String zone) throws Exception {
        SharedPreferences p = c.getSharedPreferences(NetatmoClient.PREFS, Context.MODE_PRIVATE);
        String xml = get(FEED, p, new java.io.File(c.getCacheDir(), "alert_feed.xml"));
        List<Alert> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        Matcher em = Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL).matcher(xml);
        while (em.find()) {
            String e = em.group(1);
            if (!e.contains(">" + zone + "<")) continue;
            String status = tag(e, "cap:status"), msg = tag(e, "cap:message_type");
            if (!status.isEmpty() && !"Actual".equalsIgnoreCase(status)) continue;
            if ("Cancel".equalsIgnoreCase(msg)) continue;
            Alert a = new Alert();
            a.zone = tag(e, "cap:areaDesc");
            a.id = tag(e, "cap:identifier");
            String title = tag(e, "title");
            a.level = levelFromTitle(title);
            a.type = typeFromTitle(title);
            a.event = tag(e, "cap:event");
            a.onset = time(tag(e, "cap:onset"));
            if (a.onset == 0) a.onset = time(tag(e, "cap:effective"));
            a.expires = time(tag(e, "cap:expires"));
            Matcher lm = Pattern.compile("<link[^>]*type=\"application/cap\\+xml\"[^>]*href=\"([^\"]+)\"|<link[^>]*href=\"([^\"]+)\"[^>]*type=\"application/cap\\+xml\"").matcher(e);
            if (lm.find()) a.capUrl = (lm.group(1) != null ? lm.group(1) : lm.group(2)).replace("&amp;", "&");
            if (a.level < 2) continue;                          // verde: sin aviso
            if (a.expires > 0 && a.expires < now) continue;     // ya pasado
            out.add(a);
        }
        // Texto en español del propio aviso (CAP de AEMET).
        for (Alert a : out) {
            if (a.capUrl.isEmpty()) continue;
            try { detail(a); } catch (Exception ignored) {}
        }
        out.sort((x, y) -> x.level != y.level ? y.level - x.level : Long.compare(x.onset, y.onset));
        return out;
    }

    private static void detail(Alert a) throws Exception {
        String cap = get(a.capUrl, null, null);
        Matcher im = Pattern.compile("<(?:\\w+:)?info>(.*?)</(?:\\w+:)?info>", Pattern.DOTALL).matcher(cap);
        String es = null;
        while (im.find()) {
            String info = im.group(1);
            if (tag(info, "language").toLowerCase(Locale.ROOT).startsWith("es")) { es = info; break; }
            if (es == null) es = info;
        }
        if (es == null) return;
        String h = tag(es, "headline"), d = tag(es, "description"), ins = tag(es, "instruction"), ev = tag(es, "event");
        if (!h.isEmpty()) a.headline = h;
        if (!d.isEmpty()) a.description = d;
        if (!ins.isEmpty()) a.instruction = ins;
        if (!ev.isEmpty()) a.event = ev;
        Matcher pm = Pattern.compile("<(?:\\w+:)?valueName>\\s*awareness_(level|type)\\s*</(?:\\w+:)?valueName>\\s*<(?:\\w+:)?value>\\s*(\\d+)",
                Pattern.DOTALL).matcher(es);
        while (pm.find()) {
            int v = Integer.parseInt(pm.group(2));
            if ("level".equals(pm.group(1))) a.level = Math.max(a.level, v); else a.type = v;
        }
    }

    private static String tag(String s, String name) {
        Matcher m = Pattern.compile("<(?:\\w+:)?" + Pattern.quote(name.contains(":") ? name.substring(name.indexOf(':') + 1) : name)
                + "(?:\\s[^>]*)?>(.*?)</(?:\\w+:)?" + Pattern.quote(name.contains(":") ? name.substring(name.indexOf(':') + 1) : name) + ">",
                Pattern.DOTALL).matcher(s);
        if (!m.find()) return "";
        return m.group(1).replace("<![CDATA[", "").replace("]]>", "").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").trim();
    }

    private static long time(String iso) {
        if (iso == null || iso.isEmpty()) return 0;
        try { return OffsetDateTime.parse(iso).toInstant().toEpochMilli(); } catch (Exception e) { return 0; }
    }

    /** GET; el feed (~0,5 MB) con caché condicional (ETag) en un fichero para no bajarlo entero si no ha cambiado. */
    private static String get(String url, SharedPreferences p, java.io.File cache) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(40000);
        con.setRequestProperty("User-Agent", "NetatmoTemp/2 (Android; app personal)");
        String etag = p == null || cache == null || !cache.exists() ? "" : p.getString("alert_etag", "");
        if (!etag.isEmpty()) con.setRequestProperty("If-None-Match", etag);
        try {
            int code = con.getResponseCode();
            if (code == 304 && cache != null && cache.exists()) {
                return new String(java.nio.file.Files.readAllBytes(cache.toPath()), "UTF-8");
            }
            if (code != 200) throw new Exception("HTTP " + code + " de " + new URL(url).getHost());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            if (p != null && cache != null) {
                String et = con.getHeaderField("ETag");
                if (et != null) {
                    try (java.io.FileOutputStream os = new java.io.FileOutputStream(cache)) { bos.writeTo(os); }
                    p.edit().putString("alert_etag", et).apply();
                } else p.edit().remove("alert_etag").apply();
            }
            return bos.toString("UTF-8");
        } finally {
            con.disconnect();
        }
    }

    /** "Hoy 10:00 – 19:59", "sáb 20 08:00 – dom 21 23:59"… */
    static String when(Alert a) {
        java.util.Calendar now = java.util.Calendar.getInstance();
        return fmt(a.onset, now) + " – " + fmt(a.expires, now);
    }

    private static String fmt(long ms, java.util.Calendar now) {
        if (ms <= 0) return "?";
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        Locale es = new Locale("es", "ES");
        String hm = new java.text.SimpleDateFormat("HH:mm", es).format(c.getTime());
        if (c.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)) {
            int d = c.get(java.util.Calendar.DAY_OF_YEAR) - now.get(java.util.Calendar.DAY_OF_YEAR);
            if (d == 0) return "hoy " + hm;
            if (d == 1) return "mañana " + hm;
        }
        return new java.text.SimpleDateFormat("EEE d", es).format(c.getTime()) + " " + hm;
    }
}
