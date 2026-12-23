package com.tempcercana;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Motivos navideños para el GIF del tiempo (del 15 de diciembre al 7 de enero): una franja encima
 * del banner con guirnalda de luces que parpadean, nieve que cae, árbol y un mensaje según el tiempo.
 * Solo cambia la franja de un fotograma a otro, así el GIF apenas crece.
 */
final class Xmas {
    private Xmas() {}

    static final int PHASES = 6;

    /** ¿Toca decorar? Preferencia "xmas": 0 automático (temporada), 1 siempre, 2 nunca. */
    static boolean active(int mode) {
        if (mode == 1) return true;
        if (mode == 2) return false;
        Calendar c = Calendar.getInstance();
        int m = c.get(Calendar.MONTH), d = c.get(Calendar.DAY_OF_MONTH);
        return (m == Calendar.DECEMBER && d >= 15) || (m == Calendar.JANUARY && d <= 7);
    }

    /** Mensaje según la fecha y el tiempo (código WMO de Open-Meteo, temperatura y lluvia prevista). */
    static String message(int code, double temp, int[] probs) {
        Calendar c = Calendar.getInstance();
        int m = c.get(Calendar.MONTH), d = c.get(Calendar.DAY_OF_MONTH), y = c.get(Calendar.YEAR);
        String fecha;
        if (m == Calendar.DECEMBER && d == 24) fecha = "🌟 Feliz Nochebuena";
        else if (m == Calendar.DECEMBER && d == 25) fecha = "🎄 Feliz Navidad";
        else if (m == Calendar.DECEMBER && d == 28) fecha = "😜 Feliz día de los Inocentes";
        else if (m == Calendar.DECEMBER && d == 31) fecha = "🥂 ¡Feliz " + (y + 1) + "!";
        else if (m == Calendar.JANUARY && d == 1) fecha = "🎆 ¡Feliz año " + y + "!";
        else if (m == Calendar.JANUARY && (d == 5 || d == 6)) fecha = "👑 Llegan los Reyes Magos";
        else fecha = "🎄 Felices fiestas";
        int maxProb = 0;
        if (probs != null) for (int i = 0; i < Math.min(12, probs.length); i++) maxProb = Math.max(maxProb, probs[i]);
        String tiempo;
        if (code >= 71 && code <= 77 || code == 85 || code == 86) tiempo = "❄️ ¡Nieve navideña!";
        else if (code >= 95) tiempo = "⛈️ Tormenta: mejor junto al belén";
        else if (code >= 51 && code <= 67 || code >= 80 && code <= 82 || maxProb >= 60) tiempo = "☔ Paraguas para la cabalgata";
        else if (code == 45 || code == 48) tiempo = "🌫️ Niebla de cuento de Navidad";
        else if (!Double.isNaN(temp) && temp <= 3) tiempo = "🧣 Frío de turrón: abrígate";
        else if (!Double.isNaN(temp) && temp >= 16) tiempo = "😎 Navidad templada";
        else if (code == 0 || code == 1) tiempo = "✨ Cielo despejado para ver las luces";
        else tiempo = "☕ Tarde de chocolate con churros";
        return fecha + " · " + tiempo;
    }

    /** Los PHASES fotogramas de la página con la franja navideña encima. */
    static List<Bitmap> frames(Bitmap page, String msg) {
        List<Bitmap> out = new ArrayList<>();
        for (int i = 0; i < PHASES; i++) out.add(decorate(page, msg, i));
        return out;
    }

    static Bitmap decorate(Bitmap page, String msg, int phase) {
        int w = page.getWidth();
        float u = w / 600f;
        int band = Math.round(64 * u);
        Bitmap b = Bitmap.createBitmap(w, page.getHeight() + band, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawBitmap(page, 0, band, null);
        // Fondo de la franja: azul noche a granate.
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, w, 0, 0xFF0B1E3A, 0xFF4A0E1A, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, band, bg);
        // Nieve que cae (posiciones fijas, desplazadas según la fase; el ciclo cierra sin saltos).
        Paint sn = new Paint(Paint.ANTI_ALIAS_FLAG);
        java.util.Random r = new java.util.Random(7);
        for (int k = 0; k < 46; k++) {
            float x = r.nextFloat() * w, y0 = r.nextFloat() * band, sz = (0.8f + r.nextFloat() * 1.6f) * u;
            float y = (y0 + phase * band / (float) PHASES) % band;
            float dx = (float) Math.sin((phase + k) * Math.PI * 2 / PHASES) * 2 * u;
            sn.setColor(Color.argb(150 + r.nextInt(100), 255, 255, 255));
            c.drawCircle(x + dx, y, sz, sn);
        }
        // Árbol a la izquierda con estrella que brilla.
        float tx = 30 * u, ty = band - 6 * u;
        Paint tree = new Paint(Paint.ANTI_ALIAS_FLAG);
        tree.setColor(0xFF1F8A3B);
        for (int l = 0; l < 3; l++) {
            float top = 12 * u + l * 11 * u, bot = top + 20 * u, half = (10 + l * 5) * u;
            Path p = new Path();
            p.moveTo(tx, top); p.lineTo(tx - half, bot); p.lineTo(tx + half, bot); p.close();
            c.drawPath(p, tree);
        }
        Paint trunk = new Paint();
        trunk.setColor(0xFF6B3E1E);
        c.drawRect(tx - 3 * u, 54 * u, tx + 3 * u, ty, trunk);
        int[] bulbCols = {0xFFFF3B3B, 0xFFFFD23B, 0xFF3BB2FF, 0xFFFF7AE6, 0xFF6BFF6B};
        Paint ob = new Paint(Paint.ANTI_ALIAS_FLAG);
        float[][] orn = {{-6, 26}, {7, 33}, {-10, 43}, {4, 47}, {12, 49}};
        for (int k = 0; k < orn.length; k++) {
            ob.setColor(bulbCols[(k + phase) % bulbCols.length]);
            c.drawCircle(tx + orn[k][0] * u, orn[k][1] * u, 2.4f * u, ob);
        }
        star(c, tx, 9 * u, (phase % 2 == 0 ? 7.5f : 6f) * u, phase % 2 == 0 ? 0xFFFFE066 : 0xFFFFC107);
        // Guirnalda: cable ondulado y bombillas que se alternan.
        Paint wire = new Paint(Paint.ANTI_ALIAS_FLAG);
        wire.setStyle(Paint.Style.STROKE);
        wire.setStrokeWidth(1.6f * u);
        wire.setColor(0xFF2E3B2E);
        Path wp = new Path();
        float gx0 = 62 * u, seg = 36 * u, sag = 7 * u;
        wp.moveTo(gx0, 3 * u);
        for (float x = gx0; x < w; x += seg) wp.quadTo(x + seg / 2, 3 * u + 2 * sag, x + seg, 3 * u);
        c.drawPath(wp, wire);
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint bulb = new Paint(Paint.ANTI_ALIAS_FLAG);
        int n = 0;
        for (float x = gx0 + seg / 2; x < w; x += seg, n++) {
            float by = 3 * u + sag + 4 * u;
            int col = bulbCols[n % bulbCols.length];
            boolean on = (n + phase) % 3 != 0;
            if (on) {
                glow.setShader(new RadialGradient(x, by, 11 * u, (col & 0x00FFFFFF) | 0x88000000, col & 0x00FFFFFF, Shader.TileMode.CLAMP));
                c.drawCircle(x, by, 11 * u, glow);
            }
            bulb.setColor(on ? col : darker(col));
            c.drawOval(x - 3.2f * u, by - 4.5f * u, x + 3.2f * u, by + 4.5f * u, bulb);
        }
        // Mensaje.
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(Color.WHITE);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setTextSize(19 * u);
        t.setShadowLayer(3 * u, 0, 1 * u, 0xAA000000);
        float maxW = w - 70 * u - 12 * u;
        String s = msg;
        while (t.measureText(s) > maxW && s.length() > 4) s = s.substring(0, s.length() - 2).trim() + "…";
        c.drawText(s, 62 * u + (maxW - t.measureText(s)) / 2, band - 13 * u, t);
        return b;
    }

    private static int darker(int c) {
        return Color.rgb(Color.red(c) / 3, Color.green(c) / 3, Color.blue(c) / 3);
    }

    private static void star(Canvas c, float cx, float cy, float r, int col) {
        Path p = new Path();
        for (int i = 0; i < 10; i++) {
            double a = -Math.PI / 2 + i * Math.PI / 5;
            float rr = i % 2 == 0 ? r : r * 0.45f;
            float x = cx + (float) (Math.cos(a) * rr), y = cy + (float) (Math.sin(a) * rr);
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
        Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
        pp.setColor(col);
        c.drawPath(p, pp);
    }

    static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
