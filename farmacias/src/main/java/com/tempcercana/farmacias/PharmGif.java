package com.tempcercana.farmacias;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Página del GIF: farmacias de guardia más cercanas (mismo estilo que el resto de apps). */
final class PharmGif {
    private PharmGif() {}

    static final int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573, ROW = 0xFF161B22,
            ACCENT = 0xFF3DDC84, CROSS = 0xFF2BB673;

    static Bitmap page(String where, List<Pharm.Item> items, int max, int w) {
        float u = w / 600f;
        int n = Math.min(max, items.size());
        float rowH = 78 * u, top = 108 * u;
        int h = Math.round(top + Math.max(3, n) * rowH + 44 * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        Locale l = new Locale("es", "ES");
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        float pad = 24 * u;

        Paint cap = text(med, 13 * u, SUB);
        cap.setLetterSpacing(0.12f);
        c.drawText(ellipsize(where.toUpperCase(l), cap, w - 2 * pad - 140 * u), pad, 34 * u, cap);
        Paint capR = text(med, 13 * u, SUB);
        capR.setTextAlign(Paint.Align.RIGHT);
        c.drawText(new SimpleDateFormat("EEE dd/MM HH:mm", l).format(new Date()), w - pad, 34 * u, capR);
        // Cruz de farmacia.
        Paint cr = new Paint(Paint.ANTI_ALIAS_FLAG);
        cr.setColor(CROSS);
        float cx = pad + 14 * u, cy = 66 * u, a = 14 * u, t = 5 * u;
        c.drawRoundRect(new RectF(cx - t, cy - a, cx + t, cy + a), 2 * u, 2 * u, cr);
        c.drawRoundRect(new RectF(cx - a, cy - t, cx + a, cy + t), 2 * u, 2 * u, cr);
        c.drawText("Farmacias de guardia", pad + 38 * u, 78 * u, text(med, 30 * u, FG));
        Paint acc = new Paint();
        acc.setColor(ACCENT);
        c.drawRect(pad, 92 * u, pad + 48 * u, 95 * u, acc);

        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint name = text(med, 19 * u, FG);
        Paint addr = text(reg, 14 * u, SUB);
        Paint info = text(reg, 13 * u, DIM);
        Paint dist = text(med, 20 * u, ACCENT);
        dist.setTextAlign(Paint.Align.RIGHT);
        if (n == 0) c.drawText("No hay farmacias de guardia en el radio elegido", pad, top + 40 * u, text(reg, 18 * u, SUB));
        for (int i = 0; i < n; i++) {
            Pharm.Item it = items.get(i);
            float y = top + i * rowH;
            bg.setColor(i == 0 ? 0xFF13261C : ROW);
            if (i == 0 || i % 2 == 0) c.drawRoundRect(new RectF(pad - 8 * u, y + 3 * u, w - pad + 8 * u, y + rowH - 3 * u), 10 * u, 10 * u, bg);
            float right = 90 * u;
            String nm = it.name.isEmpty() ? "Farmacia" : cap1(it.name);
            c.drawText(ellipsize(nm, name, w - 2 * pad - right), pad, y + 28 * u, name);
            c.drawText(ellipsize(cap1(it.address) + " · " + cap1(it.town), addr, w - 2 * pad - right), pad, y + 49 * u, addr);
            String badge = it.guardNow ? "GUARDIA AHORA" : it.from != null ? "PRÓXIMA GUARDIA" : "24 H";
            Paint bp = text(med, 11 * u, it.guardNow ? 0xFF0E1116 : FG);
            Paint bb = new Paint(Paint.ANTI_ALIAS_FLAG);
            bb.setColor(it.guardNow ? ACCENT : 0xFF2A3440);
            float bw = bp.measureText(badge) + 12 * u;
            c.drawRoundRect(new RectF(pad, y + 56 * u, pad + bw, y + 72 * u), 4 * u, 4 * u, bb);
            c.drawText(badge, pad + 6 * u, y + 68 * u, bp);
            String inf = (it.hours.isEmpty() || it.hours.equals("24 horas") ? "" : it.hours)
                    + (it.phone.isEmpty() ? "" : (it.hours.isEmpty() ? "" : "  ·  ") + "📞 " + it.phone);
            if (!inf.isEmpty()) c.drawText(ellipsize(inf, info, w - 2 * pad - bw - 10 * u), pad + bw + 10 * u, y + 69 * u, info);
            if (!Float.isNaN(it.distM)) c.drawText(String.format(l, "%.1f km", it.distM / 1000f), w - pad, y + 30 * u, dist);
        }
        Paint foot = text(reg, 11 * u, DIM);
        c.drawText(ellipsize("Fuente: Colegio Oficial de Farmacéuticos de Madrid · distancia en línea recta · llama antes de ir",
                foot, w - 2 * pad), pad, h - 16 * u, foot);
        return b;
    }

    static String cap1(String s) {
        if (s == null) return "";
        if (!s.equals(s.toUpperCase(Locale.ROOT))) return s; // ya viene con mayúsculas y minúsculas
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
