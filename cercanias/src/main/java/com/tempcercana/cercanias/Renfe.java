package com.tempcercana.cercanias;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Datos abiertos en tiempo real de Renfe Cercanías (GTFS-realtime en JSON): avisos e incidencias y
 * retrasos de cada tren. Los identificadores de Madrid empiezan por "10" y los de la línea acaban en
 * el código de línea (p. ej. tren 1048M19503C5 o ruta 10T0011C5).
 */
final class Renfe {
    private Renfe() {}

    static final String ALERTS = "https://gtfsrt.renfe.com/alerts.json";
    static final String TRIPS = "https://gtfsrt.renfe.com/trip_updates.json";

    static final class Alert {
        String id = "", text = "", cause = "", effect = "";
        long start;

        /** "Problema técnico · Retrasos importantes" (lo que Renfe indique), o vacío. */
        String kind() {
            if (cause.isEmpty()) return effect;
            return effect.isEmpty() ? cause : cause + " · " + effect;
        }

        /** Texto con el tipo delante, si Renfe lo comunica. */
        String full() {
            String k = kind();
            return k.isEmpty() ? text : k + ": " + text;
        }
    }

    static final class Train {
        String tripId = "", number = "", stopId = "";
        int delaySec;
        boolean canceled;
    }

    static String get(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url + (url.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis()).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(40000);
        con.setRequestProperty("User-Agent", "CercaniasC5/1.0 (Android)");
        con.setRequestProperty("Accept", "application/json");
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

    /** "10" + … + "C5" (o C-5). Núcleo de Madrid = 10. */
    static Pattern idPattern(String nucleus, String line) {
        String l = line.toUpperCase().replace("-", "");
        return Pattern.compile("^" + Pattern.quote(nucleus) + ".*" + Pattern.quote(l) + "$");
    }

    private static String text(JSONObject t) {
        if (t == null) return "";
        JSONArray tr = t.optJSONArray("translation");
        if (tr == null || tr.length() == 0) return "";
        String any = "";
        for (int i = 0; i < tr.length(); i++) {
            JSONObject o = tr.optJSONObject(i);
            if (o == null) continue;
            String lang = o.optString("language", "");
            if (lang.equals("es") || lang.isEmpty()) return o.optString("text", "").trim();
            if (any.isEmpty()) any = o.optString("text", "").trim();
        }
        return any;
    }

    /** Avisos que afectan a la línea: por ruta o tren de Madrid con ese código. */
    static List<Alert> alerts(String nucleus, String line) throws Exception {
        Pattern p = idPattern(nucleus, line);
        JSONArray ents = new JSONObject(get(ALERTS)).optJSONArray("entity");
        List<Alert> out = new ArrayList<>();
        if (ents == null) return out;
        for (int i = 0; i < ents.length(); i++) {
            JSONObject e = ents.optJSONObject(i);
            JSONObject a = e == null ? null : e.optJSONObject("alert");
            if (a == null) continue;
            boolean ours = false;
            JSONArray ie = a.optJSONArray("informedEntity");
            if (ie != null) for (int k = 0; k < ie.length() && !ours; k++) {
                JSONObject o = ie.optJSONObject(k);
                if (o == null) continue;
                String r = o.optString("routeId", "");
                JSONObject trip = o.optJSONObject("trip");
                String t = trip == null ? "" : trip.optString("tripId", "");
                ours = (!r.isEmpty() && p.matcher(r).matches()) || (!t.isEmpty() && p.matcher(t).matches());
            }
            if (!ours) continue;
            Alert al = new Alert();
            al.id = e.optString("id", "");
            al.text = text(a.optJSONObject("descriptionText"));
            if (al.text.isEmpty()) al.text = text(a.optJSONObject("headerText"));
            al.cause = cause(a.opt("cause"));
            al.effect = effect(a.opt("effect"));
            JSONArray ap = a.optJSONArray("activePeriod");
            if (ap != null && ap.length() > 0) al.start = ap.optJSONObject(0).optLong("start", 0) * 1000;
            out.add(al);
        }
        return out;
    }

    /** Trenes de la línea circulando ahora, con su retraso (segundos) y si están cancelados. */
    static List<Train> trains(String nucleus, String line) throws Exception {
        Pattern p = idPattern(nucleus, line);
        JSONArray ents = new JSONObject(get(TRIPS)).optJSONArray("entity");
        List<Train> out = new ArrayList<>();
        if (ents == null) return out;
        for (int i = 0; i < ents.length(); i++) {
            JSONObject e = ents.optJSONObject(i);
            JSONObject tu = e == null ? null : e.optJSONObject("tripUpdate");
            if (tu == null) continue;
            JSONObject trip = tu.optJSONObject("trip");
            String id = trip == null ? "" : trip.optString("tripId", "");
            if (!p.matcher(id).matches()) continue;
            Train t = new Train();
            t.tripId = id;
            // Número de tren: los 5 dígitos antes del código de línea (1048M19503C5 → 19503).
            java.util.regex.Matcher m = Pattern.compile("(\\d{4,5})[A-Z]\\d*$").matcher(id);
            t.number = m.find() ? m.group(1) : id;
            t.canceled = "CANCELED".equals(trip.optString("scheduleRelationship", "")) || "CANCELLED".equals(trip.optString("scheduleRelationship", ""));
            t.delaySec = tu.optInt("delay", 0);
            JSONArray st = tu.optJSONArray("stopTimeUpdate");
            if (st != null && st.length() > 0) {
                JSONObject s0 = st.optJSONObject(0);
                t.stopId = s0.optString("stopId", "");
                JSONObject arr = s0.optJSONObject("arrival");
                if (arr == null) arr = s0.optJSONObject("departure");
                if (arr != null && arr.has("delay")) t.delaySec = Math.max(t.delaySec, arr.optInt("delay", 0));
            }
            out.add(t);
        }
        out.sort((a, b) -> Integer.compare(b.delaySec, a.delaySec));
        return out;
    }

    private static final String[] CAUSES = {null, "UNKNOWN_CAUSE", "OTHER_CAUSE", "TECHNICAL_PROBLEM", "STRIKE", "DEMONSTRATION", "ACCIDENT",
            "HOLIDAY", "WEATHER", "MAINTENANCE", "CONSTRUCTION", "POLICE_ACTIVITY", "MEDICAL_EMERGENCY"};
    private static final String[] EFFECTS = {null, "NO_SERVICE", "REDUCED_SERVICE", "SIGNIFICANT_DELAYS", "DETOUR", "ADDITIONAL_SERVICE",
            "MODIFIED_SERVICE", "OTHER_EFFECT", "UNKNOWN_EFFECT", "STOP_MOVED", "NO_EFFECT", "ACCESSIBILITY_ISSUE"};

    private static String enumName(Object v, String[] list) {
        if (v instanceof Number) { int i = ((Number) v).intValue(); return i > 0 && i < list.length ? list[i] : ""; }
        return v == null ? "" : String.valueOf(v);
    }

    /** Causa de la incidencia en español (GTFS-RT), vacío si es desconocida. */
    static String cause(Object v) {
        switch (enumName(v, CAUSES)) {
            case "TECHNICAL_PROBLEM": return "Problema técnico";
            case "STRIKE": return "Huelga";
            case "DEMONSTRATION": return "Manifestación";
            case "ACCIDENT": return "Accidente";
            case "HOLIDAY": return "Festivo";
            case "WEATHER": return "Meteorología";
            case "MAINTENANCE": return "Mantenimiento";
            case "CONSTRUCTION": return "Obras";
            case "POLICE_ACTIVITY": return "Actuación policial";
            case "MEDICAL_EMERGENCY": return "Emergencia médica";
            default: return "";
        }
    }

    /** Efecto de la incidencia en español (GTFS-RT), vacío si es desconocido. */
    static String effect(Object v) {
        switch (enumName(v, EFFECTS)) {
            case "NO_SERVICE": return "Sin servicio";
            case "REDUCED_SERVICE": return "Servicio reducido";
            case "SIGNIFICANT_DELAYS": return "Retrasos importantes";
            case "DETOUR": return "Desvío";
            case "ADDITIONAL_SERVICE": return "Servicio adicional";
            case "MODIFIED_SERVICE": return "Servicio modificado";
            case "STOP_MOVED": return "Parada trasladada";
            case "ACCESSIBILITY_ISSUE": return "Problema de accesibilidad";
            default: return "";
        }
    }
}
