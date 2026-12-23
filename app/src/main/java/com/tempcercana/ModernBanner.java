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

    // Colores del tema actual (oscuro normal o claro navideño); ver applyTheme().
    static int BG = 0xFF0E1116, FG = 0xFFF2F4F7, SUB = 0xFF8B93A1, DIM = 0xFF5D6573,
            LINE = 0xFF1F242C, ACCENT = 0xFFFFB04A, CLOUD = 0xFFC9D1DC;
    static final int RAIN = 0xFF4A9EFF, SUN = 0xFFFFC23D;

    /** Normal: fondo oscuro. Navideño: fondo blanco, letras negras y paisaje nevado de día. */
    static void applyTheme(boolean festive) {
        if (festive) {
            BG = 0xFFFFFFFF; FG = 0xFF101318; SUB = 0xFF3E4654; DIM = 0xFF5A6270;
            LINE = 0xFFC9D0DA; ACCENT = 0xFFE07400; CLOUD = 0xFF8E9AAB;
        } else {
            BG = 0xFF0E1116; FG = 0xFFF2F4F7; SUB = 0xFF8B93A1; DIM = 0xFF5D6573;
            LINE = 0xFF1F242C; ACCENT = 0xFFFFB04A; CLOUD = 0xFFC9D1DC;
        }
    }

    /** Datos que se pintan. Los que falten (NaN o null) simplemente no salen. */
    static final class Data {
        String place = "", time = "";
        double temp = Double.NaN, humidity = Double.NaN, pressure = Double.NaN, wind = Double.NaN,
                change1h = Double.NaN, change24h = Double.NaN, rain24 = Double.NaN;
        String windDir = "";
        double stMax = Double.NaN, stMin = Double.NaN; // de la estación, hoy
        int code = -1;
        boolean day = true;
        boolean festive = false; // fondo navideño
        int[] hours;
        double[] temps;
        int[] probs, codes;
        boolean[] days;
        // Previsión por días.
        String[] dDates;
        int[] dCodes, dProbs;
        double[] dMax, dMin, dRain;
    }

    /** Página de la semana: un día por columna con icono, máxima, mínima, barra de rango y lluvia. Mismo alto que render(). */
    private static int moonCut = BG;

    /** Fondo liso oscuro o, en Navidad, un paisaje nevado de día, claro y suave para leer bien. */
    static void background(Canvas c, int w, int h, boolean festive) {
        applyTheme(festive);
        moonCut = BG;
        if (!festive) { c.drawColor(BG); return; }
        float u = w / 600f;
        java.util.Random r = new java.util.Random(23);
        // Cielo de invierno.
        Paint g = new Paint();
        g.setShader(new android.graphics.LinearGradient(0, 0, 0, h * 0.7f, 0xFFDCEBFA, 0xFFFFFFFF,
                android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, g);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Montañas nevadas al fondo.
        Paint mt = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int k = 0; k < 7; k++) {
            float cx = (k + 0.2f + r.nextFloat() * 0.6f) * w / 6.5f, ph = (50 + r.nextFloat() * 45) * u;
            float half = ph * (1.3f + r.nextFloat() * 0.5f), base = h * 0.64f;
            android.graphics.Path m = new android.graphics.Path();
            m.moveTo(cx - half, base); m.lineTo(cx, base - ph); m.lineTo(cx + half, base); m.close();
            mt.setColor(k % 2 == 0 ? 0xFFB9C8DC : 0xFFC6D3E4);
            c.drawPath(m, mt);
            float f = 0.36f;
            android.graphics.Path cap = new android.graphics.Path();
            cap.moveTo(cx, base - ph);
            cap.lineTo(cx + half * f, base - ph * (1 - f));
            cap.lineTo(cx + half * f * 0.45f, base - ph * (1 - f * 0.75f));
            cap.lineTo(cx, base - ph * (1 - f));
            cap.lineTo(cx - half * f * 0.5f, base - ph * (1 - f * 0.8f));
            cap.lineTo(cx - half * f, base - ph * (1 - f));
            cap.close();
            mt.setColor(0xFFF7FAFF);
            c.drawPath(cap, mt);
        }
        // Lomas cubiertas de nieve.
        hills(c, w, h, u, h * 0.80f, 14 * u, 0xFFEAF1FA, 0, r, 3);
        // Abetos nevados y casitas rojas con humo.
        for (int k = 0; k < 16; k++) {
            float x = r.nextFloat() * w, base = h * (0.80f + r.nextFloat() * 0.06f), s2 = (12 + r.nextFloat() * 16) * u;
            tree(c, x, base, s2);
        }
        float[] hx = {0.08f, 0.21f, 0.47f, 0.74f, 0.9f};
        for (int k = 0; k < hx.length; k++) house(c, w * hx[k], h * 0.86f, (16 + (k % 2) * 5) * u, u);
        // Suelo nevado.
        p.setColor(0xFFF2F6FB);
        c.drawRect(0, h * 0.9f, w, h, p);
        // Velo blanco para que las letras negras destaquen.
        p.setColor(0x73FFFFFF);
        c.drawRect(0, 0, w, h, p);
        // Copos cayendo.
        for (int k = 0; k < 40; k++) {
            p.setColor(android.graphics.Color.argb(120 + r.nextInt(100), 170, 190, 215));
            c.drawCircle(r.nextFloat() * w, r.nextFloat() * h, (0.8f + r.nextFloat() * 1.4f) * u, p);
        }
        // Filo rojo y dorado arriba y abajo.
        p.setColor(0xFFC0392B);
        c.drawRect(0, 0, w, 3 * u, p);
        c.drawRect(0, h - 3 * u, w, h, p);
        p.setColor(0xFFC9A227);
        c.drawRect(0, 3 * u, w, 4 * u, p);
        c.drawRect(0, h - 4 * u, w, h - 3 * u, p);
    }

    private static void hills(Canvas c, int w, int h, float u, float base, float amp, int col, int snow,
                              java.util.Random r, int n) {
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(0, h);
        float step = w / (float) n;
        float[] tops = new float[n + 1];
        for (int i = 0; i <= n; i++) tops[i] = base - amp * (0.4f + r.nextFloat());
        path.lineTo(0, tops[0]);
        for (int i = 0; i < n; i++) {
            float x0 = i * step, x1 = x0 + step;
            path.quadTo(x0 + step / 2, tops[i] - amp * 0.9f, x1, tops[i + 1]);
        }
        path.lineTo(w, h);
        path.close();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(col);
        c.drawPath(path, p);
        if (snow != 0) {
            // Cumbres nevadas: el mismo perfil, recortado a una franja estrecha.
            c.save();
            android.graphics.Path clip = new android.graphics.Path();
            clip.moveTo(0, 0); clip.lineTo(w, 0); clip.lineTo(w, base - amp * 0.75f); clip.lineTo(0, base - amp * 0.75f); clip.close();
            c.clipPath(clip);
            p.setColor(snow);
            c.drawPath(path, p);
            c.restore();
        }
    }

    private static void tree(Canvas c, float x, float base, float s) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF2F6B4A);
        for (int l = 0; l < 3; l++) {
            float top = base - s * (1.6f - l * 0.45f), bot = top + s * 0.75f, half = s * (0.28f + l * 0.12f);
            android.graphics.Path t = new android.graphics.Path();
            t.moveTo(x, top); t.lineTo(x - half, bot); t.lineTo(x + half, bot); t.close();
            c.drawPath(t, p);
        }
        p.setColor(0xFFFFFFFF); // nieve en la punta
        android.graphics.Path sn = new android.graphics.Path();
        float top = base - s * 1.6f;
        sn.moveTo(x, top); sn.lineTo(x - s * 0.12f, top + s * 0.22f); sn.lineTo(x + s * 0.12f, top + s * 0.22f); sn.close();
        c.drawPath(sn, p);
    }

    private static void house(Canvas c, float x, float base, float s, float u) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFB0473A);
        c.drawRect(x - s * 0.6f, base - s * 0.8f, x + s * 0.6f, base, p);
        p.setColor(0xFFFFFFFF); // tejado nevado
        android.graphics.Path roof = new android.graphics.Path();
        roof.moveTo(x - s * 0.75f, base - s * 0.78f); roof.lineTo(x, base - s * 1.3f); roof.lineTo(x + s * 0.75f, base - s * 0.78f); roof.close();
        c.drawPath(roof, p);
        p.setColor(0xFFFFD36B); // ventanas encendidas
        c.drawRect(x - s * 0.4f, base - s * 0.55f, x - s * 0.12f, base - s * 0.3f, p);
        c.drawRect(x + s * 0.12f, base - s * 0.55f, x + s * 0.4f, base - s * 0.3f, p);
    }

    static Bitmap renderWeek(Data d, int w) {
        float u = w / 600f;
        int h = Math.round(340 * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        background(c, w, h, d.festive);
        Locale l = new Locale("es", "ES");
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        float pad = 20 * u;
        Paint cap = text(med, 15 * u, SUB);
        cap.setLetterSpacing(0.12f);
        String place = d.place == null ? "" : d.place.toUpperCase(l);
        Paint capR = text(med, 15 * u, SUB);
        capR.setTextAlign(Paint.Align.RIGHT);
        String tm = d.time == null ? "" : d.time;
        if (!tm.isEmpty()) c.drawText(tm, w - pad - 8 * u, 40 * u, capR);
        c.drawText(ellipsize("PRÓXIMOS DÍAS" + (place.isEmpty() ? "" : " · " + place), cap,
                w - 2 * pad - (tm.isEmpty() ? 0 : capR.measureText(tm) + 24 * u)), pad + 8 * u, 40 * u, cap);
        int n = d.dDates == null ? 0 : Math.min(7, d.dDates.length);
        if (n == 0) {
            c.drawText("Sin previsión por días", pad + 8 * u, 120 * u, text(reg, 20 * u, SUB));
            return b;
        }
        double wMin = Double.MAX_VALUE, wMax = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            if (!Double.isNaN(d.dMin[i])) wMin = Math.min(wMin, d.dMin[i]);
            if (!Double.isNaN(d.dMax[i])) wMax = Math.max(wMax, d.dMax[i]);
        }
        double span = Math.max(1, wMax - wMin);
        float colW = (w - 2 * pad) / n;
        String[] wd = {"Dom", "Lun", "Mar", "Mié", "Jue", "Vie", "Sáb"};
        Paint day = text(med, 16 * u, FG);
        day.setTextAlign(Paint.Align.CENTER);
        Paint date = text(reg, 12 * u, DIM);
        date.setTextAlign(Paint.Align.CENTER);
        Paint mx = text(reg, 20 * u, FG);
        mx.setTextAlign(Paint.Align.CENTER);
        Paint mn = text(light, 17 * u, SUB);
        mn.setTextAlign(Paint.Align.CENTER);
        Paint rain = text(med, 13 * u, RAIN);
        rain.setTextAlign(Paint.Align.CENTER);
        Paint rainMm = text(reg, 11 * u, RAIN);
        rainMm.setTextAlign(Paint.Align.CENTER);
        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setColor(LINE);
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setColor(ACCENT);
        Paint sep = new Paint();
        sep.setColor(LINE);
        float barTop = 186 * u, barBot = 262 * u;
        for (int i = 0; i < n; i++) {
            float cx = pad + colW * i + colW / 2;
            if (i > 0) c.drawRect(pad + colW * i, 62 * u, pad + colW * i + 1, h - 14 * u, sep);
            String label = "";
            String dd = d.dDates[i];
            try {
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.set(Integer.parseInt(dd.substring(0, 4)), Integer.parseInt(dd.substring(5, 7)) - 1, Integer.parseInt(dd.substring(8, 10)));
                label = i == 0 ? "Hoy" : wd[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1];
                c.drawText(dd.substring(8, 10) + "/" + dd.substring(5, 7), cx, 98 * u, date);
            } catch (Exception ignored) {}
            c.drawText(label, cx, 80 * u, day);
            icon(c, d.dCodes[i], true, cx, 128 * u, 17 * u);
            if (!Double.isNaN(d.dMax[i])) c.drawText(String.format(l, "%.0f°", d.dMax[i]), cx, 178 * u, mx);
            // Barra vertical del rango del día dentro del rango de la semana.
            c.drawRoundRect(new RectF(cx - 3 * u, barTop, cx + 3 * u, barBot), 3 * u, 3 * u, track);
            if (!Double.isNaN(d.dMax[i]) && !Double.isNaN(d.dMin[i])) {
                float y1 = (float) (barBot - (d.dMax[i] - wMin) / span * (barBot - barTop));
                float y2 = (float) (barBot - (d.dMin[i] - wMin) / span * (barBot - barTop));
                c.drawRoundRect(new RectF(cx - 3 * u, y1, cx + 3 * u, Math.max(y2, y1 + 6 * u)), 3 * u, 3 * u, bar);
            }
            if (!Double.isNaN(d.dMin[i])) c.drawText(String.format(l, "%.0f°", d.dMin[i]), cx, 286 * u, mn);
            int pr = d.dProbs == null ? 0 : d.dProbs[i];
            double mm = d.dRain == null ? 0 : d.dRain[i];
            if (pr >= 10 || mm >= 0.1) {
                c.drawText(pr + "%", cx, 310 * u, rain);
                if (mm >= 0.1) c.drawText(String.format(l, "%.1f mm", mm), cx, 327 * u, rainMm);
            }
        }
        return b;
    }

    static Bitmap render(Data d, int w) {
        float u = w / 600f;
        int h = Math.round(340 * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        background(c, w, h, d.festive);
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
        // Máxima y mínima medidas por la estación hoy (no las de la previsión).
        if (!Double.isNaN(d.stMax) && !Double.isNaN(d.stMin)) {
            Paint mm = text(reg, 15 * u, SUB);
            mm.setTextAlign(Paint.Align.RIGHT);
            c.drawText(String.format(l, "Hoy máx %.1f°  mín %.1f°", d.stMax, d.stMin), w - pad, 168 * u, mm);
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
                p.setColor(moonCut);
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
