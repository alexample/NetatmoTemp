package com.tempcercana.sismo;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Páginas del GIF de un terremoto: mapa cercano, mapa de España y gráfica de actividad. */
final class QuakeGif {
    private QuakeGif() {}

    static final int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573, LINE = 0xFF1F242C;
    static final int W = 600, MAP_H = 330, CARD_H = 250;
    /** Escala de salida: se dibuja en 600 px lógicos y se guarda a 900 px. */
    static final float K = 1.5f;
    private static final Locale ES = new Locale("es", "ES");

    static int magColor(double m) {
        if (m >= 5) return 0xFFB71C1C;
        if (m >= 4) return 0xFFE53935;
        if (m >= 3.5) return 0xFFF4511E;
        if (m >= 3) return 0xFFFB8C00;
        return 0xFFF9A825;
    }

    // ---------- Textos ----------

    private static final Map<String, String> PROV = new HashMap<>();
    private static final Map<String, String> DIR = new HashMap<>();
    static {
        String[] p = {"A", "Alicante", "AB", "Albacete", "AL", "Almería", "AV", "Ávila", "B", "Barcelona", "BA", "Badajoz",
                "BI", "Bizkaia", "BU", "Burgos", "C", "A Coruña", "CA", "Cádiz", "CC", "Cáceres", "CE", "Ceuta", "CO", "Córdoba",
                "CR", "Ciudad Real", "CS", "Castellón", "CU", "Cuenca", "GC", "Las Palmas", "GE", "Girona", "GI", "Girona",
                "GR", "Granada", "GU", "Guadalajara", "H", "Huelva", "HU", "Huesca", "IB", "Baleares", "PM", "Baleares", "J", "Jaén",
                "L", "Lleida", "LE", "León", "LO", "La Rioja", "LU", "Lugo", "M", "Madrid", "MA", "Málaga", "ML", "Melilla",
                "MU", "Murcia", "NA", "Navarra", "O", "Asturias", "OU", "Ourense", "P", "Palencia", "PO", "Pontevedra",
                "S", "Cantabria", "SA", "Salamanca", "SE", "Sevilla", "SG", "Segovia", "SO", "Soria", "SS", "Gipuzkoa",
                "T", "Tarragona", "TE", "Teruel", "TF", "Santa Cruz de Tenerife", "TO", "Toledo", "V", "Valencia",
                "VA", "Valladolid", "VI", "Álava", "Z", "Zaragoza", "ZA", "Zamora"};
        for (int i = 0; i < p.length; i += 2) PROV.put(p[i], p[i + 1]);
        String[] d = {"N", "Norte", "S", "Sur", "E", "Este", "W", "Oeste", "NE", "Noreste", "NW", "Noroeste",
                "SE", "Sureste", "SW", "Suroeste", "NNE", "Norte-noreste", "ENE", "Este-noreste", "ESE", "Este-sureste",
                "SSE", "Sur-sureste", "SSW", "Sur-suroeste", "WSW", "Oeste-suroeste", "WNW", "Oeste-noroeste", "NNW", "Norte-noroeste"};
        for (int i = 0; i < d.length; i += 2) DIR.put(d[i], d[i + 1]);
    }

    private static String cap(String s) {
        StringBuilder b = new StringBuilder();
        boolean start = true;
        for (char ch : s.toLowerCase(ES).toCharArray()) {
            b.append(start ? Character.toUpperCase(ch) : ch);
            start = ch == ' ' || ch == '-' || ch == '(' || ch == '\'';
        }
        return b.toString().replace(" De ", " de ").replace(" Del ", " del ").replace(" La ", " la ").replace(" El ", " el ");
    }

    /** "SW LORCA.MU" → "Suroeste de Lorca (Murcia)"; "GOLFO DE CÁDIZ" → "Golfo de Cádiz". */
    /** USGS: "112 km SW of Lima, Peru" → "a 112 km al suroeste de Lima, Peru". */
    static String worldPlace(String p) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d+)\\s*km\\s+([NSEW]{1,3})\\s+of\\s+(.*)$").matcher(p.trim());
        if (m.find()) {
            String dir = DIR.getOrDefault(m.group(2), m.group(2)).toLowerCase(ES);
            return "a " + m.group(1) + " km al " + dir + " de " + m.group(3);
        }
        return p.replace(" region", "").trim();
    }

    static String place(Quakes.Quake q) {
        return q.world ? worldPlace(q.place) : place(q.place);
    }

    static String place(String ign) {
        String s = ign.trim();
        String prov = "";
        int dot = s.lastIndexOf('.');
        if (dot > 0 && s.length() - dot <= 3) {
            prov = PROV.getOrDefault(s.substring(dot + 1).toUpperCase(Locale.ROOT), "");
            s = s.substring(0, dot);
        }
        String dir = "";
        int sp = s.indexOf(' ');
        if (sp > 0 && DIR.containsKey(s.substring(0, sp).toUpperCase(Locale.ROOT))) {
            dir = DIR.get(s.substring(0, sp).toUpperCase(Locale.ROOT));
            s = s.substring(sp + 1);
        }
        String name = cap(s);
        return (dir.isEmpty() ? "" : dir + " de ") + name + (prov.isEmpty() ? "" : " (" + prov + ")");
    }

    static String depthClass(double d) {
        if (Double.isNaN(d)) return "";
        if (d < 15) return "muy superficial";
        if (d < 70) return "superficial";
        if (d < 300) return "intermedio";
        return "profundo";
    }

    /** Efectos probables (orientativo), según magnitud y profundidad: los poco profundos se notan más. */
    static String effects(double mag, double depth) {
        double m = mag + (Double.isNaN(depth) ? 0 : depth < 10 ? 0.3 : depth > 40 ? -0.5 : 0);
        if (m < 3.0) return "Normalmente no se siente o solo lo notan algunas personas en reposo cerca del epicentro. Sin daños.";
        if (m < 3.5) return "Puede notarse en reposo, sobre todo en pisos altos cerca del epicentro. Sin daños.";
        if (m < 4.0) return "Se siente en la zona del epicentro: vibran ventanas y objetos colgados. Sin daños.";
        if (m < 4.5) return "Se siente con claridad en la zona; pueden caer objetos pequeños. Daños muy improbables.";
        if (m < 5.0) return "Se siente con fuerza cerca del epicentro; posibles grietas leves en edificios vulnerables.";
        if (m < 6.0) return "Puede causar daños leves o moderados en edificios vulnerables cerca del epicentro.";
        return "Puede causar daños importantes. Sigue las indicaciones de Protección Civil (112).";
    }

    static String shortEffects(double mag, double depth) {
        double m = mag + (Double.isNaN(depth) ? 0 : depth < 10 ? 0.3 : depth > 40 ? -0.5 : 0);
        if (m < 3.0) return "apenas perceptible, sin daños";
        if (m < 4.0) return "se puede notar cerca del epicentro, sin daños";
        if (m < 4.5) return "se siente con claridad, daños muy improbables";
        if (m < 5.0) return "se siente con fuerza, posibles daños leves";
        if (m < 6.0) return "posibles daños leves o moderados";
        return "posibles daños importantes";
    }

    static String when(Quakes.Quake q) {
        if (q.timeUtc > 0) return new SimpleDateFormat("dd/MM/yyyy HH:mm", ES).format(new Date(q.timeUtc));
        return q.ignTime;
    }

    // ---------- Dibujo ----------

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

    private static List<String> wrap(String s, Paint p, float max) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String w : s.split(" ")) {
            String t = line.length() == 0 ? w : line + " " + w;
            if (p.measureText(t) > max && line.length() > 0) { out.add(line.toString()); line = new StringBuilder(w); }
            else line = new StringBuilder(t);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    /** Página con un mapa arriba (y el epicentro marcado) y la ficha del terremoto abajo. */
    static Bitmap page(Quakes.MapImg m, Quakes.Quake q, String mapLabel, boolean rings) {
        Bitmap b = Bitmap.createBitmap(Math.round(W * K), Math.round((MAP_H + CARD_H) * K), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(K, K);
        c.drawColor(BG);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        int col = magColor(q.mag);
        if (m != null) {
            c.drawBitmap(m.bmp, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
            float x = m.x(q.lon), y = m.y(q.lat);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (rings) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3);
                for (int r = 1; r <= 3; r++) {
                    p.setColor((col & 0x00FFFFFF) | ((0xC0 - r * 0x30) << 24));
                    c.drawCircle(x, y, 16 + r * 22, p);
                }
                p.setStyle(Paint.Style.FILL);
            }
            p.setColor(0xFFFFFFFF);
            c.drawCircle(x, y, rings ? 11 : 9, p);
            p.setColor(col);
            c.drawCircle(x, y, rings ? 8 : 6.5f, p);
            Paint lab = text(med, 14, 0xFFFFFFFF);
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(0xB30E1116);
            float lw = lab.measureText(mapLabel);
            c.drawRoundRect(new RectF(10, 10, 26 + lw, 36), 6, 6, bg);
            c.drawText(mapLabel, 18, 28, lab);
            Paint attr = text(reg, 10, 0xCCFFFFFF);
            attr.setTextAlign(Paint.Align.RIGHT);
            c.drawText("© colaboradores de OpenStreetMap", W - 6, MAP_H - 6, attr);
        }
        float y0 = MAP_H, pad = 22;
        // Franja con la magnitud.
        Paint band = new Paint();
        band.setColor(col);
        c.drawRect(0, y0, W, y0 + 44, band);
        c.drawText("🌍 TERREMOTO", pad, y0 + 30, text(med, 19, 0xFFFFFFFF));
        Paint mg = text(med, 26, 0xFFFFFFFF);
        mg.setTextAlign(Paint.Align.RIGHT);
        c.drawText(String.format(ES, "Magnitud %.1f", q.mag), W - pad, y0 + 32, mg);
        // Lugar, hora y profundidad.
        c.drawText(ellipsize("📍 " + place(q), text(med, 22, FG), W - 2 * pad), pad, y0 + 80, text(med, 22, FG));
        String dep = Double.isNaN(q.depth) ? "Profundidad: sin dato" : String.format(ES, "Profundidad: %.0f km (%s)", q.depth, depthClass(q.depth));
        Paint sub = text(reg, 16, SUB);
        c.drawText("🕒 " + when(q) + (q.timeUtc > 0 ? " (hora peninsular)" : ""), pad, y0 + 108, sub);
        c.drawText("📏 " + dep, pad, y0 + 132, sub);
        // Efectos probables.
        Paint ef = text(reg, 16, FG);
        String efTxt = (q.tsunami ? "🌊 Posible tsunami según USGS: consulta fuentes oficiales. " : "") + "⚠️ " + effects(q.mag, q.depth);
        List<String> lines = wrap(efTxt, ef, W - 2 * pad);
        for (int i = 0; i < Math.min(3, lines.size()); i++) c.drawText(lines.get(i), pad, y0 + 164 + i * 22, ef);
        Paint foot = text(reg, 11, DIM);
        c.drawText(ellipsize(String.format(ES, "%.3f, %.3f · Fuente: %s · efectos orientativos", q.lat, q.lon, q.world ? "USGS" : "IGN / EMSC"), foot, W - 2 * pad),
                pad, y0 + CARD_H - 10, foot);
        return b;
    }

    /** Gráfica: magnitud de los terremotos de los últimos días, con el nuevo resaltado. */
    static Bitmap chart(List<Quakes.Quake> all, Quakes.Quake q, int days) {
        int h = MAP_H + CARD_H;
        Bitmap b = Bitmap.createBitmap(Math.round(W * K), Math.round(h * K), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(K, K);
        c.drawColor(BG);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        float pad = 22;
        Paint cap = text(med, 14, SUB);
        cap.setLetterSpacing(0.1f);
        c.drawText("ACTIVIDAD SÍSMICA EN ESPAÑA", pad, 34, cap);
        c.drawText(String.format(ES, "📈 Últimos %d días", days), pad, 66, text(med, 26, FG));
        long now = System.currentTimeMillis(), t0 = now - days * 86400_000L;
        double mMax = Math.max(q.mag, 3);
        int n = 0;
        for (Quakes.Quake e : all) if (e.timeUtc >= t0) { n++; mMax = Math.max(mMax, e.mag); }
        mMax = Math.ceil(mMax + 0.2);
        double mMin = 1;
        float gx0 = pad + 34, gx1 = W - pad, gy0 = 100, gy1 = h - 90;
        Paint grid = new Paint();
        grid.setColor(LINE);
        Paint ax = text(reg, 12, DIM);
        ax.setTextAlign(Paint.Align.RIGHT);
        for (int mv = (int) mMin; mv <= mMax; mv++) {
            float y = (float) (gy1 - (mv - mMin) / (mMax - mMin) * (gy1 - gy0));
            c.drawRect(gx0, y, gx1, y + 1, grid);
            c.drawText(String.valueOf(mv), gx0 - 8, y + 4, ax);
        }
        Paint axd = text(reg, 12, DIM);
        axd.setTextAlign(Paint.Align.CENTER);
        SimpleDateFormat df = new SimpleDateFormat("dd/MM", ES);
        for (int k = 0; k <= 5; k++) {
            long t = t0 + (now - t0) * k / 5;
            c.drawText(df.format(new Date(t)), gx0 + (gx1 - gx0) * k / 5f, gy1 + 20, axd);
        }
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (Quakes.Quake e : all) {
            if (e.timeUtc < t0) continue;
            float x = gx0 + (float) (e.timeUtc - t0) / (now - t0) * (gx1 - gx0);
            float y = (float) (gy1 - (Math.max(mMin, e.mag) - mMin) / (mMax - mMin) * (gy1 - gy0));
            dot.setColor((magColor(e.mag) & 0x00FFFFFF) | 0xA0000000);
            c.drawCircle(x, y, (float) (2 + e.mag * 1.6), dot);
        }
        long tq = q.timeUtc > 0 ? q.timeUtc : now;
        float x = gx0 + (float) (tq - t0) / (now - t0) * (gx1 - gx0);
        float y = (float) (gy1 - (q.mag - mMin) / (mMax - mMin) * (gy1 - gy0));
        dot.setColor(0xFFFFFFFF);
        c.drawCircle(x, y, (float) (5 + q.mag * 2), dot);
        dot.setColor(magColor(q.mag));
        c.drawCircle(x, y, (float) (3 + q.mag * 2), dot);
        Paint lab = text(med, 14, FG);
        lab.setTextAlign(x > W / 2f ? Paint.Align.RIGHT : Paint.Align.LEFT);
        c.drawText(String.format(ES, "M %.1f · %s", q.mag, place(q)), x + (x > W / 2f ? -16 : 16), y - 12, lab);
        Paint info = text(reg, 15, SUB);
        c.drawText(String.format(ES, "%d terremotos de magnitud 1,5 o más en la zona · eje vertical: magnitud", n), pad, h - 48, info);
        Paint foot = text(reg, 11, DIM);
        c.drawText("Fuente: EMSC (incluye datos del IGN) · cada punto es un terremoto", pad, h - 18, foot);
        return b;
    }

    static String tweet(Quakes.Quake q) {
        String pl = place(q);
        String head = String.format(ES, "🌍 Terremoto de magnitud %.1f %s%s", q.mag, q.world && pl.startsWith("a ") ? "" : "en ", pl);
        String t = "🕒 " + when(q);
        String d = Double.isNaN(q.depth) ? "" : String.format(ES, "📏 Profundidad: %.0f km (%s)", q.depth, depthClass(q.depth));
        String e = "⚠️ Efectos probables: " + shortEffects(q.mag, q.depth);
        if (q.tsunami) e = "🌊 USGS indica posible tsunami: consulta fuentes oficiales\n" + e;
        String tags = q.world ? "Fuente: USGS #terremoto #sismo" : "Fuente: IGN #terremoto #sismo";
        String[][] tries = {{head, t, d, e, tags}, {head, t, d, e, ""}, {head, t, d, "", ""}, {head, t, "", "", ""}};
        for (String[] tr : tries) {
            StringBuilder b = new StringBuilder();
            for (String s : tr) if (!s.isEmpty()) b.append(b.length() == 0 ? "" : "\n").append(s);
            if (xLength(b.toString()) <= 280) return b.toString();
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
