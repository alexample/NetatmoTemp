package com.tempcercana;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Random;

/** Felicitación de Año Nuevo que entra en la rotación de imágenes del GIF el 1 de enero. */
final class NewYear {
    private NewYear() {}

    static final int FRAMES = 14;

    static boolean today() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.MONTH) == Calendar.JANUARY && c.get(Calendar.DAY_OF_MONTH) == 1;
    }

    /** Fotogramas animados (fuegos artificiales que estallan) de w x h. */
    static List<Bitmap> frames(int w, int h, String brand, int year) {
        List<Bitmap> out = new ArrayList<>();
        float u = w / 600f;
        // Cohetes: posición, color y momento de estallido.
        Random r = new Random(2027);
        int n = 10;
        float[] fx = new float[n], fy = new float[n];
        int[] col = new int[n], t0 = new int[n];
        int[] pal = {0xFFFFD54A, 0xFFFF5A5A, 0xFF5AC8FF, 0xFFB57BFF, 0xFF6BFF9C, 0xFFFF9F43, 0xFFFFFFFF};
        for (int i = 0; i < n; i++) {
            fx[i] = w * (0.08f + r.nextFloat() * 0.84f);
            fy[i] = h * (0.12f + r.nextFloat() * 0.32f);
            col[i] = pal[i % pal.length];
            t0[i] = (i * 3) % FRAMES;
        }
        for (int f = 0; f < FRAMES; f++) {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint bg = new Paint();
            bg.setShader(new LinearGradient(0, 0, 0, h, 0xFF050A24, 0xFF1B1446, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, bg);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Random st = new Random(5);
            for (int k = 0; k < 60; k++) {
                p.setColor(Color.argb(70 + st.nextInt(120), 255, 255, 255));
                c.drawCircle(st.nextFloat() * w, st.nextFloat() * h * 0.7f, (0.5f + st.nextFloat()) * u, p);
            }
            // Fuegos: cada uno estalla y se abre durante 6 fotogramas (el ciclo cierra sin saltos).
            for (int i = 0; i < n; i++) {
                int age = ((f - t0[i]) % FRAMES + FRAMES) % FRAMES;
                if (age >= 6) continue;
                float rad = (14 + age * 13) * u;
                int alpha = 255 - age * 38;
                for (int k = 0; k < 20; k++) {
                    double a = k * Math.PI * 2 / 20;
                    float x = fx[i] + (float) Math.cos(a) * rad, y = fy[i] + (float) Math.sin(a) * rad + age * age * 0.8f * u;
                    p.setColor((col[i] & 0x00FFFFFF) | (alpha << 24));
                    c.drawCircle(x, y, (3.6f - age * 0.4f) * u, p);
                    p.setColor((col[i] & 0x00FFFFFF) | ((alpha / 3) << 24));
                    c.drawCircle(fx[i] + (float) Math.cos(a) * rad * 0.6f, fy[i] + (float) Math.sin(a) * rad * 0.6f, 1.6f * u, p);
                }
            }
            // Texto.
            Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
            t.setTextAlign(Paint.Align.CENTER);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            t.setShadowLayer(6 * u, 0, 2 * u, 0xCC000000);
            t.setColor(0xFFFFFFFF);
            float s1 = Math.min(30 * u, h * 0.11f);
            t.setTextSize(s1);
            c.drawText(brand + " te desea", w / 2f, h * 0.60f, t);
            t.setColor(0xFFFFD54A);
            float s2 = Math.min(64 * u, h * 0.24f);
            t.setTextSize(s2);
            String big = "¡Feliz " + year + "!";
            while (t.measureText(big) > w * 0.92f) { s2 *= 0.92f; t.setTextSize(s2); }
            c.drawText(big, w / 2f, h * 0.60f + s2 * 1.15f, t);
            out.add(b);
        }
        return out;
    }
}
