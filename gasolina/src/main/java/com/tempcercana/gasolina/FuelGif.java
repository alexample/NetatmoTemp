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
