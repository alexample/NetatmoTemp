package com.tempcercana.gasolina;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Histórico de precios, guardado en cada actualización:
 *  - gasolina_historico.csv: un precio por gasolinera y carburante.
 *  - gasolina_medias.csv: media, mínima y máxima de cada carburante en el radio.
 * Se guardan en la app y se copian a Descargas/NetatmoTemp.
 */
final class PriceHistory {
    private PriceHistory() {}

    static final String FILE_ALL = "gasolina_historico.csv";
    static final String FILE_AVG = "gasolina_medias.csv";
    private static final String HEAD_ALL = "fecha;carburante;id;rotulo;direccion;municipio;distancia_m;precio";
    private static final String HEAD_AVG = "fecha;g95_media;g95_min;g95_max;g95_n;goa_media;goa_min;goa_max;goa_n";

    /** Media, mínima y máxima de un carburante en un momento. */
    static final class Stat {
        double avg = Double.NaN, min = Double.NaN, max = Double.NaN;
        int n;
    }

    /** Un punto del histórico de medias. */
    static final class Point {
        long t;
        Stat g95 = new Stat(), goa = new Stat();
    }

    static Stat stat(List<Fuel.Row> rows) {
        Stat s = new Stat();
        double sum = 0;
        for (Fuel.Row r : rows) {
            if (Double.isNaN(r.price) || r.price <= 0) continue;
            sum += r.price;
            s.n++;
            s.min = Double.isNaN(s.min) ? r.price : Math.min(s.min, r.price);
            s.max = Double.isNaN(s.max) ? r.price : Math.max(s.max, r.price);
        }
        if (s.n > 0) s.avg = sum / s.n;
        return s;
    }

    /** Añade esta actualización a los dos ficheros y devuelve el punto de medias guardado. */
    static synchronized Point add(Context c, List<Fuel.Row> g95, List<Fuel.Row> goa) throws Exception {
        long now = System.currentTimeMillis();
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(now));
        StringBuilder all = new StringBuilder();
        rowsCsv(all, ts, "Gasolina 95", g95);
        rowsCsv(all, ts, "Gasoleo A", goa);
        append(c, FILE_ALL, HEAD_ALL, all.toString());

        Point p = new Point();
        p.t = now;
        p.g95 = stat(g95);
        p.goa = stat(goa);
        append(c, FILE_AVG, HEAD_AVG, ts + ";" + st(p.g95) + ";" + st(p.goa) + "\n");
        return p;
    }

    private static void rowsCsv(StringBuilder b, String ts, String fuel, List<Fuel.Row> rows) {
        for (Fuel.Row r : rows) {
            b.append(ts).append(';').append(fuel).append(';').append(clean(r.st.id)).append(';')
                    .append(clean(r.st.brand)).append(';').append(clean(r.st.address)).append(';')
                    .append(clean(r.st.town)).append(';').append(Math.round(r.st.distM)).append(';')
                    .append(String.format(Locale.US, "%.3f", r.price)).append('\n');
        }
    }

    private static String st(Stat s) {
        if (s.n == 0) return ";;;0";
        return String.format(Locale.US, "%.4f;%.3f;%.3f;%d", s.avg, s.min, s.max, s.n);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace(';', ',').replace('\n', ' ').trim();
    }

    private static void append(Context c, String name, String head, String lines) throws Exception {
        File f = new File(c.getFilesDir(), name);
        boolean fresh = !f.exists() || f.length() == 0;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
            if (fresh) w.write(head + "\n");
            w.write(lines);
        }
    }

    /** Copia los dos ficheros a Descargas/NetatmoTemp (sustituyendo los anteriores). */
    static void export(Context c) {
        for (String name : new String[]{FILE_ALL, FILE_AVG}) {
            try {
                File f = new File(c.getFilesDir(), name);
                if (!f.exists()) continue;
                byte[] data = new byte[(int) f.length()];
                try (FileInputStream in = new FileInputStream(f)) {
                    int off = 0, n;
                    while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) off += n;
                }
                GifWriter.saveDownload(c, data, name, "text/csv");
            } catch (Exception e) {
                AppLog.add(c, "No se pudo copiar " + name + " a Descargas: " + e.getMessage());
            }
        }
    }

    /** Medias de los últimos {@code days} días, de más antigua a más reciente. */
    static synchronized List<Point> load(Context c, int days) {
        List<Point> out = new ArrayList<>();
        File f = new File(c.getFilesDir(), FILE_AVG);
        if (!f.exists()) return out;
        long from = System.currentTimeMillis() - days * 86400_000L;
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] v = line.split(";", -1);
                if (v.length < 9 || v[0].startsWith("fecha")) continue;
                try {
                    Point p = new Point();
                    p.t = fmt.parse(v[0]).getTime();
                    if (p.t < from) continue;
                    p.g95 = parse(v, 1);
                    p.goa = parse(v, 5);
                    out.add(p);
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static Stat parse(String[] v, int i) {
        Stat s = new Stat();
        s.n = v[i + 3].isEmpty() ? 0 : Integer.parseInt(v[i + 3]);
        if (s.n > 0) {
            s.avg = Double.parseDouble(v[i]);
            s.min = Double.parseDouble(v[i + 1]);
            s.max = Double.parseDouble(v[i + 2]);
        }
        return s;
    }

    /** Media de hace ~{@code days} días (el punto más cercano con al menos 12 h de margen), o NaN. */
    static double avgAgo(List<Point> pts, boolean g95, int days) {
        long target = System.currentTimeMillis() - days * 86400_000L;
        Point best = null;
        for (Point p : pts) {
            if (Math.abs(p.t - target) > 12 * 3600_000L) continue;
            if (best == null || Math.abs(p.t - target) < Math.abs(best.t - target)) best = p;
        }
        return best == null ? Double.NaN : (g95 ? best.g95.avg : best.goa.avg);
    }
}
