package com.tempcercana;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Codificador de GIF animado mínimo (sin librerías): paleta global de hasta 256 colores,
 * bucle infinito y compresión LZW estándar. Pensado para imágenes con pocos colores, como la
 * pantalla retro.
 */
public class GifWriter {

    /** Codifica los fotogramas (todos del mismo tamaño) con el retardo indicado en centésimas. */
    public static byte[] encode(List<Bitmap> frames, int delayCs) throws IOException {
        int w = frames.get(0).getWidth(), h = frames.get(0).getHeight();
        // Paleta: colores reducidos a 5 bits por canal; la pantalla retro tiene muy pocos.
        Map<Integer, Integer> index = new HashMap<>();
        int[] palette = new int[256];
        int[] px = new int[w * h];
        byte[][] indexed = new byte[frames.size()][];
        for (int f = 0; f < frames.size(); f++) {
            frames.get(f).getPixels(px, 0, w, 0, 0, w, h);
            byte[] out = new byte[w * h];
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                int key = ((c >> 19) & 0x1F) << 10 | ((c >> 11) & 0x1F) << 5 | ((c >> 3) & 0x1F);
                Integer idx = index.get(key);
                if (idx == null) {
                    if (index.size() < 256) {
                        idx = index.size();
                        index.put(key, idx);
                        palette[idx] = c & 0xFFFFFF;
                    } else {
                        idx = nearest(palette, c);
                    }
                }
                out[i] = (byte) (int) idx;
            }
            indexed[f] = out;
        }

        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write("GIF89a".getBytes("US-ASCII"));
        le16(o, w);
        le16(o, h);
        o.write(0xF7); // tabla global de 256 colores, 8 bits
        o.write(0);
        o.write(0);
        for (int c : palette) {
            o.write((c >> 16) & 0xFF);
            o.write((c >> 8) & 0xFF);
            o.write(c & 0xFF);
        }
        // Repetir indefinidamente.
        o.write(new byte[]{0x21, (byte) 0xFF, 0x0B});
        o.write("NETSCAPE2.0".getBytes("US-ASCII"));
        o.write(new byte[]{0x03, 0x01, 0x00, 0x00, 0x00});
        for (byte[] frame : indexed) {
            o.write(new byte[]{0x21, (byte) 0xF9, 0x04, 0x00});
            le16(o, delayCs);
            o.write(new byte[]{0x00, 0x00});
            o.write(0x2C);
            le16(o, 0);
            le16(o, 0);
            le16(o, w);
            le16(o, h);
            o.write(0x00);
            lzw(frame, o);
        }
        o.write(0x3B);
        return o.toByteArray();
    }

    /**
     * Banner con imágenes encima (cámaras): cada fotograma = imagen de arriba + fotograma del banner.
     * La imagen de arriba cambia cada switchEvery fotogramas. Paleta fija (colores de la pantalla y
     * cubo 6x6x6 para las fotos) y, entre cambios de imagen, solo se reescribe la parte del banner.
     */
    public static byte[] encodeWithTops(List<Bitmap> frames, int delayCs, List<Bitmap> tops, int switchEvery) throws IOException {
        int w = frames.get(0).getWidth(), bh = frames.get(0).getHeight();
        int th = tops.get(0).getHeight(), h = th + bh;
        int[] palette = new int[256];
        int n = 0;
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        int[] px = new int[w * Math.max(bh, th)];
        frames.get(0).getPixels(px, 0, w, 0, 0, w, bh);
        for (int i = 0; i < w * bh && n < 40; i++) {
            int c = px[i] & 0xFFFFFF;
            if (seen.add(c)) palette[n++] = c;
        }
        for (int r = 0; r < 6; r++) for (int g = 0; g < 6; g++) for (int b = 0; b < 6; b++)
            palette[n++] = (r * 51) << 16 | (g * 51) << 8 | (b * 51);
        int[] lut = new int[32768];
        java.util.Arrays.fill(lut, -1);

        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write("GIF89a".getBytes("US-ASCII"));
        le16(o, w);
        le16(o, h);
        o.write(0xF7);
        o.write(0);
        o.write(0);
        for (int c : palette) {
            o.write((c >> 16) & 0xFF);
            o.write((c >> 8) & 0xFF);
            o.write(c & 0xFF);
        }
        o.write(new byte[]{0x21, (byte) 0xFF, 0x0B});
        o.write("NETSCAPE2.0".getBytes("US-ASCII"));
        o.write(new byte[]{0x03, 0x01, 0x00, 0x00, 0x00});
        int prevCam = -1;
        for (int f = 0; f < frames.size(); f++) {
            int cam = (f / Math.max(1, switchEvery)) % tops.size();
            boolean full = cam != prevCam;
            prevCam = cam;
            int y0 = full ? 0 : th, hh = full ? h : bh;
            byte[] out = new byte[w * hh];
            int k = 0;
            if (full) {
                tops.get(cam).getPixels(px, 0, w, 0, 0, w, th);
                for (int i = 0; i < w * th; i++) out[k++] = (byte) map(px[i], palette, lut);
            }
            frames.get(f).getPixels(px, 0, w, 0, 0, w, bh);
            for (int i = 0; i < w * bh; i++) out[k++] = (byte) map(px[i], palette, lut);
            // Control: dejar el fotograma anterior debajo (disposal 1).
            o.write(new byte[]{0x21, (byte) 0xF9, 0x04, 0x04});
            le16(o, delayCs);
            o.write(new byte[]{0x00, 0x00});
            o.write(0x2C);
            le16(o, 0);
            le16(o, y0);
            le16(o, w);
            le16(o, hh);
            o.write(0x00);
            lzw(out, o);
        }
        o.write(0x3B);
        return o.toByteArray();
    }

    private static int map(int c, int[] palette, int[] lut) {
        int key = ((c >> 19) & 0x1F) << 10 | ((c >> 11) & 0x1F) << 5 | ((c >> 3) & 0x1F);
        int v = lut[key];
        if (v < 0) { v = nearest(palette, c); lut[key] = v; }
        return v;
    }

    private static int nearest(int[] pal, int c) {
        int best = 0, bd = Integer.MAX_VALUE;
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        for (int i = 0; i < pal.length; i++) {
            int dr = r - ((pal[i] >> 16) & 0xFF), dg = g - ((pal[i] >> 8) & 0xFF), db = b - (pal[i] & 0xFF);
            int d = dr * dr + dg * dg + db * db;
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    private static void le16(OutputStream o, int v) throws IOException {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
    }

    // --- LZW de GIF (mismo esquema que el codificador clásico de Kevin Weiner) ---
    private static void lzw(byte[] pixels, ByteArrayOutputStream o) throws IOException {
        final int minCode = 8, clear = 1 << minCode, eof = clear + 1, maxMax = 4096;
        o.write(minCode);
        Bits bits = new Bits(o);
        int nBits = minCode + 1, maxCode = (1 << nBits) - 1, next = eof + 1;
        boolean clearFlag = false;
        HashMap<Integer, Integer> dict = new HashMap<>();

        // output(code) con el ajuste de tamaño tras escribir, como en el codificador clásico.
        bits.put(clear, nBits);
        int ent = pixels[0] & 0xFF;
        for (int i = 1; i < pixels.length; i++) {
            int c = pixels[i] & 0xFF;
            int key = (c << 12) | ent;
            Integer v = dict.get(key);
            if (v != null) { ent = v; continue; }
            // output(ent)
            bits.put(ent, nBits);
            if (next > maxCode || clearFlag) {
                if (clearFlag) { nBits = minCode + 1; maxCode = (1 << nBits) - 1; clearFlag = false; }
                else { nBits++; maxCode = nBits == 12 ? maxMax : (1 << nBits) - 1; }
            }
            ent = c;
            if (next < maxMax) {
                dict.put(key, next++);
            } else {
                // Tabla llena: código de borrado y empezar de nuevo.
                dict.clear();
                next = eof + 1;
                clearFlag = true;
                bits.put(clear, nBits);
                nBits = minCode + 1; maxCode = (1 << nBits) - 1; clearFlag = false;
            }
        }
        bits.put(ent, nBits);
        if (next > maxCode) { nBits++; }
        bits.put(eof, nBits);
        bits.flush();
        o.write(0x00); // fin de los datos de la imagen
    }

    /** Escribe códigos de longitud variable en sub-bloques de hasta 255 bytes. */
    private static class Bits {
        private final ByteArrayOutputStream o;
        private final byte[] block = new byte[255];
        private int n = 0, acc = 0, accBits = 0;

        Bits(ByteArrayOutputStream o) { this.o = o; }

        void put(int code, int len) {
            acc |= code << accBits;
            accBits += len;
            while (accBits >= 8) {
                add(acc & 0xFF);
                acc >>>= 8;
                accBits -= 8;
            }
        }

        private void add(int b) {
            block[n++] = (byte) b;
            if (n == 255) writeBlock();
        }

        private void writeBlock() {
            if (n == 0) return;
            o.write(n);
            o.write(block, 0, n);
            n = 0;
        }

        void flush() {
            if (accBits > 0) { add(acc & 0xFF); acc = 0; accBits = 0; }
            writeBlock();
        }
    }

    /**
     * Guarda el GIF en Imágenes/NetatmoTemp con ese nombre (lo sustituye si ya existe) y devuelve
     * su dirección para poder compartirlo.
     */
    public static Uri save(Context c, byte[] gif, String name) throws IOException {
        ContentResolver cr = c.getContentResolver();
        Uri coll = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String rel = Environment.DIRECTORY_PICTURES + "/NetatmoTemp/";
        Uri uri = null;
        try (Cursor cur = cr.query(coll, new String[]{MediaStore.Images.Media._ID},
                MediaStore.Images.Media.DISPLAY_NAME + "=? AND " + MediaStore.Images.Media.RELATIVE_PATH + "=?",
                new String[]{name, rel}, null)) {
            if (cur != null && cur.moveToFirst()) {
                uri = android.content.ContentUris.withAppendedId(coll, cur.getLong(0));
            }
        } catch (Exception ignored) {}
        if (uri == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, rel);
            uri = cr.insert(coll, v);
        }
        if (uri == null) throw new IOException("No se pudo guardar el GIF");
        try (OutputStream os = cr.openOutputStream(uri, "wt")) {
            if (os == null) throw new IOException("No se pudo escribir el GIF");
            os.write(gif);
        }
        return uri;
    }
}
