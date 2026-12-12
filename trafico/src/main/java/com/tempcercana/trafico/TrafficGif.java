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

    static Bitmap panel(String where, List<Traffic.Dest> dests, List<Traffic.Incident> inc, String note, int w) {
        float u = w / 600f;
        int nd = dests.size(), ni = Math.min(3, inc.size());
        float rowH = 40 * u, incH = 36 * u;
        float hdr = 70 * u;
        float incTop = hdr + Math.max(1, nd) * rowH + 18 * u;
        int h = Math.round(incTop + 26 * u + Math.max(1, ni) * incH + 30 * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        Locale l = new Locale("es", "ES");
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        float pad = 24 * u;

        Paint cap = text(med, 13 * u, SUB);
        cap.setLetterSpacing(0.12f);
        c.drawText(ellipsize(("Tráfico · " + where).toUpperCase(l), cap, w - 2 * pad - 110 * u), pad, 28 * u, cap);
        Paint capR = text(med, 13 * u, SUB);
        capR.setTextAlign(Paint.Align.RIGHT);
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", l).format(new Date()), w - pad, 28 * u, capR);
        c.drawText("🚦 Tiempo de viaje", pad, 58 * u, text(med, 24 * u, FG));

        Paint name = text(reg, 17 * u, FG);
        Paint mins = text(light, 24 * u, FG);
        mins.setTextAlign(Paint.Align.RIGHT);
        Paint badge = text(med, 13 * u, GOOD);
        badge.setTextAlign(Paint.Align.RIGHT);
        Paint bgRow = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgRow.setColor(ROW);
        if (nd == 0) c.drawText("Añade destinos en Ajustes", pad, hdr + 26 * u, text(reg, 16 * u, SUB));
        for (int i = 0; i < nd; i++) {
            Traffic.Dest d = dests.get(i);
            float y = hdr + i * rowH;
            if (i % 2 == 0) c.drawRoundRect(new RectF(pad - 8 * u, y + 2 * u, w - pad + 8 * u, y + rowH - 2 * u), 8 * u, 8 * u, bgRow);
            c.drawText(ellipsize(d.name, name, w - 2 * pad - 210 * u), pad, y + 26 * u, name);
            if (d.liveMin < 0) {
                badge.setColor(DIM);
                c.drawText(d.error.isEmpty() ? "sin dato" : "sin dato", w - pad, y + 26 * u, badge);
                continue;
            }
            int col = d.delayMin >= 5 ? BAD : d.delayMin >= 2 ? WARN : GOOD;
            String bs = d.delayMin >= 1 ? String.format(l, "+%d min", d.delayMin) : "normal";
            badge.setColor(col);
            float bw = badge.measureText(bs);
            c.drawText(bs, w - pad, y + 26 * u, badge);
            mins.setColor(d.delayMin >= 5 ? BAD : FG);
            c.drawText(d.liveMin + " min", w - pad - bw - 14 * u, y + 29 * u, mins);
        }

        c.drawText("Incidencias cercanas", pad, incTop + 4 * u, text(med, 17 * u, FG));
        Paint iw = text(med, 15 * u, FG), id = text(reg, 12 * u, SUB);
        if (ni == 0) c.drawText("Sin incidencias en la zona ✅", pad, incTop + 34 * u, text(reg, 15 * u, GOOD));
        for (int i = 0; i < ni; i++) {
            Traffic.Incident in = inc.get(i);
            float y = incTop + 14 * u + i * incH;
            String head = in.icon + " " + (in.road.isEmpty() ? "" : in.road + " · ") + in.what
                    + (in.delayMin > 0 ? String.format(l, " (+%d min)", in.delayMin) : "");
            c.drawText(ellipsize(head, iw, w - 2 * pad), pad, y + 16 * u, iw);
            String sub = (in.where.isEmpty() ? "" : in.where + " · ") + String.format(l, "a %.1f km", in.distM / 1000f);
            c.drawText(ellipsize(sub, id, w - 2 * pad), pad + 22 * u, y + 31 * u, id);
        }
        Paint foot = text(reg, 11 * u, DIM);
        c.drawText(ellipsize(note, foot, w - 2 * pad), pad, h - 12 * u, foot);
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
