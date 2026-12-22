package com.tempcercana.trafico;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Panel inferior del GIF: tiempos de viaje a los destinos e incidencias cercanas. */
final class TrafficGif {
    private TrafficGif() {}

    static final int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573, ROW = 0xFF161B22,
            ACCENT = 0xFFFFB04A, GOOD = 0xFF3DDC84, WARN = 0xFFFFB04A, BAD = 0xFFFF5C5C;

    /** Alto común de las dos páginas de abajo (tiempos e incidencias), para que no salte al alternar. */
    static int height(int nDests, int nInc, int w) {
        float u = w / 600f;
        float rowH = (nDests > 8 ? 34 : 40) * u;
        float times = 70 * u + Math.max(1, nDests) * rowH + 34 * u;
        float incs = 70 * u + Math.max(1, Math.min(6, nInc)) * 40 * u + 34 * u;
        return Math.round(Math.max(times, incs));
    }

    private static Canvas header(Bitmap b, String where, String title, float u) {
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        Locale l = new Locale("es", "ES");
        float pad = 24 * u;
        int w = b.getWidth();
        Paint cap = text(Typeface.create("sans-serif-medium", Typeface.NORMAL), 13 * u, SUB);
        cap.setLetterSpacing(0.12f);
        c.drawText(ellipsize(("Tráfico · " + where).toUpperCase(l), cap, w - 2 * pad - 110 * u), pad, 28 * u, cap);
        Paint capR = text(Typeface.create("sans-serif-medium", Typeface.NORMAL), 13 * u, SUB);
        capR.setTextAlign(Paint.Align.RIGHT);
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", l).format(new Date()), w - pad, 28 * u, capR);
        c.drawText(title, pad, 58 * u, text(Typeface.create("sans-serif-medium", Typeface.NORMAL), 24 * u, FG));
        return c;
    }

    private static void footer(Canvas c, String note, int w, int h, float u) {
        Paint foot = text(Typeface.create("sans-serif", Typeface.NORMAL), 11 * u, DIM);
        c.drawText(ellipsize(note, foot, w - 48 * u), 24 * u, h - 12 * u, foot);
    }

    /** Página de tiempos de viaje. */
    static Bitmap times(String where, List<Traffic.Dest> dests, String note, int w, int h) {
        float u = w / 600f;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = header(b, where, "🚦 Tiempo de viaje", u);
        Locale l = new Locale("es", "ES");
        float pad = 24 * u, hdr = 70 * u;
        int nd = dests.size();
        float rowH = (nd > 8 ? 34 : 40) * u, k = rowH / (40 * u);
        Paint name = text(Typeface.create("sans-serif", Typeface.NORMAL), 17 * u * Math.min(1, k + 0.05f), FG);
        Paint mins = text(Typeface.create("sans-serif", Typeface.NORMAL), 21 * u * k, FG);
        mins.setTextAlign(Paint.Align.RIGHT);
        Paint badge = text(Typeface.create("sans-serif-medium", Typeface.NORMAL), 13 * u, GOOD);
        badge.setTextAlign(Paint.Align.RIGHT);
        Paint bgRow = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgRow.setColor(ROW);
        if (nd == 0) c.drawText("Añade destinos en Ajustes", pad, hdr + 26 * u, text(Typeface.create("sans-serif", Typeface.NORMAL), 16 * u, SUB));
        // Columnas: IDA y VUELTA; los minutos cambian de color con el retraso (verde, naranja, rojo).
        float colV = w - pad, colI = w - pad - 120 * u;
        Paint head = text(Typeface.create("sans-serif-medium", Typeface.NORMAL), 11 * u, DIM);
        head.setLetterSpacing(0.12f);
        head.setTextAlign(Paint.Align.RIGHT);
        c.drawText("IDA", colI, hdr - 4 * u, head);
        c.drawText("VUELTA", colV, hdr - 4 * u, head);
        for (int i = 0; i < nd; i++) {
            Traffic.Dest d = dests.get(i);
            float y = hdr + i * rowH, base = y + rowH * 0.65f;
            if (i % 2 == 0) c.drawRoundRect(new RectF(pad - 8 * u, y + 2 * u, w - pad + 8 * u, y + rowH - 2 * u), 8 * u, 8 * u, bgRow);
            c.drawText(ellipsize(d.name, name, w - 2 * pad - 250 * u), pad, base, name);
            cell(c, d.liveMin, d.delayMin, colI, base, mins, badge, u, l, d.cached);
            cell(c, d.backMin, d.backDelay, colV, base, mins, badge, u, l, d.cached);
        }
        footer(c, note, w, h, u);
        return b;
    }

    /** Una celda "12 min +5" alineada a la derecha en x: color por retraso. */
    private static void cell(Canvas c, int min, int delay, float x, float base, Paint mins, Paint badge, float u, Locale l, boolean approx) {
        if (min < 0) {
            badge.setColor(DIM);
            c.drawText("sin dato", x, base, badge);
            return;
        }
        int col = delay >= 5 ? BAD : delay >= 2 ? WARN : GOOD;
        String bs = delay >= 1 ? String.format(l, "+%d", delay) : "";
        float bw = 0;
        if (!bs.isEmpty()) {
            badge.setColor(col);
            c.drawText(bs, x, base, badge);
            bw = badge.measureText(bs) + 6 * u;
        }
        mins.setColor(delay >= 2 ? col : FG); // los minutos se tiñen cuando el retraso es notable
        c.drawText((approx ? "≈" : "") + min + " min", x - bw, base + 2 * u, mins);
    }

    /** Página de incidencias cercanas (hasta 6). */
    static Bitmap incidents(String where, List<Traffic.Incident> inc, String note, int w, int h) {
        float u = w / 600f;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = header(b, where, "⚠️ Incidencias en carreteras", u);
        Locale l = new Locale("es", "ES");
        float pad = 24 * u, hdr = 70 * u, incH = 40 * u;
        int ni = Math.min(6, inc.size());
        Paint iw = text(Typeface.create("sans-serif-medium", Typeface.NORMAL), 16 * u, FG);
        Paint id = text(Typeface.create("sans-serif", Typeface.NORMAL), 12 * u, SUB);
        if (ni == 0) c.drawText("Sin incidencias en las carreteras cercanas ✅", pad, hdr + 30 * u, text(Typeface.create("sans-serif", Typeface.NORMAL), 18 * u, GOOD));
        for (int i = 0; i < ni; i++) {
            Traffic.Incident in = inc.get(i);
            float y = hdr + i * incH;
            String head = in.icon + " " + (in.road.isEmpty() ? "" : in.road + " · ") + Traffic.label(in)
                    + (in.delayMin > 0 ? String.format(l, " (+%d min)", in.delayMin) : "");
            c.drawText(ellipsize(head, iw, w - 2 * pad), pad, y + 18 * u, iw);
            String sub = (in.where.isEmpty() ? "" : in.where + " · ") + String.format(l, "a %.1f km", in.distM / 1000f);
            c.drawText(ellipsize(sub, id, w - 2 * pad - 24 * u), pad + 24 * u, y + 34 * u, id);
        }
        footer(c, note, w, h, u);
        return b;
    }

    static Paint text(Typeface tf, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(tf);
        p.setTextSize(size);
        p.setColor(color);
        return p;
    }

    static String ellipsize(String s, Paint p, float max) {
        if (p.measureText(s) <= max) return s;
        while (s.length() > 1 && p.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s.trim() + "…";
    }

    /** Rótulo sobre una imagen (cámara o mapa): fondo oscuro translúcido arriba a la izquierda. */
    static Bitmap label(Bitmap src, String text) {
        Bitmap b = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(b);
        float u = b.getWidth() / 600f;
        Paint p = text(Typeface.create("sans-serif-medium", Typeface.NORMAL), 14 * u, 0xFFFFFFFF);
        float tw = p.measureText(text);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(0xB30E1116);
        c.drawRoundRect(new RectF(10 * u, 10 * u, 26 * u + tw, 36 * u), 6 * u, 6 * u, bg);
        c.drawText(text, 18 * u, 28 * u, p);
        return b.copy(Bitmap.Config.RGB_565, false);
    }
}
