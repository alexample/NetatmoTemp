package com.tempcercana.gasolina;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Página del GIF: lista de gasolineras de un carburante, de más barata a más cara, con su cambio. */
final class FuelGif {
    private FuelGif() {}

    static final int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573, ROW = 0xFF161B22,
            ACCENT = 0xFFFFB04A, DOWN = 0xFF3DDC84, UP = 0xFFFF5C5C;

    static Bitmap page(String fuelName, String where, List<Fuel.Row> rows, int max, int w) {
        float u = w / 600f;
        int n = Math.min(max, rows.size());
        float rowH = 60 * u, top = 104 * u;
        int h = Math.round(top + Math.max(1, max) * rowH + 44 * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        Locale l = new Locale("es", "ES");
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        float pad = 24 * u;

        Paint cap = text(med, 13 * u, SUB);
        cap.setLetterSpacing(0.12f);
        c.drawText(ellipsize(where.toUpperCase(l), cap, w - 2 * pad - 120 * u), pad, 34 * u, cap);
        Paint capR = text(med, 13 * u, SUB);
        capR.setTextAlign(Paint.Align.RIGHT);
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", l).format(new Date()), w - pad, 34 * u, capR);
        Paint title = text(med, 32 * u, FG);
        c.drawText("⛽ " + fuelName, pad, 78 * u, title);
        Paint acc = new Paint();
        acc.setColor(ACCENT);
        c.drawRect(pad, 90 * u, pad + 48 * u, 93 * u, acc);

        Paint bgRow = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint rank = text(med, 15 * u, DIM);
        rank.setTextAlign(Paint.Align.CENTER);
        Paint brand = text(med, 19 * u, FG);
        Paint addr = text(reg, 13 * u, SUB);
        Paint price = text(light, 30 * u, FG);
        price.setTextAlign(Paint.Align.RIGHT);
        Paint chg = text(med, 13 * u, DIM);
        chg.setTextAlign(Paint.Align.RIGHT);
        if (n == 0) {
            Paint none = text(reg, 18 * u, SUB);
            c.drawText("Sin gasolineras con este carburante en el radio elegido", pad, top + 36 * u, none);
        }
        for (int i = 0; i < n; i++) {
            Fuel.Row r = rows.get(i);
            float y = top + i * rowH;
            if (i == 0 || i % 2 == 0) {
                bgRow.setColor(i == 0 ? 0xFF1A2A1F : ROW);
                c.drawRoundRect(new RectF(pad - 8 * u, y + 3 * u, w - pad + 8 * u, y + rowH - 3 * u), 10 * u, 10 * u, bgRow);
            }
            c.drawText(String.valueOf(i + 1), pad + 10 * u, y + 37 * u, rank);
            float tx = pad + 34 * u, priceW = 150 * u;
            c.drawText(ellipsize(r.st.brand.isEmpty() ? "Gasolinera" : cap1(r.st.brand), brand, w - pad - tx - priceW), tx, y + 27 * u, brand);
            String a = cap1(r.st.address) + String.format(l, " · %.1f km", r.st.distM / 1000f);
            c.drawText(ellipsize(a, addr, w - pad - tx - priceW), tx, y + 47 * u, addr);
            price.setColor(i == 0 ? DOWN : FG);
            c.drawText(String.format(l, "%.3f €", r.price), w - pad, y + 32 * u, price);
            String cs;
            if (Double.isNaN(r.prev)) { cs = "sin dato anterior"; chg.setColor(DIM); }
            else {
                double d = r.price - r.prev;
                if (Math.abs(d) < 0.0005) { cs = "= sin cambios"; chg.setColor(DIM); }
                else if (d < 0) { cs = String.format(l, "▼ %.3f € desde %s", -d, day(r.since, l)); chg.setColor(DOWN); }
                else { cs = String.format(l, "▲ %.3f € desde %s", d, day(r.since, l)); chg.setColor(UP); }
            }
            c.drawText(cs, w - pad, y + 50 * u, chg);
        }
        Paint foot = text(reg, 11 * u, DIM);
        c.drawText(ellipsize("Fuente: Ministerio para la Transición Ecológica · cambio respecto al precio anterior de cada gasolinera",
                foot, w - 2 * pad), pad, h - 16 * u, foot);
        return b;
    }

    static final int GOA_COL = 0xFF5AB0FF;

    /** Alto de una página de precios con {@code max} filas (para que la gráfica mida lo mismo). */
    static int pageHeight(int max, int w) {
        float u = w / 600f;
        return Math.round(104 * u + Math.max(1, max) * 60 * u + 44 * u);
    }

    /** Página con la media de cada carburante y su evolución (últimos días). */
    static Bitmap chart(String where, List<PriceHistory.Point> pts, PriceHistory.Point now, int w, int h) {
        float u = w / 600f;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        Locale l = new Locale("es", "ES");
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        float pad = 24 * u;

        Paint cap = text(med, 13 * u, SUB);
        cap.setLetterSpacing(0.12f);
        c.drawText(ellipsize(where.toUpperCase(l), cap, w - 2 * pad - 120 * u), pad, 34 * u, cap);
        Paint capR = text(med, 13 * u, SUB);
        capR.setTextAlign(Paint.Align.RIGHT);
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", l).format(new Date()), w - pad, 34 * u, capR);
        c.drawText("📈 Precio medio", pad, 78 * u, text(med, 32 * u, FG));
        Paint acc = new Paint();
        acc.setColor(ACCENT);
        c.drawRect(pad, 90 * u, pad + 48 * u, 93 * u, acc);

        // Medias de ahora, con el cambio en 7 días.
        float colW = (w - 2 * pad) / 2f;
        statBlock(c, "Gasolina 95", now.g95, PriceHistory.avgAgo(pts, true, 7), ACCENT, pad, 128 * u, colW, u, l, light, reg, med);
        statBlock(c, "Gasóleo A", now.goa, PriceHistory.avgAgo(pts, false, 7), GOA_COL, pad + colW, 128 * u, colW, u, l, light, reg, med);

        // Gráfica.
        float gx0 = pad + 44 * u, gx1 = w - pad, gy0 = 252 * u, gy1 = h - 70 * u;
        Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        grid.setColor(0xFF232A33);
        grid.setStrokeWidth(1 * u);
        Paint ax = text(reg, 11 * u, DIM);
        ax.setTextAlign(Paint.Align.RIGHT);
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (PriceHistory.Point p : pts) for (double v : new double[]{p.g95.avg, p.goa.avg}) {
            if (Double.isNaN(v)) continue;
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
        }
        Paint msg = text(reg, 15 * u, SUB);
        if (lo > hi) {
            c.drawText("La gráfica se irá completando con cada actualización", pad, (gy0 + gy1) / 2, msg);
        } else {
            double span = Math.max(0.02, hi - lo);
            lo -= span * 0.12;
            hi += span * 0.12;
            for (int i = 0; i <= 3; i++) {
                float y = gy1 - (gy1 - gy0) * i / 3f;
                c.drawLine(gx0, y, gx1, y, grid);
                c.drawText(String.format(l, "%.3f", lo + (hi - lo) * i / 3), gx0 - 6 * u, y + 4 * u, ax);
            }
            long t0 = pts.get(0).t, t1 = pts.get(pts.size() - 1).t;
            if (t1 - t0 < 3600_000L) { t0 -= 3600_000L; t1 += 3600_000L; }
            Paint xl = text(reg, 11 * u, DIM);
            SimpleDateFormat df = new SimpleDateFormat(t1 - t0 > 2 * 86400_000L ? "dd/MM" : "dd/MM HH:mm", l);
            xl.setTextAlign(Paint.Align.LEFT);
            c.drawText(df.format(new Date(t0)), gx0, gy1 + 18 * u, xl);
            xl.setTextAlign(Paint.Align.RIGHT);
            c.drawText(df.format(new Date(t1)), gx1, gy1 + 18 * u, xl);
            series(c, pts, true, ACCENT, t0, t1, lo, hi, gx0, gx1, gy0, gy1, u);
            series(c, pts, false, GOA_COL, t0, t1, lo, hi, gx0, gx1, gy0, gy1, u);
            if (pts.size() < 2) c.drawText("Un solo dato: la línea saldrá con la próxima actualización", pad, gy0 - 12 * u, text(reg, 12 * u, SUB));
        }
        Paint foot = text(reg, 11 * u, DIM);
        int n = Math.max(now.g95.n, now.goa.n);
        c.drawText(ellipsize("Media de " + n + " gasolineras del radio · histórico guardado en cada actualización · Fuente: Ministerio",
                foot, w - 2 * pad), pad, h - 16 * u, foot);
        return b;
    }

    private static void statBlock(Canvas c, String name, PriceHistory.Stat s, double ago, int col, float x, float y, float wid,
                                  float u, Locale l, Typeface light, Typeface reg, Typeface med) {
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(col);
        c.drawCircle(x + 6 * u, y - 5 * u, 5 * u, dot);
        c.drawText(name, x + 18 * u, y, text(med, 15 * u, SUB));
        Paint big = text(light, 38 * u, FG);
        c.drawText(s.n == 0 ? "–" : String.format(l, "%.3f €", s.avg), x, y + 46 * u, big);
        Paint sub = text(med, 13 * u, DIM);
        String t;
        if (s.n == 0) t = "sin datos";
        else if (Double.isNaN(ago)) t = String.format(l, "mín %.3f · máx %.3f", s.min, s.max);
        else {
            double d = s.avg - ago;
            if (Math.abs(d) < 0.0005) t = "= igual que hace 7 días";
            else { t = String.format(l, "%s %.3f € en 7 días", d < 0 ? "▼" : "▲", Math.abs(d)); sub.setColor(d < 0 ? DOWN : UP); }
        }
        c.drawText(ellipsize(t, sub, wid - 10 * u), x, y + 70 * u, sub);
    }

    private static void series(Canvas c, List<PriceHistory.Point> pts, boolean g95, int col, long t0, long t1, double lo, double hi,
                               float gx0, float gx1, float gy0, float gy1, float u) {
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(col);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(3 * u);
        line.setStrokeCap(Paint.Cap.ROUND);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(col);
        android.graphics.Path path = new android.graphics.Path();
        boolean started = false;
        float lx = 0, ly = 0;
        for (PriceHistory.Point p : pts) {
            double v = g95 ? p.g95.avg : p.goa.avg;
            if (Double.isNaN(v)) continue;
            float x = gx0 + (gx1 - gx0) * (float) ((p.t - t0) / (double) (t1 - t0));
            float y = gy1 - (gy1 - gy0) * (float) ((v - lo) / (hi - lo));
            if (!started) { path.moveTo(x, y); started = true; } else path.lineTo(x, y);
            lx = x; ly = y;
        }
        if (!started) return;
        c.drawPath(path, line);
        c.drawCircle(lx, ly, 5 * u, dot);
    }

    private static String day(long ms, Locale l) {
        return new SimpleDateFormat("dd/MM", l).format(new Date(ms));
    }

    /** "PASEO DE EXTREMADURA, KM 12" → "Paseo De Extremadura, Km 12" (los rótulos vienen en mayúsculas). */
    static String cap1(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        boolean start = true;
        for (char ch : s.toLowerCase(new Locale("es", "ES")).toCharArray()) {
            b.append(start ? Character.toUpperCase(ch) : ch);
            start = !Character.isLetterOrDigit(ch);
        }
        return b.toString();
    }

    private static Paint text(Typeface tf, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(tf);
        p.setTextSize(size);
        p.setColor(color);
        return p;
    }

    private static String ellipsize(String s, Paint p, float max) {
        if (p.measureText(s) <= max) return s;
        while (s.length() > 1 && p.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s.trim() + "…";
    }
}
