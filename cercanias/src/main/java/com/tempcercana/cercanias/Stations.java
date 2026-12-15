package com.tempcercana.cercanias;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Horario oficial de Renfe Cercanías (GTFS, se descarga una vez por semana): para cada tren de la
 * línea, el orden de sus paradas y a qué hora pasa por las estaciones vigiladas (Alcorcón, Las Retamas).
 */
final class Stations {
    private Stations() {}

    static final String ZIP = "https://ssl.renfe.com/ftransit/Fichero_CER_FOMENTO/fomento_transit.zip";

    static final class Timetable {
        Map<String, String> stopName = new HashMap<>();           // id → nombre (solo las de la línea)
        Map<String, String> targetName = new HashMap<>();         // id → nombre de las vigiladas
        Map<String, Map<String, Integer>> seq = new HashMap<>();  // tren → parada → orden
        Map<String, Map<String, Integer>> at = new HashMap<>();   // tren → parada vigilada → segundos del día
        Map<String, String> headsign = new HashMap<>();           // tren → destino
    }

    /** Paso previsto de un tren por una estación vigilada. */
    static final class Arrival {
        String station = "", headsign = "", number = "";
        long eta;      // ms, hora prevista con el retraso
        int schedSec;  // hora del horario (segundos del día)
        int delayMin;
        boolean canceled;
    }

    /** Trenes que aún no han pasado por las estaciones vigiladas y llegan en los próximos "windowMin" minutos. */
    static List<Arrival> upcoming(Timetable tt, List<Renfe.Train> trains, int windowMin) {
        List<Arrival> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        long midnight = cal.getTimeInMillis();
        for (Renfe.Train t : trains) {
            Map<String, Integer> sq = tt.seq.get(t.tripId);
            Map<String, Integer> times = tt.at.get(t.tripId);
            if (sq == null || times == null) continue;
            Integer next = sq.get(t.stopId);
            if (next == null) continue;
            for (Map.Entry<String, Integer> e : times.entrySet()) {
                Integer sT = sq.get(e.getKey());
                if (sT == null || sT < next) continue; // ya ha pasado por esa estación
                long sched = midnight + e.getValue() * 1000L;
                if (sched - now > 12 * 3600_000L) sched -= 86400_000L;
                if (now - sched > 12 * 3600_000L) sched += 86400_000L;
                long eta = sched + t.delaySec * 1000L;
                if (eta < now - 120_000L || eta > now + windowMin * 60_000L) continue;
                Arrival a = new Arrival();
                a.station = tt.targetName.get(e.getKey());
                a.headsign = tt.headsign.getOrDefault(t.tripId, "");
                a.number = t.number;
                a.eta = eta;
                a.schedSec = e.getValue();
                a.delayMin = t.delaySec / 60;
                a.canceled = t.canceled;
                out.add(a);
            }
        }
        out.sort((x, y) -> Long.compare(x.eta, y.eta));
        return out;
    }

    private static Timetable cache;
    private static String cacheKey = "";

    static String norm(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
    }

    /** Descarga (si hace falta) y lee el horario. targets: nombres de estación separados por comas. */
    static synchronized Timetable load(Context c, String nucleus, String line, String targets) throws Exception {
        String key = nucleus + "|" + line + "|" + targets;
        File zip = new File(c.getFilesDir(), "gtfs_cercanias.zip");
        boolean old = !zip.exists() || System.currentTimeMillis() - zip.lastModified() > 7 * 86400_000L;
        if (cache != null && key.equals(cacheKey) && !old) return cache;
        if (old) {
            AppLog.add(c, "Descargando el horario oficial de Renfe Cercanías…");
            File tmp = new File(c.getFilesDir(), "gtfs_cercanias.tmp");
            HttpURLConnection con = (HttpURLConnection) new URL(ZIP).openConnection();
            con.setConnectTimeout(30000);
            con.setReadTimeout(120000);
            con.setRequestProperty("User-Agent", "CercaniasC5/1.1 (Android)");
            try {
                if (con.getResponseCode() != 200) throw new Exception("HTTP " + con.getResponseCode() + " al descargar el horario");
                try (InputStream in = con.getInputStream(); FileOutputStream os = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                }
            } finally {
                con.disconnect();
            }
            if (!tmp.renameTo(zip)) throw new Exception("no se pudo guardar el horario");
            AppLog.add(c, "Horario descargado (" + zip.length() / 1024 + " KB)");
        }
        Pattern trip = Renfe.idPattern(nucleus, line);
        List<String> want = new ArrayList<>();
        for (String t : targets.split(",")) if (!t.trim().isEmpty()) want.add(norm(t));
        Timetable tt = new Timetable();
        Map<String, String> allNames = new HashMap<>();
        // Primero paradas y trenes; stop_times puede venir antes en el zip, así que se lee en dos pasadas.
        for (int pass = 0; pass < 2; pass++) {
            try (ZipInputStream zin = new ZipInputStream(new FileInputStream(zip))) {
                ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    String name = e.getName().toLowerCase(Locale.ROOT);
                    if (pass == 0 && name.endsWith("stops.txt")) readStops(zin, allNames, want, tt);
                    else if (pass == 0 && name.endsWith("trips.txt")) readTrips(zin, trip, tt);
                    else if (pass == 1 && name.endsWith("stop_times.txt")) readStopTimes(zin, trip, tt, allNames);
                }
            }
        }
        if (tt.targetName.isEmpty()) throw new Exception("no se encuentran las estaciones «" + targets + "» en el horario");
        AppLog.add(c, "Horario: " + tt.seq.size() + " trenes de la " + line + "; estaciones vigiladas: " + tt.targetName.values());
        cache = tt;
        cacheKey = key;
        return tt;
    }

    private static String[] split(String line) {
        // CSV sencillo (los campos de Renfe no llevan comas entre comillas en estas columnas).
        String[] f = line.split(",", -1);
        for (int i = 0; i < f.length; i++) f[i] = f[i].replace("\"", "").trim();
        return f;
    }

    private static int col(String[] head, String name) {
        for (int i = 0; i < head.length; i++) if (head[i].replace("﻿", "").equalsIgnoreCase(name)) return i;
        return -1;
    }

    private static void readStops(InputStream in, Map<String, String> all, List<String> want, Timetable tt) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String[] h = split(r.readLine());
        int ci = col(h, "stop_id"), cn = col(h, "stop_name");
        String l;
        while ((l = r.readLine()) != null) {
            String[] f = split(l);
            if (f.length <= Math.max(ci, cn)) continue;
            all.put(f[ci], f[cn]);
            String n = norm(f[cn]);
            for (String w : want) if (n.equals(w) || n.contains(w)) tt.targetName.put(f[ci], f[cn]);
        }
    }

    private static void readTrips(InputStream in, Pattern p, Timetable tt) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String[] h = split(r.readLine());
        int ct = col(h, "trip_id"), chs = col(h, "trip_headsign");
        String l;
        while ((l = r.readLine()) != null) {
            String[] f = split(l);
            if (f.length <= ct || !p.matcher(f[ct]).matches()) continue;
            tt.headsign.put(f[ct], chs >= 0 && chs < f.length ? f[chs] : "");
        }
    }

    private static int secs(String t) {
        String[] p = t.split(":");
        if (p.length < 2) return -1;
        try {
            return Integer.parseInt(p[0].trim()) * 3600 + Integer.parseInt(p[1].trim()) * 60 + (p.length > 2 ? Integer.parseInt(p[2].trim()) : 0);
        } catch (Exception e) {
            return -1;
        }
    }

    private static void readStopTimes(InputStream in, Pattern p, Timetable tt, Map<String, String> all) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"), 1 << 16);
        String[] h = split(r.readLine());
        int ct = col(h, "trip_id"), cs = col(h, "stop_id"), cq = col(h, "stop_sequence"), ca = col(h, "arrival_time"), cd = col(h, "departure_time");
        Map<String, Integer> lastSeq = new HashMap<>();
        Map<String, String> lastStop = new HashMap<>();
        String l;
        while ((l = r.readLine()) != null) {
            int comma = l.indexOf(',');
            String first = (comma < 0 ? l : l.substring(0, comma)).replace("\"", "").trim();
            if (!p.matcher(first).matches()) continue; // la inmensa mayoría de líneas se descartan aquí
            String[] f = split(l);
            if (f.length <= Math.max(Math.max(ct, cs), cq)) continue;
            String tripId = f[ct], stop = f[cs];
            int sq;
            try { sq = Integer.parseInt(f[cq]); } catch (Exception e) { continue; }
            tt.seq.computeIfAbsent(tripId, k -> new HashMap<>()).put(stop, sq);
            Integer ls = lastSeq.get(tripId);
            if (ls == null || sq > ls) { lastSeq.put(tripId, sq); lastStop.put(tripId, stop); }
            if (all.containsKey(stop)) tt.stopName.put(stop, all.get(stop));
            if (tt.targetName.containsKey(stop)) {
                String time = cd >= 0 && cd < f.length && !f[cd].isEmpty() ? f[cd] : (ca >= 0 && ca < f.length ? f[ca] : "");
                int s = secs(time);
                if (s >= 0) tt.at.computeIfAbsent(tripId, k -> new HashMap<>()).put(stop, s);
            }
        }
        // Renfe no rellena trip_headsign: el destino es la última parada del recorrido.
        for (Map.Entry<String, String> e : lastStop.entrySet()) {
            String hs = tt.headsign.get(e.getKey());
            if (hs != null && !hs.trim().isEmpty()) continue;
            String name = all.get(e.getValue());
            if (name != null) tt.headsign.put(e.getKey(), shortName(name));
        }
    }

    static String shortName(String n) {
        String s = n.replaceAll("(?i)\\s*cercan[ií]as\\s*", " ").replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? n.trim() : s;
    }
}
