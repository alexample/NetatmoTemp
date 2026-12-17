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
    /** Escala de salida: se dibuja en 600 px lógicos y se guarda a 900 px. */
    static final float K = 1.5f;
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
        Bitmap b = Bitmap.createBitmap(Math.round(W * K), Math.round(H * K), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(K, K);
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
                for (String l : wrap(a.full(), at, W - 2 * pad)) {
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

    /** Página con el aviso (o avisos) de Renfe completo: el tamaño de letra se ajusta para que quepa entero. */
    static Bitmap alertCard(String line, List<Renfe.Alert> alerts) {
        Bitmap b = Bitmap.createBitmap(Math.round(W * K), Math.round(H * K), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(K, K);
        c.drawColor(BG);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        float pad = 24;
        Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        badge.setColor(LINE_COLOR);
        c.drawRoundRect(new RectF(pad, 22, pad + 74, 70), 12, 12, badge);
        Paint lt = text(med, 28, 0xFF111111);
        lt.setTextAlign(Paint.Align.CENTER);
        c.drawText(line.toUpperCase(ES).replace("C5", "C-5"), pad + 37, 56, lt);
        c.drawText("📢 Aviso de Renfe", pad + 90, 46, text(med, 22, FG));
        c.drawText(new SimpleDateFormat("dd/MM HH:mm", ES).format(new Date()), pad + 90, 68, text(reg, 14, SUB));
        Paint sep = new Paint();
        sep.setColor(0xFF1F242C);
        c.drawRect(pad, 88, W - pad, 89, sep);

        float top = 112, bottom = H - 36, maxW = W - 2 * pad;
        // Mayor tamaño de letra con el que caben todos los avisos.
        float size = 12;
        for (float sz = 24; sz >= 12; sz -= 1) {
            if (alertsHeight(alerts, sz, maxW, reg, med) <= bottom - top) { size = sz; break; }
        }
        float y = top;
        Paint kp = text(med, Math.max(12, size * 0.8f), 0xFFFFD58A);
        Paint kbg = new Paint(Paint.ANTI_ALIAS_FLAG);
        kbg.setColor(0xFF5B3C0C);
        Paint tp = text(reg, size, FG);
        float lh = size * 1.38f;
        for (Renfe.Alert a : alerts) {
            String k = a.kind();
            if (!k.isEmpty()) {
                float kh = kp.getTextSize() * 1.6f;
                float kw = kp.measureText(k) + 16;
                c.drawRoundRect(new RectF(pad, y, pad + Math.min(kw, maxW), y + kh), 6, 6, kbg);
                c.drawText(k, pad + 8, y + kh * 0.7f, kp);
                y += kh + 8;
            }
            for (String l : wrap(a.text.trim(), tp, maxW)) {
                if (y + lh > bottom + lh * 0.3f) break;
                c.drawText(l, pad, y + size, tp);
                y += lh;
            }
            y += lh * 0.6f;
        }
        Paint foot = text(reg, 11, DIM);
        c.drawText("Fuente: Renfe, datos abiertos en tiempo real (GTFS-RT)", pad, H - 14, foot);
        return b;
    }

    private static float alertsHeight(List<Renfe.Alert> alerts, float size, float maxW, Typeface reg, Typeface med) {
        Paint tp = text(reg, size, FG);
        float kh = Math.max(12, size * 0.8f) * 1.6f + 8, h = 0;
        for (Renfe.Alert a : alerts) {
            if (!a.kind().isEmpty()) h += kh;
            h += wrap(a.text.trim(), tp, maxW).size() * size * 1.38f + size * 1.38f * 0.6f;
        }
        return h;
    }

    /** Tarjeta centrada en las estaciones vigiladas: próximos trenes en cada una, con su retraso. */
    static Bitmap stationsCard(String line, String targets, List<Renfe.Alert> alerts, List<Stations.Arrival> arr, int minDelay) {
        Bitmap b = Bitmap.createBitmap(Math.round(W * K), Math.round(H * K), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(K, K);
        c.drawColor(BG);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        float pad = 24;
        Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        badge.setColor(LINE_COLOR);
        c.drawRoundRect(new RectF(pad, 22, pad + 74, 70), 12, 12, badge);
        Paint lt = text(med, 28, 0xFF111111);
        lt.setTextAlign(Paint.Align.CENTER);
        c.drawText(line.toUpperCase(ES).replace("C5", "C-5"), pad + 37, 56, lt);
        c.drawText(ellipsize(targets, text(med, 22, FG), W - pad - 300), pad + 90, 46, text(med, 22, FG));
        c.drawText("Próximos trenes · " + new SimpleDateFormat("dd/MM HH:mm", ES).format(new Date()), pad + 90, 68, text(reg, 14, SUB));
        int late = 0, canceled = 0;
        for (Stations.Arrival a : arr) { if (a.canceled) canceled++; else if (a.delayMin >= minDelay) late++; }
        String state;
        int stCol;
        if (!alerts.isEmpty() || canceled > 0) { state = "⚠️ Incidencias"; stCol = BAD; }
        else if (late > 0) { state = "⏱️ Retrasos"; stCol = WARN; }
        else { state = "✅ A su hora"; stCol = GOOD; }
        Paint stp = text(med, 18, stCol);
        stp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(state, W - pad, 52, stp);
        Paint sep = new Paint();
        sep.setColor(0xFF1F242C);
        c.drawRect(pad, 88, W - pad, 89, sep);
        float y = 116;
        if (!alerts.isEmpty()) {
            Paint at = text(reg, 14, FG);
            for (Renfe.Alert a : alerts) {
                for (String l : wrap("📢 " + a.full(), at, W - 2 * pad)) {
                    if (y > 230) break;
                    c.drawText(l, pad, y, at);
                    y += 19;
                }
                y += 6;
                if (y > 230) break;
            }
            y += 4;
        }
        // Una columna por estación.
        List<String> st = new ArrayList<>();
        for (Stations.Arrival a : arr) if (!st.contains(a.station)) st.add(a.station);
        if (st.isEmpty()) st.add(targets);
        int ncol = Math.min(2, st.size());
        float colW = (W - 2 * pad - (ncol - 1) * 16) / ncol;
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", ES);
        Paint rowBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        rowBg.setColor(ROW);
        for (int k = 0; k < ncol; k++) {
            float x0 = pad + k * (colW + 16), yy = y;
            c.drawText(ellipsize("🚉 " + st.get(k), text(med, 18, FG), colW), x0, yy + 4, text(med, 18, FG));
            yy += 16;
            int shown = 0;
            for (Stations.Arrival a : arr) {
                if (!a.station.equals(st.get(k))) continue;
                if (yy > H - 60) break;
                if (shown % 2 == 0) c.drawRoundRect(new RectF(x0 - 6, yy, x0 + colW + 6, yy + 44), 8, 8, rowBg);
                int col = a.canceled ? BAD : a.delayMin >= 10 ? BAD : a.delayMin >= minDelay ? WARN : a.delayMin >= 1 ? SUB : GOOD;
                Paint tm = text(med, 18, a.delayMin >= minDelay || a.canceled ? col : FG);
                c.drawText(hm.format(new Date(a.eta)), x0 + 4, yy + 21, tm);
                Paint dl = text(med, 14, col);
                dl.setTextAlign(Paint.Align.RIGHT);
                c.drawText(a.canceled ? "cancelado" : a.delayMin > 0 ? "+" + a.delayMin + " min" : "a su hora", x0 + colW, yy + 20, dl);
                c.drawText(ellipsize("→ " + (a.headsign.isEmpty() ? "tren " + a.number : a.headsign), text(reg, 12, SUB), colW - 8),
                        x0 + 4, yy + 38, text(reg, 12, SUB));
                yy += 48;
                shown++;
            }
            if (shown == 0) c.drawText("Sin trenes en la próxima hora", x0, yy + 22, text(reg, 14, SUB));
        }
        Paint foot = text(reg, 11, DIM);
        c.drawText("Fuente: Renfe, datos abiertos (horario + tiempo real) · hora prevista con el retraso", pad, H - 14, foot);
        return b;
    }

    static String stationsTweet(String line, String targets, List<Renfe.Alert> alerts, List<Stations.Arrival> arr, int minDelay) {
        String L = line.toUpperCase(ES).replace("C5", "C-5");
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", ES);
        String head = "🚆 " + L + " en " + targets + " · " + hm.format(new Date());
        List<String> st = new ArrayList<>();
        for (Stations.Arrival a : arr) if (!st.contains(a.station)) st.add(a.station);
        for (int per = 4; per >= 1; per--) {
            for (int cut = 200; cut >= 40; cut -= 40) {
                StringBuilder b = new StringBuilder(head);
                for (String s : st) {
                    List<String> items = new ArrayList<>();
                    for (Stations.Arrival a : arr) {
                        if (!a.station.equals(s) || (!a.canceled && a.delayMin < minDelay)) continue;
                        if (items.size() >= per) break;
                        String dest = a.headsign.isEmpty() ? "" : " → " + a.headsign;
                        items.add(hm.format(new Date(a.eta)) + dest + (a.canceled ? " (cancelado)" : " (+" + a.delayMin + ")"));
                    }
                    if (!items.isEmpty()) b.append("\n🚉 ").append(s).append(": ").append(String.join(" · ", items));
                }
                for (Renfe.Alert a : alerts) {
                    String k = a.kind();
                    b.append("\n⚠️ ").append(k.isEmpty() ? "" : k + ": ").append(a.text.length() > cut ? a.text.substring(0, cut).trim() + "…" : a.text);
                }
                if (b.toString().equals(head)) b.append("\n✅ Trenes a su hora");
                b.append("\n#CercaníasMadrid #").append(L.replace("-", "")).append(" #Alcorcón");
                if (xLength(b.toString()) <= 280) return b.toString();
            }
        }
        return head;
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
                String k = a.kind();
                b.append("\n⚠️ ").append(k.isEmpty() ? "" : k + ": ").append(t);
            }
            if (!delays.isEmpty()) b.append("\n").append(delays);
            b.append("\n#CercaníasMadrid #").append(L.replace("-", ""));
            if (xLength(b.toString()) <= 280) return b.toString();
        }
        return head + (delays.isEmpty() ? "" : "\n" + delays);
    }

    /**
     * Texto del tuit: el aviso de Renfe tal cual (primero los nuevos), recortando lo justo para no pasar de 280.
     * Sin avisos (solo al comprobar a mano) dice que no hay ninguno.
     */
    static String alertTweet(String line, List<Renfe.Alert> news, List<Renfe.Alert> all) {
        String L = line.toUpperCase(ES).replace("C5", "C-5");
        String head = "🚆 Cercanías " + L + " · " + new SimpleDateFormat("dd/MM HH:mm", ES).format(new Date());
        String tags = "\n#CercaníasMadrid #" + L.replace("-", "");
        List<Renfe.Alert> list = new ArrayList<>(news);
        for (Renfe.Alert a : all) if (!list.contains(a)) list.add(a);
        if (list.isEmpty()) return head + "\n✅ Sin avisos de Renfe en la línea" + tags;
        for (int keep = list.size(); keep >= 1; keep--) {
            for (int cut = 1000; cut >= 30; cut -= 5) {
                StringBuilder b = new StringBuilder(head);
                for (int i = 0; i < keep; i++) {
                    Renfe.Alert a = list.get(i);
                    String t = a.text.trim();
                    if (t.length() > cut) t = t.substring(0, cut).trim() + "…";
                    String k = a.kind();
                    b.append("\n⚠️ ").append(k.isEmpty() ? "" : k + ": ").append(t);
                }
                String withTags = b + tags;
                if (xLength(withTags) <= 280) return withTags;
                if (xLength(b.toString()) <= 280 && cut <= 60) return b.toString();
            }
        }
        return head;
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
