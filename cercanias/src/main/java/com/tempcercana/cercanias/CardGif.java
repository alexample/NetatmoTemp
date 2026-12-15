package com.tempcercana.cercanias;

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

/** Tarjeta de la línea: avisos de Renfe y trenes con retraso, con el estilo de las otras apps. */
final class CardGif {
    private CardGif() {}

    static final int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573, ROW = 0xFF161B22,
            GOOD = 0xFF3DDC84, WARN = 0xFFFFB04A, BAD = 0xFFFF5C5C, LINE_COLOR = 0xFFF2C200; // C-5: amarillo
    static final int W = 600, H = 600;
    private static final Locale ES = new Locale("es", "ES");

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

    static List<String> wrap(String s, Paint p, float max) {
        List<String> out = new ArrayList<>();
        for (String para : s.split("\n")) {
            StringBuilder line = new StringBuilder();
            for (String w : para.split(" ")) {
                String t = line.length() == 0 ? w : line + " " + w;
                if (p.measureText(t) > max && line.length() > 0) { out.add(line.toString()); line = new StringBuilder(w); }
                else line = new StringBuilder(t);
            }
            if (line.length() > 0) out.add(line.toString());
        }
        return out;
    }

    static Bitmap card(String line, List<Renfe.Alert> alerts, List<Renfe.Train> trains, int minDelayMin) {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        float pad = 24;
        // Cabecera: distintivo de la línea.
        Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        badge.setColor(LINE_COLOR);
        c.drawRoundRect(new RectF(pad, 22, pad + 74, 70), 12, 12, badge);
        Paint lt = text(med, 28, 0xFF111111);
        lt.setTextAlign(Paint.Align.CENTER);
        c.drawText(line.toUpperCase(ES).replace("C5", "C-5"), pad + 37, 56, lt);
        c.drawText("Cercanías Madrid", pad + 90, 46, text(med, 22, FG));
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", ES).format(new Date()), pad + 90, 68, text(reg, 14, SUB));
        int late = 0, canceled = 0, maxMin = 0;
        for (Renfe.Train t : trains) {
            if (t.canceled) canceled++;
            else if (t.delaySec >= minDelayMin * 60) late++;
            maxMin = Math.max(maxMin, t.delaySec / 60);
        }
        // Estado general.
        String state;
        int stCol;
        if (!alerts.isEmpty() || canceled > 0 || maxMin >= 15) { state = "⚠️ Incidencias"; stCol = BAD; }
        else if (late > 0) { state = "⏱️ Retrasos"; stCol = WARN; }
        else { state = "✅ Servicio normal"; stCol = GOOD; }
        Paint stp = text(med, 18, stCol);
        stp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(state, W - pad, 52, stp);
        Paint sep = new Paint();
        sep.setColor(0xFF1F242C);
        c.drawRect(pad, 88, W - pad, 89, sep);

        float y = 120;
        // Avisos de Renfe.
        if (!alerts.isEmpty()) {
            c.drawText("📢 Avisos de Renfe", pad, y, text(med, 18, FG));
            y += 26;
            Paint at = text(reg, 15, FG);
            for (Renfe.Alert a : alerts) {
                for (String l : wrap(a.text, at, W - 2 * pad)) {
                    if (y > H - 200) break;
                    c.drawText(l, pad, y, at);
                    y += 21;
                }
                y += 8;
                if (y > H - 200) break;
            }
            y += 6;
        }
        // Resumen de retrasos.
        Paint big = text(light, 40, late + canceled > 0 ? WARN : GOOD);
        c.drawText(String.valueOf(late), pad, y + 34, big);
        float bx = pad + big.measureText(String.valueOf(late)) + 10;
        c.drawText(String.format(ES, "de %d trenes con %d min o más de retraso", trains.size(), minDelayMin), bx, y + 22, text(reg, 15, SUB));
        c.drawText(canceled > 0 ? canceled + " cancelados · máx. " + maxMin + " min" : "Retraso máximo: " + maxMin + " min", bx, y + 42, text(reg, 15, SUB));
        y += 66;
        // Trenes con más retraso.
        Paint rowBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        rowBg.setColor(ROW);
        Paint tn = text(reg, 16, FG);
        Paint td = text(med, 16, FG);
        td.setTextAlign(Paint.Align.RIGHT);
        int shown = 0;
        for (Renfe.Train t : trains) {
            if (!t.canceled && t.delaySec < 60) break;
            if (y > H - 50) break;
            if (shown % 2 == 0) c.drawRoundRect(new RectF(pad - 8, y, W - pad + 8, y + 32), 8, 8, rowBg);
            c.drawText("🚆 Tren " + t.number, pad, y + 22, tn);
            int m = t.delaySec / 60;
            td.setColor(t.canceled ? BAD : m >= 10 ? BAD : m >= minDelayMin ? WARN : SUB);
            c.drawText(t.canceled ? "cancelado" : "+" + m + " min", W - pad, y + 22, td);
            y += 34;
            shown++;
        }
        if (shown == 0) c.drawText("Todos los trenes circulan a su hora", pad, y + 20, text(reg, 16, GOOD));
        Paint foot = text(reg, 11, DIM);
        c.drawText("Fuente: Renfe, datos abiertos en tiempo real (GTFS-RT) · retraso respecto al horario", pad, H - 14, foot);
        return b;
    }

    static String tweet(String line, List<Renfe.Alert> alerts, List<Renfe.Train> trains, int minDelayMin) {
        String L = line.toUpperCase(ES).replace("C5", "C-5");
        int late = 0, canceled = 0, maxMin = 0;
        for (Renfe.Train t : trains) {
            if (t.canceled) canceled++;
            else if (t.delaySec >= minDelayMin * 60) late++;
            maxMin = Math.max(maxMin, t.delaySec / 60);
        }
        String head = "🚆 Cercanías Madrid " + L + " · " + new SimpleDateFormat("HH:mm", ES).format(new Date());
        String delays = late + canceled == 0 ? "" : String.format(ES, "⏱️ %d trenes con retraso de %d min o más (máx. %d min)%s",
                late, minDelayMin, maxMin, canceled > 0 ? " · " + canceled + " cancelados" : "");
        for (int cut = 400; cut >= 40; cut -= 20) {
            StringBuilder b = new StringBuilder(head);
            for (Renfe.Alert a : alerts) {
                String t = a.text.length() > cut ? a.text.substring(0, cut).trim() + "…" : a.text;
                b.append("\n⚠️ ").append(t);
            }
            if (!delays.isEmpty()) b.append("\n").append(delays);
            b.append("\n#CercaníasMadrid #").append(L.replace("-", ""));
            if (xLength(b.toString()) <= 280) return b.toString();
        }
        return head + (delays.isEmpty() ? "" : "\n" + delays);
    }

    static int xLength(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            n += (cp > 0x2000) ? 2 : 1;
            i += Character.charCount(cp);
        }
        return n;
    }
}
