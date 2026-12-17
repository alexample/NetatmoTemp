package com.tempcercana.farmacias;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Mapa oscuro de OpenStreetMap (sin clave) con el origen para situar puntos. */
final class Tiles {
    private Tiles() {}

    static final class MapImg {
        Bitmap bmp;
        int zoom;
        double ox, oy;

        float x(double lon) { return (float) (tx(lon, zoom) - ox); }
        float y(double lat) { return (float) (ty(lat, zoom) - oy); }
    }

    static double tx(double lon, int z) { return (lon + 180) / 360 * (1 << z) * 256; }

    static double ty(double lat, int z) {
        double r = Math.toRadians(lat);
        return (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * (1 << z) * 256;
    }

    /** Mapa w x h que abarca el recuadro (con margen), con el mayor zoom en que cabe (hasta 16). */
    static MapImg box(double latMin, double latMax, double lonMin, double lonMax, int w, int h) {
        int z = 11;
        for (int k = 16; k >= 11; k--) {
            if (tx(lonMax, k) - tx(lonMin, k) <= w * 0.8 && ty(latMin, k) - ty(latMax, k) <= h * 0.75) { z = k; break; }
        }
        return map((latMin + latMax) / 2, (lonMin + lonMax) / 2, z, w, h);
    }

    static MapImg map(double lat, double lon, int z, int w, int h) {
        MapImg m = new MapImg();
        m.zoom = z;
        m.ox = tx(lon, z) - w / 2.0;
        m.oy = ty(lat, z) - h / 2.0;
        m.bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(m.bmp);
        c.drawColor(0xFF1B1F24);
        int x0 = (int) Math.floor(m.ox / 256), y0 = (int) Math.floor(m.oy / 256);
        int x1 = (int) Math.floor((m.ox + w) / 256), y1 = (int) Math.floor((m.oy + h) / 256);
        ColorMatrix inv = new ColorMatrix(new float[]{-1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0});
        ColorMatrix sat = new ColorMatrix();
        sat.setSaturation(0.25f);
        inv.postConcat(sat);
        ColorMatrix dim = new ColorMatrix();
        dim.setScale(0.85f, 0.9f, 1.0f, 1f);
        inv.postConcat(dim);
        Paint dark = new Paint(Paint.FILTER_BITMAP_FLAG);
        dark.setColorFilter(new ColorMatrixColorFilter(inv));
        for (int ty = y0; ty <= y1; ty++)
            for (int tx = x0; tx <= x1; tx++) {
                try {
                    byte[] b = get("https://tile.openstreetmap.org/" + z + "/" + tx + "/" + ty + ".png");
                    Bitmap t = BitmapFactory.decodeByteArray(b, 0, b.length);
                    if (t != null) c.drawBitmap(t, (float) (tx * 256 - m.ox), (float) (ty * 256 - m.oy), dark);
                } catch (Exception ignored) {}
            }
        return m;
    }

    private static byte[] get(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        con.setRequestProperty("User-Agent", "FarmaciasGuardia/0.3 (Android; app personal)");
        try {
            if (con.getResponseCode() != 200) throw new Exception("HTTP " + con.getResponseCode());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            con.disconnect();
        }
    }
}
