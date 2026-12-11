package com.tempcercana;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.Locale;

/**
 * Banner del GIF con diseño moderno y minimalista: fondo oscuro, temperatura grande, estado del
 * cielo, datos actuales en una fila y la previsión de 24 h en una curva con la lluvia en barras.
 */
final class ModernBanner {
    private ModernBanner() {}

    static final int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573,
            LINE = 0xFF1F242C, ACCENT = 0xFFFFB04A, RAIN = 0xFF4A9EFF, CLOUD = 0xFFC9D1DC, SUN = 0xFFFFC23D;

    /** Datos que se pintan. Los que falten (NaN o null) simplemente no salen. */
    static final class Data {
        String place = "", time = "";
        double temp = Double.NaN, humidity = Double.NaN, pressure = Double.NaN, wind = Double.NaN,
                change1h = Double.NaN, change24h = Double.NaN, rain24 = Double.NaN;
        String windDir = "";
        int code = -1;
        boolean day = true;
        int[] hours;
        double[] temps;
        int[] probs, codes;
        boolean[] days;
    }

    static Bitmap render(Data d, int w) {
        float u = w / 600f;
        int h = Math.round(340 * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        Locale l = Locale.getDefault();
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        float pad = 28 * u;

        // Cabecera: lugar y hora del dato.
        Paint cap = text(med, 15 * u, SUB);
        cap.setLetterSpacing(0.12f);
        String place = d.place == null ? "" : d.place.toUpperCase(l);
        if (d.time == null) d.time = "";
        Paint capR = text(med, 15 * u, SUB);
        capR.setLetterSpacing(0.12f);
        capR.setTextAlign(Paint.Align.RIGHT);
        float timeW = d.time.isEmpty() ? 0 : capR.measureText(d.time) + 20 * u;
        c.drawText(ellipsize(place, cap, w - 2 * pad - timeW), pad, 40 * u, cap);
        if (!d.time.isEmpty()) c.drawText(d.time, w - pad, 40 * u, capR);

        // Temperatura grande.
        Paint big = text(light, 104 * u, FG);
        String t = Double.isNaN(d.temp) ? "--" : String.format(l, "%.1f", d.temp);
        c.drawText(t, pad - 4 * u, 150 * u, big);
        float tw = big.measureText(t);
        Paint deg = text(light, 50 * u, SUB);
        c.drawText("°C", pad + tw + 2 * u, 98 * u, deg);

        // Estado del cielo a la derecha: icono, texto y máx/mín de las próximas 24 h.
        float ix = w - pad - 34 * u, iy = 88 * u;
        icon(c, d.code, d.day, ix, iy, 30 * u);
        Paint cond = text(reg, 19 * u, FG);
        cond.setTextAlign(Paint.Align.RIGHT);
        String desc = WeatherClient.describe(d.code);
        if (!desc.isEmpty()) c.drawText(desc, w - pad, 145 * u, cond);
        double mx = -Double.MAX_VALUE, mn = Double.MAX_VALUE;
        int n = d.temps == null ? 0 : Math.min(25, d.temps.length);
        for (int i = 0; i < n; i++) if (!Double.isNaN(d.temps[i])) { mx = Math.max(mx, d.temps[i]); mn = Math.min(mn, d.temps[i]); }
        if (mx >= mn) {
            Paint mm = text(reg, 15 * u, SUB);
            mm.setTextAlign(Paint.Align.RIGHT);
            c.drawText(String.format(l, "Máx %.0f°   Mín %.0f°", mx, mn), w - pad, 168 * u, mm);
        }

        // Fila de datos actuales.
        String[][] cols = {
                {"HUMEDAD", Double.isNaN(d.humidity) ? null : String.format(l, "%.0f %%", d.humidity)},
                {"VIENTO", Double.isNaN(d.wind) ? null : String.format(l, "%.0f km/h %s", d.wind, d.windDir).trim()},
                {"PRESIÓN", Double.isNaN(d.pressure) ? null : String.format(l, "%.0f hPa", d.pressure)},
                {"1 H · 24 H", Double.isNaN(d.change1h) && Double.isNaN(d.change24h) ? null
                        : signed(d.change1h, l) + " · " + signed(d.change24h, l)},
                {"LLUVIA 24 H", Double.isNaN(d.rain24) ? null : String.format(l, "%.1f mm", d.rain24)},
        };
        int shown = 0;
        for (String[] col : cols) if (col[1] != null) shown++;
        shown = Math.min(shown, 4);
        if (shown > 0) {
            Paint lab = text(med, 11.5f * u, DIM);
            lab.setLetterSpacing(0.14f);
            Paint val = text(reg, 18 * u, FG);
            float cw = (w - 2 * pad) / shown;
            int k = 0;
            for (String[] col : cols) {
                if (col[1] == null || k >= shown) continue;
                float x = pad + k * cw;
                c.drawText(col[0], x, 202 * u, lab);
                c.drawText(ellipsize(col[1], val, cw - 10 * u), x, 226 * u, val);
                k++;
            }
        }
        Paint div = new Paint();
        div.setColor(LINE);
        c.drawRect(pad, 242 * u, w - pad, 243.5f * u, div);

        // Previsión 24 h: curva de temperatura, lluvia en barras y etiquetas cada 3 h.
        if (n >= 2 && mx >= mn) {
            float x0 = pad + 8 * u, x1 = w - pad - 8 * u, yTop = 270 * u, yBot = 298 * u;
            double span = Math.max(1, mx - mn);
            float[] px = new float[n], py = new float[n];
            for (int i = 0; i < n; i++) {
                double tv = Double.isNaN(d.temps[i]) ? mn : d.temps[i];
                px[i] = x0 + i * (x1 - x0) / (n - 1);
                py[i] = (float) (yBot - (tv - mn) / span * (yBot - yTop));
            }
            Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
            bar.setColor(RAIN);
            float bw = (x1 - x0) / (n - 1) * 0.55f;
            for (int i = 0; i < n; i++) {
                int p = d.probs == null || i >= d.probs.length ? 0 : d.probs[i];
                if (p < 10) continue;
                float bh = p / 100f * 26 * u;
                c.drawRoundRect(new RectF(px[i] - bw / 2, 322 * u - bh, px[i] + bw / 2, 322 * u), 2 * u, 2 * u, bar);
            }
            Path path = new Path();
            path.moveTo(px[0], py[0]);
            for (int i = 1; i < n; i++) {
                float mxp = (px[i - 1] + px[i]) / 2;
                path.cubicTo(mxp, py[i - 1], mxp, py[i], px[i], py[i]);
            }
            Paint curve = new Paint(Paint.ANTI_ALIAS_FLAG);
            curve.setStyle(Paint.Style.STROKE);
            curve.setStrokeWidth(3 * u);
            curve.setStrokeCap(Paint.Cap.ROUND);
            curve.setColor(ACCENT);
            c.drawPath(path, curve);
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setColor(ACCENT);
            Paint tl = text(med, 13 * u, FG);
            tl.setTextAlign(Paint.Align.CENTER);
            Paint hl = text(reg, 12 * u, DIM);
            hl.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < n; i += 3) {
                c.drawCircle(px[i], py[i], 4 * u, dot);
                if (!Double.isNaN(d.temps[i])) c.drawText(String.format(l, "%.0f°", d.temps[i]), px[i], py[i] - 10 * u, tl);
                if (d.hours != null && i < d.hours.length)
                    c.drawText(String.format(l, "%02dh", d.hours[i]), px[i], 337 * u, hl);
            }
        }
        return b;
    }

    private static Paint text(Typeface tf, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(tf);
        p.setTextSize(size);
        p.setColor(color);
        return p;
    }

    private static String signed(double v, Locale l) {
        return Double.isNaN(v) ? "–" : String.format(l, "%+.1f°", v);
    }

    private static String ellipsize(String s, Paint p, float max) {
        if (p.measureText(s) <= max) return s;
        while (s.length() > 1 && p.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s.trim() + "…";
    }

    /** Iconos planos sencillos dibujados a mano (centro x, y; radio r). */
    static void icon(Canvas c, int code, boolean day, float x, float y, float r) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        String k = WeatherClient.icon(code, day);
        if (k == null) k = "";
        boolean cloud = !k.startsWith("clear") && !k.equals("fog");
        if (k.startsWith("clear") || k.startsWith("partly")) {
            float sx = k.startsWith("partly") ? x - r * 0.35f : x, sy = k.startsWith("partly") ? y - r * 0.35f : y;
            float sr = k.startsWith("partly") ? r * 0.55f : r * 0.62f;
            if (day) {
                p.setColor(SUN);
                c.drawCircle(sx, sy, sr, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(r * 0.09f);
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    c.drawLine(sx + (float) Math.cos(a) * sr * 1.3f, sy + (float) Math.sin(a) * sr * 1.3f,
                            sx + (float) Math.cos(a) * sr * 1.6f, sy + (float) Math.sin(a) * sr * 1.6f, p);
                }
                p.setStyle(Paint.Style.FILL);
            } else {
                p.setColor(0xFFE8E2C8);
                c.drawCircle(sx, sy, sr, p);
                p.setColor(BG);
                c.drawCircle(sx + sr * 0.45f, sy - sr * 0.3f, sr * 0.85f, p);
            }
        }
        if (k.equals("fog")) {
            p.setColor(CLOUD);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(r * 0.14f);
            for (int i = -1; i <= 1; i++)
                c.drawLine(x - r * (0.9f - 0.15f * Math.abs(i)), y + i * r * 0.4f, x + r * (0.9f - 0.15f * Math.abs(i)), y + i * r * 0.4f, p);
            return;
        }
        if (!cloud) return;
        float cy = k.startsWith("partly") ? y + r * 0.15f : y - r * 0.1f, cx = k.startsWith("partly") ? x + r * 0.15f : x;
        boolean precip = k.equals("rain") || k.equals("drizzle") || k.equals("snow") || k.equals("storm");
        if (precip) cy -= r * 0.2f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(k.equals("storm") || k.equals("rain") ? 0xFFA3ADBA : CLOUD);
        c.drawCircle(cx - r * 0.42f, cy + r * 0.1f, r * 0.36f, p);
        c.drawCircle(cx + r * 0.05f, cy - r * 0.15f, r * 0.5f, p);
        c.drawCircle(cx + r * 0.5f, cy + r * 0.12f, r * 0.34f, p);
        c.drawRoundRect(new RectF(cx - r * 0.78f, cy + r * 0.05f, cx + r * 0.84f, cy + r * 0.46f), r * 0.2f, r * 0.2f, p);
        float by = cy + r * 0.62f;
        if (k.equals("rain") || k.equals("drizzle")) {
            p.setColor(RAIN);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(r * 0.1f);
            float len = k.equals("rain") ? r * 0.35f : r * 0.12f;
            for (int i = -1; i <= 1; i++)
                c.drawLine(cx + i * r * 0.4f, by, cx + i * r * 0.4f - len * 0.4f, by + len, p);
        } else if (k.equals("snow")) {
            p.setColor(FG);
            for (int i = -1; i <= 1; i++) c.drawCircle(cx + i * r * 0.4f, by + r * 0.15f + (i == 0 ? r * 0.12f : 0), r * 0.09f, p);
        } else if (k.equals("storm")) {
            p.setColor(SUN);
            Path bolt = new Path();
            bolt.moveTo(cx + r * 0.05f, by - r * 0.05f);
            bolt.lineTo(cx - r * 0.2f, by + r * 0.3f);
            bolt.lineTo(cx, by + r * 0.3f);
            bolt.lineTo(cx - r * 0.12f, by + r * 0.6f);
            bolt.lineTo(cx + r * 0.22f, by + r * 0.2f);
            bolt.lineTo(cx + r * 0.02f, by + r * 0.2f);
            bolt.close();
            c.drawPath(bolt, p);
        }
    }
}
