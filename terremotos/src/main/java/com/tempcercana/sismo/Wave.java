package com.tempcercana.sismo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.location.Location;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Forma de onda real del terremoto: busca la estación sísmica más cercana con datos en el archivo
 * abierto de IRIS (EarthScope) y descarga su componente vertical, filtrada 1–8 Hz.
 */
final class Wave {
    private Wave() {}

    static final class Trace {
        String station = "", channel = "", site = "";
        double distKm, sps;
        float[] data;
        long start; // ms UTC del primer dato
    }

    private static final class Sta {
        String net, sta, loc, cha, site;
        double lat, lon, dist;
    }

    static Trace fetch(Context c, Quakes.Quake q) throws Exception {
        if (q.timeUtc <= 0) {
            // Sin la hora de EMSC: la del IGN (en UTC en su catálogo).
            try {
                SimpleDateFormat f = new SimpleDateFormat("d/M/yyyy H:mm:ss", Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("UTC"));
                q.timeUtc = f.parse(q.ignTime).getTime();
            } catch (Exception e) {
                throw new Exception("sin hora exacta del terremoto");
            }
        }
        // Estaciones a menos de ~6° (660 km) con canal vertical de banda ancha.
        String list = Quakes.get(String.format(Locale.US,
                "https://service.iris.edu/fdsnws/station/1/query?latitude=%.4f&longitude=%.4f&maxradius=6"
                        + "&channel=HHZ,BHZ&level=channel&format=text&includerestricted=false&endafter=%s&startbefore=%s",
                q.lat, q.lon, iso(q.timeUtc), iso(q.timeUtc)));
        List<Sta> stas = new ArrayList<>();
        float[] d = new float[1];
        for (String line : list.split("\n")) {
            if (line.startsWith("#") || line.trim().isEmpty()) continue;
            String[] f = line.split("\\|", -1);
            if (f.length < 11) continue;
            Sta s = new Sta();
            s.net = f[0]; s.sta = f[1]; s.loc = f[2]; s.cha = f[3];
            try { s.lat = Double.parseDouble(f[4]); s.lon = Double.parseDouble(f[5]); } catch (Exception e) { continue; }
            s.site = f[10];
            Location.distanceBetween(q.lat, q.lon, s.lat, s.lon, d);
            s.dist = d[0] / 1000.0;
            // HHZ (100 sps) antes que BHZ si es la misma estación.
            boolean dup = false;
            for (Sta o : stas) if (o.net.equals(s.net) && o.sta.equals(s.sta)) {
                dup = true;
                if (o.cha.equals("BHZ") && s.cha.equals("HHZ")) { o.cha = "HHZ"; o.loc = s.loc; }
            }
            if (!dup) stas.add(s);
        }
        stas.sort((a, b) -> Double.compare(a.dist, b.dist));
        // Orden de prueba: las 6 más cercanas y después las de redes que IRIS archiva siempre
        // (IU, II: p. ej. IU.PAB en Toledo), y el resto. Sin datos (404) se pasa a la siguiente.
        List<Sta> order = new ArrayList<>();
        for (int i = 0; i < Math.min(6, stas.size()); i++) order.add(stas.get(i));
        for (Sta s : stas) if (!order.contains(s) && (s.net.equals("IU") || s.net.equals("II"))) order.add(s);
        for (Sta s : stas) if (!order.contains(s)) order.add(s);
        stas = order;
        AppLog.add(c, "Forma de onda: " + stas.size() + " estaciones con datos abiertos a menos de 660 km");
        Exception last = null;
        int tried = 0;
        for (int i = 0; i < Math.min(14, stas.size()); i++) {
            Sta s = stas.get(i);
            // Ventana: desde 20 s antes hasta pasada la onda S (velocidad ~3,5 km/s) + 60 s.
            long t0 = q.timeUtc - 20_000L;
            long t1 = q.timeUtc + (long) ((s.dist / 3.5 + 60) * 1000);
            String loc = s.loc.isEmpty() ? "--" : s.loc;
            String qs = "?net=" + s.net + "&sta=" + s.sta + "&loc=" + loc + "&cha=" + s.cha + "&start=" + iso(t0) + "&end=" + iso(t1);
            // Datos en miniSEED del servicio FDSN estándar: primero el federador europeo (EIDA), luego IRIS.
            boolean got = false;
            for (String host : new String[]{"https://federator.orfeus-eu.org/fdsnws/dataselect/1/query",
                    "https://service.iris.edu/fdsnws/dataselect/1/query"}) {
                try {
                    byte[] raw = Quakes.getBytes(host + qs);
                    if (raw.length < 128) continue;
                    MiniSeed.Result r = MiniSeed.read(raw);
                    if (r.data.length < 50 || r.sps <= 0) continue;
                    Trace t = new Trace();
                    t.data = r.data;
                    t.sps = r.sps;
                    t.start = r.start;
                    t.station = s.net + "." + s.sta;
                    t.channel = s.cha;
                    t.site = s.site;
                    t.distKm = s.dist;
                    filter(t);
                    AppLog.add(c, String.format(Locale.US, "Forma de onda: %s %s a %.0f km (%d datos, %s)",
                            t.station, t.channel, t.distKm, t.data.length, new java.net.URL(host).getHost()));
                    return t;
                } catch (Exception e) {
                    last = e;
                }
            }
            if (!got) AppLog.add(c, "  " + s.net + "." + s.sta + String.format(Locale.US, " (%.0f km): sin datos", s.dist));
            tried++;
        }
        throw new Exception("ninguna de las " + tried + " estaciones probadas tiene datos abiertos de ese momento"
                + (last != null ? " (último error: " + last.getMessage() + ")" : ""));
    }

    static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date(ms));
    }

    /** Texto de IRIS: cabecera "TIMESERIES …, N samples, X sps, AAAA-MM-DDTHH:MM:SS…" y un valor por línea. */
    private static Trace parse(String txt) throws Exception {
        Trace t = new Trace();
        List<Float> v = new ArrayList<>();
        for (String line : txt.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("TIMESERIES")) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9.]+)\\s*sps").matcher(line);
                if (m.find()) t.sps = Double.parseDouble(m.group(1));
                java.util.regex.Matcher dm = java.util.regex.Pattern.compile("(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})").matcher(line);
                if (dm.find() && t.start == 0) {
                    SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
                    f.setTimeZone(TimeZone.getTimeZone("UTC"));
                    t.start = f.parse(dm.group(1)).getTime();
                }
                continue;
            }
            String[] parts = line.split("\\s+");
            try { v.add(Float.parseFloat(parts[parts.length - 1])); } catch (Exception ignored) {}
        }
        if (t.sps <= 0) throw new Exception("respuesta sin frecuencia de muestreo");
        t.data = new float[v.size()];
        for (int i = 0; i < t.data.length; i++) t.data[i] = v.get(i);
        return t;
    }

    /** Filtro paso banda sencillo (~1–8 Hz): quita la media, la deriva lenta y el ruido rápido. */
    private static void filter(Trace t) {
        double mean = 0;
        for (float v : t.data) mean += v;
        mean /= t.data.length;
        double dt = 1 / t.sps;
        double rcH = 1 / (2 * Math.PI * 1.0), aH = rcH / (rcH + dt);
        double rcL = 1 / (2 * Math.PI * Math.min(8.0, t.sps / 2.5)), aL = dt / (rcL + dt);
        double prevX = t.data[0] - mean, hp = 0, lp = 0;
        for (int pass = 0; pass < 2; pass++) { // dos pasadas = filtro más marcado
            for (int i = 0; i < t.data.length; i++) {
                double x = (pass == 0 ? t.data[i] - mean : t.data[i]);
                hp = aH * (hp + x - prevX);
                prevX = x;
                lp = lp + aL * (hp - lp);
                t.data[i] = (float) lp;
            }
            prevX = t.data[0]; hp = 0; lp = 0;
        }
    }

    private static void highpass(Trace t) {
        int win = Math.max(3, (int) t.sps);
        float[] out = new float[t.data.length];
        double acc = 0;
        for (int i = 0; i < t.data.length; i++) {
            acc += t.data[i];
            if (i >= win) acc -= t.data[i - win];
            out[i] = (float) (t.data[i] - acc / Math.min(i + 1, win));
        }
        t.data = out;
    }

    /** Página del GIF con la forma de onda y las llegadas estimadas de las ondas P y S. */
    static Bitmap page(Trace t, Quakes.Quake q) {
        int w = QuakeGif.W, h = QuakeGif.MAP_H + QuakeGif.CARD_H;
        Bitmap b = Bitmap.createBitmap(Math.round(w * QuakeGif.K), Math.round(h * QuakeGif.K), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(QuakeGif.K, QuakeGif.K); // mismo tamaño (900 px) que las demás páginas del GIF
        c.drawColor(QuakeGif.BG);
        Locale es = new Locale("es", "ES");
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        float pad = 22;
        Paint cap = QuakeGif.text(med, 14, QuakeGif.SUB);
        cap.setLetterSpacing(0.1f);
        c.drawText(String.format(es, "SISMOGRAMA · M %.1f · %s", q.mag, QuakeGif.place(q)).toUpperCase(es), pad, 34, cap);
        c.drawText("〰️ Forma de onda", pad, 66, QuakeGif.text(med, 26, QuakeGif.FG));
        float gx0 = pad, gx1 = w - pad, gy0 = 110, gy1 = h - 110, mid = (gy0 + gy1) / 2;
        double dur = t.data.length / t.sps;
        // Escala robusta: percentil 99,5 del valor absoluto.
        float[] abs = new float[t.data.length];
        for (int i = 0; i < abs.length; i++) abs[i] = Math.abs(t.data[i]);
        java.util.Arrays.sort(abs);
        float amp = Math.max(1e-9f, abs[(int) Math.min(abs.length - 1, abs.length * 0.995)]);
        Paint axis = new Paint();
        axis.setColor(QuakeGif.LINE);
        c.drawRect(gx0, mid, gx1, mid + 1, axis);
        // Llegadas estimadas (P ~6 km/s, S ~3,5 km/s).
        double tP = (q.timeUtc - t.start) / 1000.0 + t.distKm / 6.0, tS = (q.timeUtc - t.start) / 1000.0 + t.distKm / 3.5;
        Paint mk = new Paint();
        Paint mkt = QuakeGif.text(med, 13, 0);
        double[] ts = {tP, tS};
        String[] names = {"P", "S"};
        int[] cols = {0xFF4A9EFF, 0xFFFF5C5C};
        for (int k = 0; k < 2; k++) {
            if (ts[k] < 0 || ts[k] > dur) continue;
            float x = gx0 + (float) (ts[k] / dur) * (gx1 - gx0);
            mk.setColor((cols[k] & 0x00FFFFFF) | 0x90000000);
            c.drawRect(x, gy0 - 6, x + 2, gy1 + 6, mk);
            mkt.setColor(cols[k]);
            c.drawText("onda " + names[k], x + 5, gy0 + 8, mkt);
        }
        // Trazo: mínimo y máximo de cada columna de píxeles.
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(0xFFFFB04A);
        line.setStrokeWidth(1.4f);
        line.setStyle(Paint.Style.STROKE);
        int cols2 = (int) (gx1 - gx0);
        Path p = new Path();
        for (int x = 0; x < cols2; x++) {
            int i0 = (int) ((long) x * t.data.length / cols2), i1 = (int) Math.max(i0 + 1, (long) (x + 1) * t.data.length / cols2);
            float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
            for (int i = i0; i < Math.min(i1, t.data.length); i++) { mn = Math.min(mn, t.data[i]); mx = Math.max(mx, t.data[i]); }
            float half = (gy1 - gy0) / 2;
            float ya = mid - Math.max(-1, Math.min(1, mx / amp)) * half, yb = mid - Math.max(-1, Math.min(1, mn / amp)) * half;
            if (x == 0) p.moveTo(gx0, ya);
            else p.lineTo(gx0 + x, ya);
            p.lineTo(gx0 + x, yb);
        }
        c.drawPath(p, line);
        // Eje de tiempo: segundos desde el terremoto.
        Paint tx = QuakeGif.text(reg, 12, QuakeGif.DIM);
        tx.setTextAlign(Paint.Align.CENTER);
        double off = (q.timeUtc - t.start) / 1000.0;
        int step = dur > 240 ? 60 : dur > 120 ? 30 : 15;
        for (int s = 0; s <= dur - off; s += step) {
            float x = gx0 + (float) ((s + off) / dur) * (gx1 - gx0);
            c.drawText("+" + s + " s", x, gy1 + 22, tx);
        }
        Paint info = QuakeGif.text(reg, 15, QuakeGif.SUB);
        String site = t.site == null || t.site.isEmpty() ? "" : " (" + t.site + ")";
        c.drawText(QuakeGif.ellipsize(String.format(es, "Estación %s%s a %.0f km · componente vertical", t.station, site, t.distKm),
                info, w - 2 * pad), pad, h - 52, info);
        Paint foot = QuakeGif.text(reg, 11, QuakeGif.DIM);
        c.drawText("Datos: EIDA / IRIS (FDSN) · filtrado ~1–8 Hz · llegadas P y S estimadas", pad, h - 20, foot);
        return b;
    }
}
