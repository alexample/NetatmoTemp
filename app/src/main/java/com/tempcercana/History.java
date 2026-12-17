package com.tempcercana;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Histórico de mediciones en dos ficheros CSV (separados por ";" y con coma decimal, para abrirlos
 * directamente en Excel en español):
 *  - historico_muestras.csv: una fila por actualización.
 *  - historico_horas.csv: una fila por hora cerrada (media, mínima y máxima de temperatura,
 *    presión media y lluvia de esa hora). Este se copia también a Descargas/NetatmoTemp.
 * Con las muestras recientes calcula cuánto han cambiado temperatura y presión en 1 h y 24 h,
 * y la lluvia acumulada en 24 h.
 */
public class History {

    static final String RAW = "historico_muestras.csv", HOURS = "historico_horas.csv";
    private static final String RAW_HEADER =
            "fecha;latitud;longitud;lugar;fuente;temperatura_c;humedad_pct;presion_hpa;lluvia_1h_mm;lluvia_24h_mm;viento_kmh\n";
    private static final String HOURS_HEADER =
            "hora;muestras;temp_media_c;temp_min_c;temp_max_c;presion_media_hpa;lluvia_hora_mm\n";
    private static final long HOUR = 3_600_000L;

    public static class Sample {
        public long t;
        public double lat, lon, temp = Double.NaN, hum = Double.NaN, pres = Double.NaN,
                rain1h = Double.NaN, rain24 = Double.NaN, wind = Double.NaN;
        public String place = "", src = "";
    }

    private final Context c;
    private final List<Sample> recent = new ArrayList<>();      // últimas ~30 h
    private final List<double[]> hourlyRain = new ArrayList<>(); // {inicio de la hora, mm}

    public History(Context c) {
        this.c = c;
        loadRecent();
    }

    private File file(String name) { return new File(c.getFilesDir(), name); }

    private static String fmtDate(long t) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(t));
    }

    private static long parseDate(String s) {
        try { return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(s).getTime(); }
        catch (Exception e) { return 0; }
    }

    private static String num(double v, int dec) {
        return Double.isNaN(v) ? "" : String.format(Locale.US, "%." + dec + "f", v).replace('.', ',');
    }

    private static double parseNum(String s) {
        if (s == null || s.trim().isEmpty()) return Double.NaN;
        try { return Double.parseDouble(s.trim().replace(',', '.')); } catch (Exception e) { return Double.NaN; }
    }

    /** Lee el final de un fichero (sin cargar años de histórico en memoria). */
    private static List<String> tail(File f, int maxBytes) {
        List<String> out = new ArrayList<>();
        if (!f.exists()) return out;
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = r.length(), start = Math.max(0, len - maxBytes);
            r.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            r.readFully(buf);
            String[] lines = new String(buf, StandardCharsets.UTF_8).split("\n");
            for (int i = start > 0 ? 1 : 0; i < lines.length; i++) out.add(lines[i]); // la 1.ª puede estar cortada
        } catch (IOException ignored) {}
        return out;
    }

    private void loadRecent() {
        long cutoff = System.currentTimeMillis() - 30 * HOUR;
        for (String line : tail(file(RAW), 200_000)) {
            String[] p = line.split(";", -1);
            if (p.length < 11 || p[0].startsWith("fecha")) continue;
            Sample s = new Sample();
            s.t = parseDate(p[0]);
            if (s.t < cutoff) continue;
            s.lat = parseNum(p[1]); s.lon = parseNum(p[2]); s.place = p[3]; s.src = p[4];
            s.temp = parseNum(p[5]); s.hum = parseNum(p[6]); s.pres = parseNum(p[7]);
            s.rain1h = parseNum(p[8]); s.rain24 = parseNum(p[9]); s.wind = parseNum(p[10]);
            recent.add(s);
        }
        for (String line : tail(file(HOURS), 20_000)) {
            String[] p = line.split(";", -1);
            if (p.length < 7 || p[0].startsWith("hora")) continue;
            long t = parseDate(p[0]);
            if (t >= cutoff) hourlyRain.add(new double[]{t, parseNum(p[6])});
        }
    }

    private void append(String name, String header, String line) throws IOException {
        File f = file(name);
        boolean isNew = !f.exists();
        try (FileOutputStream os = new FileOutputStream(f, true)) {
            if (isNew) os.write(header.getBytes(StandardCharsets.UTF_8));
            os.write(line.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Añade una muestra; si con ella se cierra una hora, guarda el resumen de esa hora. */
    public synchronized void add(Sample s) {
        if (!real(s)) return; // las estimadas no se guardan en el histórico
        try {
            append(RAW, RAW_HEADER, fmtDate(s.t) + ";" + num(s.lat, 5) + ";" + num(s.lon, 5) + ";"
                    + s.place.replace(";", ",") + ";" + s.src + ";" + num(s.temp, 1) + ";" + num(s.hum, 0) + ";"
                    + num(s.pres, 1) + ";" + num(s.rain1h, 1) + ";" + num(s.rain24, 1) + ";" + num(s.wind, 0) + "\n");
            if (!recent.isEmpty()) {
                long prevHour = recent.get(recent.size() - 1).t / HOUR * HOUR, curHour = s.t / HOUR * HOUR;
                if (curHour > prevHour) closeHour(prevHour);
            }
        } catch (IOException ignored) {}
        recent.add(s);
        long cutoff = s.t - 30 * HOUR;
        while (!recent.isEmpty() && recent.get(0).t < cutoff) recent.remove(0);
        while (!hourlyRain.isEmpty() && hourlyRain.get(0)[0] < cutoff) hourlyRain.remove(0);
    }

    private void closeHour(long hourStart) throws IOException {
        double sumT = 0, minT = Double.MAX_VALUE, maxT = -Double.MAX_VALUE, sumP = 0, rain = Double.NaN;
        int n = 0, np = 0;
        for (Sample s : recent) {
            if (s.t < hourStart || s.t >= hourStart + HOUR) continue;
            if (!Double.isNaN(s.temp)) { sumT += s.temp; minT = Math.min(minT, s.temp); maxT = Math.max(maxT, s.temp); n++; }
            if (!Double.isNaN(s.pres)) { sumP += s.pres; np++; }
            if (!Double.isNaN(s.rain1h)) rain = s.rain1h; // la última de la hora = lluvia de esa hora
        }
        if (n == 0) return;
        append(HOURS, HOURS_HEADER, fmtDate(hourStart) + ";" + n + ";" + num(sumT / n, 1) + ";" + num(minT, 1) + ";"
                + num(maxT, 1) + ";" + (np > 0 ? num(sumP / np, 1) : "") + ";" + num(rain, 1) + "\n");
        hourlyRain.add(new double[]{hourStart, rain});
        try { copyToDownloads(HOURS); } catch (Exception ignored) {}
    }

    /** Dato real de una estación (no la temperatura estimada de Open-Meteo cuando Netatmo no responde). */
    private static boolean real(Sample s) { return s.src == null || !s.src.startsWith("estimada"); }

    private Sample lastReal() {
        for (int i = recent.size() - 1; i >= 0; i--) if (real(recent.get(i))) return recent.get(i);
        return null;
    }

    /** ¿Es una muestra de la misma estación (o del mismo modo media) que {@code ref}? */
    private static boolean sameSource(Sample s, Sample ref) {
        if (!real(s)) return false;
        String a = s.src == null ? "" : s.src, b = ref.src == null ? "" : ref.src;
        if (b.startsWith("media")) return a.startsWith("media");
        if (a.equals(b) && !a.equals("estacion")) return true;
        // Muestras de versiones anteriores ("estacion" sin identificador): misma calle de la estación.
        return (a.equals("estacion") || b.equals("estacion")) && a.startsWith("estacion") && b.startsWith("estacion")
                && s.place != null && s.place.equals(ref.place);
    }

    /** Valor de hace {@code ago} ms (la muestra más cercana dentro de la tolerancia) o NaN. */
    private double past(long ago, long tol, boolean pressure) {
        if (recent.isEmpty()) return Double.NaN;
        Sample lr = lastReal();
        if (lr == null) return Double.NaN;
        long target = lr.t - ago;
        Sample best = null;
        for (Sample s : recent) {
            if (!real(s)) continue;
            double v = pressure ? s.pres : s.temp;
            if (Double.isNaN(v)) continue;
            if (best == null || Math.abs(s.t - target) < Math.abs(best.t - target)) best = s;
        }
        if (best == null || Math.abs(best.t - target) > tol) return Double.NaN;
        return pressure ? best.pres : best.temp;
    }

    /** Cambio de temperatura (o presión) respecto a hace 1 h y 24 h: {1h, 24h} (NaN si no hay datos). */
    public synchronized double[] change(boolean pressure) {
        Sample last = lastReal();
        if (last == null) return new double[]{Double.NaN, Double.NaN};
        double now = pressure ? last.pres : last.temp;
        return new double[]{now - past(HOUR, 20 * 60_000L, pressure), now - past(24 * HOUR, 60 * 60_000L, pressure)};
    }

    /** Mínima y máxima de hoy (desde las 00:00) de la estación actual, sin estimadas: {mín, máx} o null. */
    public synchronized double[] statsToday() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        long from = cal.getTimeInMillis();
        Sample ref = lastReal();
        if (ref == null) return null;
        double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
        for (Sample s : recent) {
            if (s.t < from || Double.isNaN(s.temp) || !sameSource(s, ref)) continue;
            mn = Math.min(mn, s.temp);
            mx = Math.max(mx, s.temp);
        }
        return mx >= mn ? new double[]{mn, mx} : null;
    }

    /** Mínima y máxima de hoy con su hora: {mín, hora mín (ms), máx, hora máx (ms)} o null. */
    public synchronized double[] statsTodayT() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        long from = cal.getTimeInMillis();
        Sample ref = lastReal();
        if (ref == null) return null;
        double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
        long tmn = 0, tmx = 0;
        for (Sample s : recent) {
            if (s.t < from || Double.isNaN(s.temp) || !sameSource(s, ref)) continue;
            if (s.temp < mn) { mn = s.temp; tmn = s.t; }
            if (s.temp > mx) { mx = s.temp; tmx = s.t; }
        }
        return mx >= mn ? new double[]{mn, tmn, mx, tmx} : null;
    }

    /** Lluvia por día de la estación (del histórico por horas): "yyyy-MM-dd" → {mm, horas con dato}. */
    public synchronized java.util.Map<String, double[]> rainByDay() {
        java.util.Map<String, double[]> out = new java.util.HashMap<>();
        File f = file(HOURS);
        if (!f.exists()) return out;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(";", -1);
                if (p.length < 7 || p[0].length() < 10 || !Character.isDigit(p[0].charAt(0))) continue;
                double v = parseNum(p[6]);
                if (Double.isNaN(v)) continue;
                double[] d = out.computeIfAbsent(p[0].substring(0, 10), k -> new double[2]);
                d[0] += v;
                d[1]++;
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** Mínima y máxima de las últimas 24 h: {mín, hora mín (ms), máx, hora máx (ms)} o null. */
    public synchronized double[] stats24() {
        long cutoff = System.currentTimeMillis() - 24 * HOUR;
        double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
        long tmn = 0, tmx = 0;
        Sample ref = lastReal();
        if (ref == null) return null;
        for (Sample s : recent) {
            if (s.t < cutoff || Double.isNaN(s.temp) || !sameSource(s, ref)) continue;
            if (s.temp < mn) { mn = s.temp; tmn = s.t; }
            if (s.temp > mx) { mx = s.temp; tmx = s.t; }
        }
        return mx >= mn ? new double[]{mn, tmn, mx, tmx} : null;
    }

    /** Lluvia acumulada en 24 h: la de la estación si la da; si no, la suma de las horas guardadas. */
    public synchronized double rain24() {
        if (!recent.isEmpty() && !Double.isNaN(recent.get(recent.size() - 1).rain24)) return recent.get(recent.size() - 1).rain24;
        long cutoff = System.currentTimeMillis() - 24 * HOUR;
        double sum = 0;
        boolean any = false;
        for (double[] h : hourlyRain) if (h[0] >= cutoff && !Double.isNaN(h[1])) { sum += h[1]; any = true; }
        if (!recent.isEmpty() && !Double.isNaN(recent.get(recent.size() - 1).rain1h)) { sum += recent.get(recent.size() - 1).rain1h; any = true; }
        return any ? sum : Double.NaN;
    }

    /** Copia un fichero del histórico a Descargas/NetatmoTemp (lo sustituye si ya existe). */
    public Uri copyToDownloads(String name) throws IOException {
        File f = file(name);
        if (!f.exists()) return null;
        byte[] data = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) off += n;
        }
        return GifWriter.saveDownload(c, data, name, "text/csv");
    }
}
