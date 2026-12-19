package com.tempcercana;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Tarjeta del aviso meteorológico (color del nivel, fenómeno, zona, horas y texto de AEMET). */
final class AlertGif {
    private AlertGif() {}

    static final int W = 600, H = 480;
    static final float K = 1.5f; // se guarda a 900 px
    static final int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573;

    /** Página del aviso; {@code dim} = fotograma atenuado para que la franja parpadee. */
    static Bitmap page(Alerts.Alert a, String tag, int index, int total, boolean dim) {
        Bitmap b = Bitmap.createBitmap(Math.round(W * K), Math.round(H * K), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(K, K);
        c.drawColor(BG);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);
        float pad = 24;
        int col = a.color();
        if (dim) col = mix(col, BG, 0.35f);
        boolean darkText = a.level <= 3; // amarillo/naranja: texto oscuro; rojo: blanco

        Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
        band.setColor(col);
        c.drawRect(0, 0, W, 168, band);
        int tc = darkText ? 0xFF111111 : 0xFFFFFFFF;
        Paint cap = text(med, 13, darkText ? 0xCC111111 : 0xCCFFFFFF);
        cap.setLetterSpacing(0.12f);
        c.drawText(ellipsize(("Aviso de AEMET" + (tag.isEmpty() ? "" : " · " + tag)).toUpperCase(new Locale("es", "ES")), cap, W - 2 * pad - 110), pad, 32, cap);
        Paint capR = text(med, 13, darkText ? 0xCC111111 : 0xCCFFFFFF);
        capR.setTextAlign(Paint.Align.RIGHT);
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", new Locale("es", "ES")).format(new Date()) + (total > 1 ? "  " + (index + 1) + "/" + total : ""),
                W - pad, 32, capR);
        c.drawText(a.typeEmoji(), pad, 118, text(reg, 64, tc));
        c.drawText("AVISO " + a.levelName().toUpperCase(new Locale("es", "ES")), pad + 92, 92, text(bold, 38, tc));
        c.drawText(ellipsize("por " + a.typeName(), text(med, 26, tc), W - pad * 2 - 92), pad + 92, 130, text(med, 26, tc));

        float y = 206;
        Paint info = text(med, 19, FG);
        c.drawText(ellipsize("📍 " + (a.zone.isEmpty() ? "Zona" : a.zone), info, W - 2 * pad), pad, y, info);
        y += 34;
        c.drawText(ellipsize("🕒 " + cap1(Alerts.when(a)), info, W - 2 * pad), pad, y, info);
        y += 22;
        Paint sep = new Paint();
        sep.setColor(0xFF1F242C);
        c.drawRect(pad, y, W - pad, y + 1, sep);
        y += 34;

        // Texto de AEMET: lo que se espera (descripción) y, si cabe, la recomendación.
        Paint body = text(reg, 20, FG);
        float bottom = H - 44, lh = 28;
        String desc = a.description.isEmpty() ? (a.headline.isEmpty() ? a.event : a.headline) : a.description;
        for (String l : wrap(desc, body, W - 2 * pad)) {
            if (y > bottom - lh) break;
            c.drawText(l, pad, y, body);
            y += lh;
        }
        if (!a.instruction.isEmpty() && y < bottom - 2 * lh) {
            y += 8;
            Paint ins = text(reg, 16, SUB);
            for (String l : wrap("ℹ️ " + a.instruction, ins, W - 2 * pad)) {
                if (y > bottom - 22) break;
                c.drawText(l, pad, y, ins);
                y += 22;
            }
        }
        Paint foot = text(reg, 11, DIM);
        c.drawText(ellipsize("Fuente: AEMET (vía MeteoAlarm) · consulta aemet.es para la información oficial", foot, W - 2 * pad), pad, H - 16, foot);
        Paint stripe = new Paint();
        stripe.setColor(a.color());
        c.drawRect(0, H - 6, W, H, stripe);
        return b;
    }

    static List<Bitmap> frames(List<Alerts.Alert> alerts, String tag) {
        List<Bitmap> out = new ArrayList<>();
        for (int i = 0; i < alerts.size(); i++) {
            Alerts.Alert a = alerts.get(i);
            Bitmap on = page(a, tag, i, alerts.size(), false), off = page(a, tag, i, alerts.size(), true);
            for (int k = 0; k < 3; k++) { out.add(on); out.add(off); }
            out.add(on);
        }
        return out;
    }

    private static int mix(int a, int b, float t) {
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    static String cap1(String s) {
        return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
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

    static List<String> wrap(String text, Paint p, float max) {
        List<String> out = new ArrayList<>();
        for (String para : text.replace("\r", "").split("\n")) {
            StringBuilder line = new StringBuilder();
            for (String w : para.trim().split("\\s+")) {
                if (w.isEmpty()) continue;
                String t = line.length() == 0 ? w : line + " " + w;
                if (p.measureText(t) <= max) { line.setLength(0); line.append(t); }
                else { if (line.length() > 0) out.add(line.toString()); line.setLength(0); line.append(w); }
            }
            if (line.length() > 0) out.add(line.toString());
        }
        return out;
    }
}
