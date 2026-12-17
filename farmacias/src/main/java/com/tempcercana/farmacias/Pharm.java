package com.tempcercana.farmacias;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Farmacias de guardia del buscador del Colegio Oficial de Farmacéuticos de Madrid (COFM).
 * Versión de prueba: si Cloudflare bloquea la consulta se informa (no se intenta saltar);
 * el HTML recibido se puede guardar para ajustar la lectura.
 */
final class Pharm {
    private Pharm() {}

    static final String PREFS = "farmacias";
    static final String BASE = "https://www.cofm.es/es/tratarAplicacionFarmacia.do?esGuardia=1&poblacion=%s&paginaActual=%d";

    static final class Item {
        String name = "", address = "", town = "", phone = "", hours = "";
        double lat = Double.NaN, lon = Double.NaN;
        float distM = Float.NaN;
        boolean h24, guardNow;
        java.time.LocalDateTime from, to;
    }

    static final class Page {
        int code;
        String body = "";
    }

    /** "Móstoles" → "MOSTOLES" (como lo espera el buscador). */
    static String townParam(String s) {
        String n = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    static Page fetch(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(30000);
        con.setReadTimeout(60000);
        con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36");
        con.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        con.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
        Page p = new Page();
        try {
            p.code = con.getResponseCode();
            InputStream in = p.code >= 400 ? con.getErrorStream() : con.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (in != null) try (InputStream is = in) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            String cs = "UTF-8";
            String ct = con.getContentType();
            if (ct != null && ct.toLowerCase(Locale.ROOT).contains("iso-8859")) cs = "ISO-8859-1";
            p.body = bos.toString(cs);
        } finally {
            con.disconnect();
        }
        return p;
    }

    /** ¿Es la página de comprobación de Cloudflare en vez del buscador? */
    static boolean blocked(Page p) {
        String b = p.body;
        return p.code == 403 || p.code == 503 || b.contains("challenge-platform") || b.contains("cf-chl")
                || b.contains("Just a moment") || b.contains("Un momento") && b.contains("cloudflare");
    }

    /** HTML → líneas de texto (cada bloque en su línea). */
    static List<String> lines(String html) {
        String s = html.replaceAll("(?is)<(script|style|noscript)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</?(p|div|li|tr|td|th|h[1-6]|section|article|ul|ol|table|dt|dd|span class=\"[^\"]*(nombre|direccion|telefono|horario)[^\"]*\")[^>]*>", "\n")
                .replaceAll("<[^>]+>", " ");
        s = unescape(s);
        List<String> out = new ArrayList<>();
        for (String l : s.split("\n")) {
            String t = l.replace('\u00A0', ' ').replaceAll("[ \\t]+", " ").trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static String unescape(String s) {
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&aacute;", "á").replace("&eacute;", "é").replace("&iacute;", "í").replace("&oacute;", "ó").replace("&uacute;", "ú")
                .replace("&Aacute;", "Á").replace("&Eacute;", "É").replace("&Iacute;", "Í").replace("&Oacute;", "Ó").replace("&Uacute;", "Ú")
                .replace("&ntilde;", "ñ").replace("&Ntilde;", "Ñ").replace("&uuml;", "ü").replace("&ordm;", "º").replace("&ordf;", "ª");
        Matcher m = Pattern.compile("&#(\\d+);").matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(new String(Character.toChars(Integer.parseInt(m.group(1))))));
        m.appendTail(b);
        return b.toString();
    }

    private static final Pattern ADDR = Pattern.compile(
            "^(C/|C\\.|Cl\\.?|CL |Calle|Avda\\.?|Avenida|Av\\.|AV |Plaza|Pza\\.?|Pl\\.|Paseo|Pº|P\\.º|Ctra\\.?|Carretera|Camino|Ronda|Travesía|Glorieta|Urb\\.?|Urbanización|Parque|Centro Comercial|C\\.C\\.)\\b.*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PHONE = Pattern.compile("\\b([69]\\d{2})[ .]?(\\d{3})[ .]?(\\d{3})\\b");
    private static final Pattern HOURS = Pattern.compile("(\\d{1,2}[:.h]\\d{2}).{0,6}(\\d{1,2}[:.h]\\d{2})|24 ?h|24 horas", Pattern.CASE_INSENSITIVE);

    /** Lectura aproximada de la lista: dirección (por su forma), nombre en la línea anterior, teléfono y horario cerca. */
    static List<Item> parse(List<String> ls, String town) {
        Map<String, Item> out = new LinkedHashMap<>();
        for (int i = 0; i < ls.size(); i++) {
            String l = ls.get(i);
            if (!ADDR.matcher(l).matches() || l.length() > 120) continue;
            Item it = new Item();
            it.address = l.replaceAll("\\s*-\\s*$", "");
            it.town = town;
            for (int k = i - 1; k >= Math.max(0, i - 3); k--) {
                String c = ls.get(k);
                if (c.length() < 3 || c.length() > 80 || PHONE.matcher(c).find() || ADDR.matcher(c).matches()) continue;
                if (c.matches("(?i).*(guardia|resultado|página|buscar|volver|farmacias encontradas).*") && !c.matches("(?i)^farmacia .*")) continue;
                it.name = c;
                break;
            }
            for (int k = i + 1; k < Math.min(ls.size(), i + 6); k++) {
                String c = ls.get(k);
                if (ADDR.matcher(c).matches()) break;
                Matcher pm = PHONE.matcher(c);
                if (it.phone.isEmpty() && pm.find()) it.phone = pm.group(1) + " " + pm.group(2) + " " + pm.group(3);
                Matcher hm = HOURS.matcher(c);
                if (it.hours.isEmpty() && hm.find()) it.hours = c.length() > 60 ? hm.group() : c;
            }
            String key = it.address.toLowerCase(Locale.ROOT);
            if (!out.containsKey(key)) out.put(key, it);
        }
        return new ArrayList<>(out.values());
    }

    /** Dirección → coordenadas (OpenStreetMap), con caché para no repetir consultas. */
    static void geocode(Context c, Item it) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String q = it.address + ", " + it.town + ", Madrid";
        try {
            JSONObject cache = new JSONObject(p.getString("geo_cache", "{}"));
            if (cache.has(q)) {
                JSONArray a = cache.getJSONArray(q);
                it.lat = a.getDouble(0);
                it.lon = a.getDouble(1);
                return;
            }
            Thread.sleep(1100); // Nominatim: como mucho una consulta por segundo
            String clean = q.replaceAll("(?i)^(C/|Cl\\.?|CL )\\s*", "Calle ").replaceAll("(?i)^Avda\\.?\\s*", "Avenida ");
            Page r = fetchJson("https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=es&q=" + URLEncoder.encode(clean, "UTF-8"));
            JSONArray a = new JSONArray(r.body);
            if (a.length() == 0) return;
            it.lat = a.getJSONObject(0).getDouble("lat");
            it.lon = a.getJSONObject(0).getDouble("lon");
            cache.put(q, new JSONArray().put(it.lat).put(it.lon));
            p.edit().putString("geo_cache", cache.toString()).apply();
        } catch (Exception ignored) {}
    }

    static Page fetchJson(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(30000);
        con.setRequestProperty("User-Agent", "FarmaciasGuardia/0.1 (Android)");
        con.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
        Page p = new Page();
        try {
            p.code = con.getResponseCode();
            if (p.code != 200) throw new Exception("HTTP " + p.code);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            p.body = bos.toString("UTF-8");
        } finally {
            con.disconnect();
        }
        return p;
    }

    static float dist(double aLat, double aLon, double bLat, double bLon) {
        float[] r = new float[1];
        android.location.Location.distanceBetween(aLat, aLon, bLat, bLon, r);
        return r[0];
    }

    static final String API = "https://www.cofm.es/rest/farmacias/es?direccion=";

    /**
     * Todas las farmacias del Colegio (JSON del propio buscador) y, de ellas, las de guardia ahora o en las
     * próximas {@code aheadH} horas (y las de 24 h si se piden).
     */
    static List<Item> onDuty(Context c, double lat, double lon, int radius, java.util.Set<String> towns,
                             int aheadH, boolean with24h, StringBuilder info) throws Exception {
        Page r = fetch(API);
        if (blocked(r)) throw new Exception("El Colegio de Farmacéuticos bloquea la consulta (Cloudflare, HTTP " + r.code + ")");
        if (r.code != 200) throw new Exception("HTTP " + r.code + " del Colegio de Farmacéuticos");
        JSONArray a = new JSONArray(r.body.trim());
        java.time.ZoneId tz = java.time.ZoneId.of("Europe/Madrid");
        java.time.LocalDateTime now = java.time.LocalDateTime.now(tz);
        java.time.LocalDateTime until = now.plusHours(aheadH);
        List<Item> out = new ArrayList<>();
        int guard = 0;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String town = o.optString("poblacion", "");
            if (!towns.isEmpty() && !towns.contains(townParam(town))) continue;
            double la = parseD(o.optString("latitud", "")), lo = parseD(o.optString("longitud", ""));
            if (Double.isNaN(la) || Double.isNaN(lo)) continue;
            boolean h24 = o.optBoolean("servicio24h", false);
            java.time.LocalDateTime[] g = guard(o.optString("horarioGuardia", ""), now, until);
            if (g == null && !(with24h && h24)) continue;
            if (g != null) guard++;
            Item it = new Item();
            it.name = o.optString("identificador", "").trim();
            it.address = o.optString("direccion", "").trim();
            it.town = town.trim();
            it.phone = o.optString("telefono", "").trim();
            it.lat = la;
            it.lon = lo;
            it.h24 = h24;
            if (g != null) {
                it.guardNow = !g[0].isAfter(now);
                it.from = g[0];
                it.to = g[1];
                String d = o.optString("horarioGuardiaDesc", "").trim();
                it.hours = !d.isEmpty() ? d : fmtRange(g[0], g[1], now);
            } else {
                it.guardNow = false;
                it.hours = "24 horas";
            }
            it.distM = dist(lat, lon, la, lo);
            if (it.distM <= radius) out.add(it);
        }
        // Primero las que están de guardia ahora, luego por distancia.
        out.sort((x, y) -> x.guardNow != y.guardNow ? (x.guardNow ? -1 : 1) : Float.compare(x.distM, y.distM));
        info.append(a.length()).append(" farmacias en el Colegio, ").append(guard).append(" de guardia en esos municipios, ")
                .append(out.size()).append(" en el radio");
        return out;
    }

    private static double parseD(String s) {
        try { return Double.parseDouble(s.trim().replace(',', '.')); } catch (Exception e) { return Double.NaN; }
    }

    private static final java.time.format.DateTimeFormatter DT = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd H:mm");

    /**
     * Turno de guardia que coincide con [now, until] ("2026-12-17 09:30-2026-12-18 09:30;…", como en la web del Colegio),
     * o null.
     */
    static java.time.LocalDateTime[] guard(String spec, java.time.LocalDateTime now, java.time.LocalDateTime until) {
        if (spec == null || spec.trim().isEmpty()) return null;
        java.time.LocalDateTime[] best = null;
        for (String part : spec.split(";")) {
            String[] t = part.trim().split("-(?=\\d{4}-\\d{2}-\\d{2}\\s)");
            if (t.length < 2) continue;
            try {
                java.time.LocalDateTime a = java.time.LocalDateTime.parse(t[0].trim().replaceAll("\\s+", " "), DT);
                java.time.LocalDateTime b = java.time.LocalDateTime.parse(t[1].trim().replaceAll("\\s+", " "), DT);
                if (!b.isAfter(a)) b = b.plusDays(1);
                if (b.isAfter(now) && !a.isAfter(until) && (best == null || a.isBefore(best[0])))
                    best = new java.time.LocalDateTime[]{a, b};
            } catch (Exception ignored) {}
        }
        return best;
    }

    private static String fmtRange(java.time.LocalDateTime a, java.time.LocalDateTime b, java.time.LocalDateTime now) {
        java.time.format.DateTimeFormatter hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
        java.time.format.DateTimeFormatter dhm = java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm");
        boolean sameDay = a.toLocalDate().equals(now.toLocalDate());
        return "Guardia " + (sameDay ? a.format(hm) : a.format(dhm)) + " – " + (b.toLocalDate().equals(a.toLocalDate()) ? b.format(hm) : b.format(dhm));
    }

    /** "lat, lon" en el texto. */
    static double[] parseCoords(String txt) {
        if (txt == null) return null;
        Matcher m = Pattern.compile("(-?\\d{1,2}\\.\\d+)\\s*,\\s*(-?\\d{1,3}\\.\\d+)").matcher(txt);
        if (!m.find()) return null;
        return new double[]{Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2))};
    }

    /** Dirección de referencia → coordenadas (con caché). */
    static double[] refPoint(Context c, String q) throws Exception {
        double[] at = parseCoords(q);
        if (at != null) return at;
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (q.equals(p.getString("ref_q", "")) && p.contains("ref_lat"))
            return new double[]{p.getFloat("ref_lat", 0), p.getFloat("ref_lon", 0)};
        Page r = fetchJson("https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=es&q=" + URLEncoder.encode(q, "UTF-8"));
        JSONArray a = new JSONArray(r.body);
        if (a.length() == 0) throw new Exception("No se encuentra la dirección: " + q);
        double lat = a.getJSONObject(0).getDouble("lat"), lon = a.getJSONObject(0).getDouble("lon");
        p.edit().putString("ref_q", q).putFloat("ref_lat", (float) lat).putFloat("ref_lon", (float) lon).apply();
        return new double[]{lat, lon};
    }
}
