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
        int h = height(n, w);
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
            String hrs = it.hours.isEmpty() || it.hours.equals("24 horas") ? "" : it.hours;
            String inf = hrs + (it.phone.isEmpty() ? "" : (hrs.isEmpty() ? "" : "  ·  ") + "📞 " + it.phone);
            if (!inf.isEmpty()) c.drawText(ellipsize(inf, info, w - 2 * pad - bw - 10 * u), pad + bw + 10 * u, y + 69 * u, info);
            if (!Float.isNaN(it.distM)) c.drawText(String.format(l, "%.1f km", it.distM / 1000f), w - pad, y + 30 * u, dist);
        }
        Paint foot = text(reg, 11 * u, DIM);
        c.drawText(ellipsize("Fuente: Colegio Oficial de Farmacéuticos de Madrid · distancia en línea recta · llama antes de ir",
                foot, w - 2 * pad), pad, h - 16 * u, foot);
        return b;
    }

    /** Alto de la página de lista (la de información mide lo mismo). */
    static int height(int n, int w) {
        float u = w / 600f;
        return Math.round(108 * u + Math.max(3, n) * 78 * u + 44 * u);
    }

    static final int NEXT = 0xFF5AB0FF, H24 = 0xFF8B93A1;

    /** Segunda página: mapa con las farmacias numeradas como en la lista e información útil. */
    static Bitmap infoPage(String where, List<Pharm.Item> all, int n, Tiles.MapImg map, int w, int h) {
        float u = w / 600f;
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
        c.drawText("🗺️ Mapa e información", pad, 78 * u, text(med, 30 * u, FG));
        Paint acc = new Paint();
        acc.setColor(ACCENT);
        c.drawRect(pad, 92 * u, pad + 48 * u, 95 * u, acc);

        float infoH = 5 * 30 * u + 12 * u;
        float top = 108 * u, mapH = h - top - infoH - 34 * u;
        if (map != null) {
            c.save();
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(new RectF(pad, top, w - pad, top + mapH), 12 * u, 12 * u, android.graphics.Path.Direction.CW);
            c.clipPath(clip);
            c.drawBitmap(map.bmp, pad, top, null);
            // Chinchetas numeradas (de la última a la primera, para que la 1 quede encima).
            Paint pin = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setColor(0xFF0E1116);
            Paint num = text(med, 14 * u, 0xFF0E1116);
            num.setTextAlign(Paint.Align.CENTER);
            for (int i = Math.min(n, all.size()) - 1; i >= 0; i--) {
                Pharm.Item it = all.get(i);
                float x = pad + map.x(it.lon), y = top + map.y(it.lat);
                pin.setColor(it.guardNow ? ACCENT : it.from != null ? NEXT : H24);
                c.drawCircle(x, y, 15 * u, ring);
                c.drawCircle(x, y, 13 * u, pin);
                c.drawText(String.valueOf(i + 1), x, y + 5 * u, num);
            }
            c.restore();
            Paint att = text(reg, 10 * u, 0xCCFFFFFF);
            att.setTextAlign(Paint.Align.RIGHT);
            c.drawText("© OpenStreetMap", w - pad - 8 * u, top + mapH - 8 * u, att);
        }

        // Información útil.
        int now = 0, next = 0, h24 = 0;
        Pharm.Item nearest = null;
        java.time.LocalDateTime change = null;
        for (Pharm.Item it : all) {
            if (it.guardNow) {
                now++;
                if (nearest == null) nearest = it; // la lista ya va ordenada: primero las de ahora, por distancia
                if (it.to != null && (change == null || it.to.isBefore(change))) change = it.to;
            } else if (it.from != null) {
                next++;
                if (change == null || it.from.isBefore(change)) change = it.from;
            } else if (it.h24) h24++;
        }
        java.time.format.DateTimeFormatter df = java.time.format.DateTimeFormatter.ofPattern("EEE d 'a las' HH:mm", l);
        String[] lines = {
                "🟢 " + now + " de guardia ahora   🔵 " + next + " entran después   ⚪ " + h24 + " abiertas 24 h",
                change == null ? "🔄 Sin cambios de turno previstos en las próximas horas" : "🔄 Próximo cambio de turno: " + change.format(df),
                nearest == null ? "📍 Ninguna de guardia ahora en el radio" : String.format(l, "📍 La más cercana de guardia: %s · %.1f km",
                        cap1(nearest.name.isEmpty() ? nearest.address : nearest.name), nearest.distM / 1000f),
                "📞 Llama antes de ir: el turno puede cambiar · Urgencias: 112",
                "🔎 Buscador oficial: cofm.es/es/buscador-de-farmacias"};
        Paint lp = text(reg, 15 * u, FG);
        float y = top + mapH + 30 * u;
        for (String s : lines) {
            c.drawText(ellipsize(s, lp, w - 2 * pad), pad, y, lp);
            y += 30 * u;
            lp.setColor(SUB);
        }
        Paint foot = text(reg, 11 * u, DIM);
        c.drawText(ellipsize("Fuente: Colegio Oficial de Farmacéuticos de Madrid · mapa © colaboradores de OpenStreetMap",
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
