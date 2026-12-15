package com.tempcercana.trafico;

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
    /** Fotogramas de diseño plano: paleta con los 255 colores más frecuentes de todos ellos. */
    public static byte[] encodeFlat(List<Bitmap> frames, int delayCs) throws IOException {
        int w = frames.get(0).getWidth(), h = frames.get(0).getHeight();
        int[] all = new int[w * h * frames.size()];
        for (int f = 0; f < frames.size(); f++) frames.get(f).getPixels(all, f * w * h, w, 0, 0, w, h);
        int[] top = topColors(all, all.length, 255);
        int[] pal = new int[256];
        java.util.Arrays.fill(pal, 0xFF00FF);
        System.arraycopy(top, 0, pal, 0, top.length);
        int[] lut = newLut();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write("GIF89a".getBytes("US-ASCII"));
        le16(o, w);
        le16(o, h);
        o.write(0xF7);
        o.write(0);
        o.write(0);
        writePal(o, pal);
        o.write(new byte[]{0x21, (byte) 0xFF, 0x0B});
        o.write("NETSCAPE2.0".getBytes("US-ASCII"));
        o.write(new byte[]{0x03, 0x01, 0x00, 0x00, 0x00});
        for (int f = 0; f < frames.size(); f++) {
            byte[] out = new byte[w * h];
            for (int i = 0; i < w * h; i++) out[i] = (byte) map(all[f * w * h + i], pal, lut);
            o.write(new byte[]{0x21, (byte) 0xF9, 0x04, 0x00});
            le16(o, delayCs);
            o.write(new byte[]{0x00, 0x00});
            o.write(0x2C);
            le16(o, 0);
            le16(o, 0);
            le16(o, w);
            le16(o, h);
            o.write(0x00);
            lzw(out, o);
        }
        o.write(0x3B);
        return o.toByteArray();
    }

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
     * La imagen de arriba cambia cada switchEvery fotogramas. Cuando cambia, el fotograma completo
     * lleva su propia paleta (colores de la foto por corte de mediana + los de la pantalla) y la foto
     * va con difuminado de error; entre cambios solo se reescribe la parte del banner.
     */
    public static byte[] encodeWithTops(List<Bitmap> frames, int delayCs, List<Bitmap> tops, int hold) throws IOException {
        return encodeWithTops(frames, delayCs, tops, hold, 0);
    }

    public static byte[] encodeWithTops(List<Bitmap> frames, int delayCs, List<Bitmap> tops, int hold, int speedPx) throws IOException {
        List<List<Bitmap>> anim = new java.util.ArrayList<>();
        int[] holds = new int[tops.size()];
        for (int t = 0; t < tops.size(); t++) {
            anim.add(java.util.Collections.singletonList(tops.get(t)));
            holds[t] = hold;
        }
        return encodeAnimatedTops(frames, delayCs, anim, holds, speedPx);
    }

    /**
     * Igual, pero cada imagen de arriba puede ser animada (lista de fotogramas a 1 por fotograma del
     * GIF) y tener su propio tiempo fijo (holds). La animación sigue durante la transición.
     */
    public static byte[] encodeAnimatedTops(List<Bitmap> frames, int delayCs, List<List<Bitmap>> tops, int[] holds, int speedPx) throws IOException {
        int bw = frames.get(0).getWidth(), bh = frames.get(0).getHeight();
        int w = tops.get(0).get(0).getWidth(), th = tops.get(0).get(0).getHeight();
        int sc = Math.max(1, w / bw);          // el banner se amplía (sin suavizar) al ancho de la foto
        w = bw * sc;
        int h = th + bh * sc;
        int nt = tops.size();
        int speed = speedPx > 0 ? speedPx : 2 * 3 * sc;
        int trans = nt > 1 ? (w + speed - 1) / speed : 0;
        final int TR = 255;                    // índice transparente: píxel sin cambios
        int[] tmp = new int[bw * bh];
        frames.get(0).getPixels(tmp, 0, bw, 0, 0, bw, bh);
        int[] lcd = topColors(tmp, bw * bh, 96);
        // Cada cámara: su paleta (pantalla + colores de la foto, de varios fotogramas si es animada)
        // y sus fotogramas ya difuminados (se calculan al usarlos por primera vez).
        int[][] pals = new int[nt][];
        int[][] luts = new int[nt][];
        byte[][][] camIdx = new byte[nt][][];
        int[] px = new int[w * th];
        for (int t = 0; t < nt; t++) {
            List<Bitmap> fr = tops.get(t);
            int samples = Math.min(4, fr.size());
            int[] all = new int[w * th * samples];
            for (int k = 0; k < samples; k++)
                fr.get(k * fr.size() / samples).getPixels(all, k * w * th, w, 0, 0, w, th);
            pals[t] = palette(lcd, all, all.length);
            luts[t] = newLut();
            camIdx[t] = new byte[fr.size()][];
        }
        int[] start = new int[nt + 1];
        for (int t = 0; t < nt; t++) start[t + 1] = start[t] + Math.max(1, holds[t]) + trans;
        int total = start[nt];

        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write("GIF89a".getBytes("US-ASCII"));
        le16(o, w);
        le16(o, h);
        o.write(0xF7);
        o.write(0);
        o.write(0);
        writePal(o, pals[0]);
        o.write(new byte[]{0x21, (byte) 0xFF, 0x0B});
        o.write("NETSCAPE2.0".getBytes("US-ASCII"));
        o.write(new byte[]{0x03, 0x01, 0x00, 0x00, 0x00});
        int[] canvas = new int[w * h];          // color que se ve en cada píxel
        int[] want = new int[w * h];
        byte[] wantIdx = new byte[w * h];
        for (int f = 0; f < frames.size(); f++) {
            int ff = f % total, cam = 0;
            while (ff >= start[cam + 1]) cam++;
            int ph = ff - start[cam], hold = Math.max(1, holds[cam]), next = (cam + 1) % nt;
            int off = ph < hold ? 0 : Math.min(w, (ph - hold + 1) * speed);
            int ic = (trans + ph) % tops.get(cam).size();
            int in = ph < hold ? 0 : (ph - hold) % tops.get(next).size();
            byte[] curIdx = camFrame(tops, camIdx, pals, luts, cam, ic, px, w, th);
            byte[] nxtIdx = off > 0 ? camFrame(tops, camIdx, pals, luts, next, in, px, w, th) : null;
            int pi = off > 0 ? next : cam;     // paleta del fotograma
            int[] pal = pals[pi], lut = luts[pi];
            for (int y = 0; y < th; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int i = row + x;
                    boolean isNext = x >= w - off;
                    int t = isNext ? next : cam;
                    int idx = (isNext ? nxtIdx : curIdx)[i] & 0xFF;
                    want[i] = pals[t][idx];
                    wantIdx[i] = (byte) (t == pi ? idx : map(want[i], pal, lut));
                }
            }
            frames.get(f).getPixels(tmp, 0, bw, 0, 0, bw, bh);
            for (int y = 0; y < bh * sc; y++) {
                int row = (th + y) * w, src = (y / sc) * bw;
                for (int x = 0; x < w; x++) {
                    int c = tmp[src + x / sc] & 0xFFFFFF;
                    int idx = map(c, pal, lut);
                    want[row + x] = pal[idx];
                    wantIdx[row + x] = (byte) idx;
                }
            }
            int x0 = 0, y0 = 0, x1 = w - 1, y1 = h - 1;
            if (f > 0) {
                x0 = w; y0 = h; x1 = -1; y1 = -1;
                for (int y = 0; y < h; y++)
                    for (int x = 0, i = y * w; x < w; x++, i++)
                        if (want[i] != canvas[i]) {
                            if (x < x0) x0 = x;
                            if (x > x1) x1 = x;
                            if (y < y0) y0 = y;
                            y1 = y;
                        }
                if (x1 < 0) { x0 = 0; y0 = 0; x1 = 0; y1 = 0; }
            }
            int rw = x1 - x0 + 1, rh = y1 - y0 + 1;
            byte[] out = new byte[rw * rh];
            int k = 0;
            for (int y = y0; y <= y1; y++)
                for (int x = x0, i = y * w + x0; x <= x1; x++, i++) {
                    if (f > 0 && want[i] == canvas[i]) out[k++] = (byte) TR;
                    else { out[k++] = wantIdx[i]; canvas[i] = want[i]; }
                }
            o.write(new byte[]{0x21, (byte) 0xF9, 0x04, (byte) (f > 0 ? 0x05 : 0x04)});
            le16(o, delayCs);
            o.write(new byte[]{(byte) TR, 0x00});
            o.write(0x2C);
            le16(o, x0);
            le16(o, y0);
            le16(o, rw);
            le16(o, rh);
            o.write(0x87);
            writePal(o, pal);
            lzw(out, o);
        }
        o.write(0x3B);
        return o.toByteArray();
    }

    private static byte[] camFrame(List<List<Bitmap>> tops, byte[][][] camIdx, int[][] pals, int[][] luts,
                                   int t, int i, int[] px, int w, int th) {
        if (camIdx[t][i] == null) {
            tops.get(t).get(i).getPixels(px, 0, w, 0, 0, w, th);
            byte[] b = new byte[w * th];
            dither(px, w, th, pals[t], luts[t], b);
            camIdx[t][i] = b;
        }
        return camIdx[t][i];
    }

    private static int[] palette(int[] lcd, int[] photoPx, int len) {
        // 255 queda libre (transparente): pantalla + hasta 255 - pantalla colores de la foto.
        int[] photo = medianCut(photoPx, len, 255 - lcd.length);
        int[] pal = new int[256];
        java.util.Arrays.fill(pal, 0xFF00FF);
        System.arraycopy(lcd, 0, pal, 0, lcd.length);
        System.arraycopy(photo, 0, pal, lcd.length, Math.min(photo.length, 255 - lcd.length));
        return pal;
    }

    private static int[] newLut() {
        int[] l = new int[32768];
        java.util.Arrays.fill(l, -1);
        return l;
    }

    private static void writePal(OutputStream o, int[] pal) throws IOException {
        for (int c : pal) {
            o.write((c >> 16) & 0xFF);
            o.write((c >> 8) & 0xFF);
            o.write(c & 0xFF);
        }
    }

    /** Los n colores más frecuentes (a 5 bits por canal). */
    private static int[] topColors(int[] px, int len, int n) {
        int[] hist = new int[32768];
        int[] sample = new int[32768];
        for (int i = 0; i < len; i++) {
            int c = px[i], key = key(c);
            hist[key]++;
            sample[key] = c & 0xFFFFFF;
        }
        Integer[] keys = new Integer[32768];
        for (int i = 0; i < keys.length; i++) keys[i] = i;
        java.util.Arrays.sort(keys, (x, y) -> hist[y] - hist[x]);
        int m = 0;
        while (m < n && hist[keys[m]] > 0) m++;
        int[] out = new int[m];
        for (int i = 0; i < m; i++) out[i] = sample[keys[i]];
        return out;
    }

    private static int key(int c) {
        return ((c >> 19) & 0x1F) << 10 | ((c >> 11) & 0x1F) << 5 | ((c >> 3) & 0x1F);
    }

    /** Corte de mediana sobre el histograma a 5 bits por canal: n colores representativos de la foto. */
    private static int[] medianCut(int[] px, int len, int n) {
        int[] hist = new int[32768];
        for (int i = 0; i < len; i++) hist[key(px[i])]++;
        java.util.List<int[]> boxes = new java.util.ArrayList<>();
        int cnt = 0;
        for (int i = 0; i < hist.length; i++) if (hist[i] > 0) cnt++;
        int[] all = new int[cnt];
        cnt = 0;
        for (int i = 0; i < hist.length; i++) if (hist[i] > 0) all[cnt++] = i;
        boxes.add(all);
        while (boxes.size() < n) {
            // Caja a partir: la de mayor rango x población.
            int best = -1, bestCh = 0;
            long bestScore = 0;
            for (int bi = 0; bi < boxes.size(); bi++) {
                int[] bx = boxes.get(bi);
                if (bx.length < 2) continue;
                int[] mn = {31, 31, 31}, mx = {0, 0, 0};
                long pop = 0;
                for (int kk : bx) {
                    for (int ch = 0; ch < 3; ch++) {
                        int v = (kk >> (10 - 5 * ch)) & 0x1F;
                        if (v < mn[ch]) mn[ch] = v;
                        if (v > mx[ch]) mx[ch] = v;
                    }
                    pop += hist[kk];
                }
                int ch = 0;
                for (int c2 = 1; c2 < 3; c2++) if (mx[c2] - mn[c2] > mx[ch] - mn[ch]) ch = c2;
                long score = (long) (mx[ch] - mn[ch]) * pop;
                if (score > bestScore) { bestScore = score; best = bi; bestCh = ch; }
            }
            if (best < 0) break;
            int[] bx = boxes.remove(best);
            final int sh = 10 - 5 * bestCh;
            Integer[] sorted = new Integer[bx.length];
            for (int i = 0; i < bx.length; i++) sorted[i] = bx[i];
            java.util.Arrays.sort(sorted, (x, y) -> ((x >> sh) & 0x1F) - ((y >> sh) & 0x1F));
            long total = 0;
            for (int kk : bx) total += hist[kk];
            long acc = 0;
            int cut = 1;
            for (int i = 0; i < sorted.length - 1; i++) {
                acc += hist[sorted[i]];
                if (acc * 2 >= total) { cut = i + 1; break; }
                cut = i + 1;
            }
            int[] a = new int[cut], b = new int[sorted.length - cut];
            for (int i = 0; i < sorted.length; i++) { if (i < cut) a[i] = sorted[i]; else b[i - cut] = sorted[i]; }
            boxes.add(a);
            boxes.add(b);
        }
        int[] out = new int[boxes.size()];
        for (int bi = 0; bi < boxes.size(); bi++) {
            long r = 0, g = 0, bl = 0, pop = 0;
            for (int kk : boxes.get(bi)) {
                long hcount = hist[kk];
                r += (((kk >> 10) & 0x1F) * 255 / 31) * hcount;
                g += (((kk >> 5) & 0x1F) * 255 / 31) * hcount;
                bl += ((kk & 0x1F) * 255 / 31) * hcount;
                pop += hcount;
            }
            if (pop == 0) pop = 1;
            out[bi] = (int) (r / pop) << 16 | (int) (g / pop) << 8 | (int) (bl / pop);
        }
        return out;
    }

    /** Floyd-Steinberg para la foto. */
    private static void dither(int[] px, int w, int h, int[] pal, int[] lut, byte[] out) {
        int[] er = new int[(w + 2) * 2 * 3];
        int cur = 0, nxt = 1;
        for (int y = 0; y < h; y++) {
            java.util.Arrays.fill(er, nxt * (w + 2) * 3, (nxt + 1) * (w + 2) * 3, 0);
            for (int x = 0; x < w; x++) {
                int c = px[y * w + x];
                int base = (cur * (w + 2) + x + 1) * 3;
                int r = clamp(((c >> 16) & 0xFF) + er[base] / 16);
                int g = clamp(((c >> 8) & 0xFF) + er[base + 1] / 16);
                int b = clamp((c & 0xFF) + er[base + 2] / 16);
                int idx = map(r << 16 | g << 8 | b, pal, lut);
                out[y * w + x] = (byte) idx;
                int p = pal[idx];
                int[] e = {r - ((p >> 16) & 0xFF), g - ((p >> 8) & 0xFF), b - (p & 0xFF)};
                int nb = (nxt * (w + 2) + x + 1) * 3;
                for (int ch = 0; ch < 3; ch++) {
                    er[base + 3 + ch] += e[ch] * 7;
                    er[nb - 3 + ch] += e[ch] * 3;
                    er[nb + ch] += e[ch] * 5;
                    er[nb + 3 + ch] += e[ch];
                }
            }
            int t = cur; cur = nxt; nxt = t;
        }
    }

    private static int clamp(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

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
            if (pal[i] == 0xFF00FF) continue; // libre / transparente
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
    /**
     * Android 9 o anterior: no existe RELATIVE_PATH en MediaStore. Se escribe el fichero en la
     * carpeta pública (con el permiso de almacenamiento) y se registra en MediaStore para tener un
     * content:// que se pueda compartir.
     */
    private static Uri legacySave(Context c, byte[] data, String dirType, String name, String mime, boolean image) throws IOException {
        java.io.File dir = new java.io.File(Environment.getExternalStoragePublicDirectory(dirType), "NetatmoTemp");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Sin permiso para escribir en " + dir);
        java.io.File f = new java.io.File(dir, name);
        try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) { os.write(data); }
        ContentResolver cr = c.getContentResolver();
        @SuppressWarnings("deprecation")
        String DATA = MediaStore.MediaColumns.DATA;
        Uri coll = image ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI : MediaStore.Files.getContentUri("external");
        Uri uri = null;
        try (Cursor cur = cr.query(coll, new String[]{MediaStore.MediaColumns._ID}, DATA + "=?",
                new String[]{f.getAbsolutePath()}, null)) {
            if (cur != null && cur.moveToFirst()) uri = android.content.ContentUris.withAppendedId(coll, cur.getLong(0));
        } catch (Exception ignored) {}
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.SIZE, data.length);
        v.put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000);
        if (uri != null) {
            try { cr.update(uri, v, null, null); } catch (Exception ignored) {}
        } else {
            v.put(DATA, f.getAbsolutePath());
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.TITLE, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            uri = cr.insert(coll, v);
        }
        if (uri == null) throw new IOException("No se pudo registrar " + name);
        return uri;
    }

    /** ¿Tiene la app "Acceso a todos los archivos"? Entonces se sobrescribe siempre el mismo fichero. */
    static boolean allFiles() {
        return android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager();
    }

    /**
     * Con acceso a todos los archivos: escribe el fichero con su nombre de siempre (aunque lo creara
     * una instalación anterior), borra las copias "nombre (1).gif", "nombre_20261213_….gif" y lo
     * registra en la galería. Devuelve su content:// para compartirlo.
     */
    private static Uri directSave(Context c, byte[] data, String dirType, String name) throws IOException {
        java.io.File dir = new java.io.File(Environment.getExternalStoragePublicDirectory(dirType), "NetatmoTemp");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No se pudo crear " + dir);
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        java.util.regex.Pattern copy = java.util.regex.Pattern.compile(
                java.util.regex.Pattern.quote(base) + "( \\(\\d+\\)|_\\d{8}_\\d{4,6})" + java.util.regex.Pattern.quote(ext));
        java.util.List<String> paths = new java.util.ArrayList<>();
        java.io.File[] list = dir.listFiles();
        if (list != null) for (java.io.File f : list)
            if (copy.matcher(f.getName()).matches() && f.delete()) paths.add(f.getAbsolutePath());
        java.io.File out = new java.io.File(dir, name);
        try (java.io.FileOutputStream os = new java.io.FileOutputStream(out, false)) { os.write(data); }
        paths.add(out.getAbsolutePath());
        final Uri[] res = new Uri[1];
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        final String target = out.getAbsolutePath();
        android.media.MediaScannerConnection.scanFile(c, paths.toArray(new String[0]), null, (path, uri) -> {
            if (target.equals(path)) { res[0] = uri; done.countDown(); }
        });
        try { done.await(8, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return res[0] != null ? res[0] : Uri.fromFile(out);
    }

    /**
     * Borra NetatmoTemp/name (y sus copias "name (1)…") de Descargas e Imágenes.
     * Devuelve cuántos se borraron; los creados por una instalación anterior solo se pueden borrar
     * con "Acceso a todos los archivos".
     */
    public static int delete(Context c, String name) {
        int n = 0;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        java.util.regex.Pattern same = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(base)
                + "( \\(\\d+\\)|_\\d{8}_\\d{4,6})?" + java.util.regex.Pattern.quote(ext));
        if (allFiles() || android.os.Build.VERSION.SDK_INT < 29) {
            java.util.List<String> paths = new java.util.ArrayList<>();
            for (String type : new String[]{Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_PICTURES}) {
                java.io.File[] list = new java.io.File(Environment.getExternalStoragePublicDirectory(type), "NetatmoTemp").listFiles();
                if (list != null) for (java.io.File f : list)
                    if (same.matcher(f.getName()).matches() && f.delete()) { paths.add(f.getAbsolutePath()); n++; }
            }
            if (!paths.isEmpty()) android.media.MediaScannerConnection.scanFile(c, paths.toArray(new String[0]), null, null);
            return n;
        }
        ContentResolver cr = c.getContentResolver();
        Uri[] colls = {MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)};
        String[] rels = {Environment.DIRECTORY_DOWNLOADS + "/NetatmoTemp/", Environment.DIRECTORY_PICTURES + "/NetatmoTemp/"};
        for (int i = 0; i < colls.length; i++) {
            try (Cursor cur = cr.query(colls[i], new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME},
                    MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{rels[i]}, null)) {
                while (cur != null && cur.moveToNext()) {
                    if (!same.matcher(cur.getString(1)).matches()) continue;
                    try { n += cr.delete(android.content.ContentUris.withAppendedId(colls[i], cur.getLong(0)), null, null); }
                    catch (Exception ignored) { /* de otra instalación: sin permiso */ }
                }
            } catch (Exception ignored) {}
        }
        return n;
    }

    /** Guarda (o sustituye) un fichero en Descargas/NetatmoTemp. */
    public static Uri saveDownload(Context c, byte[] data, String name, String mime) throws IOException {
        if (allFiles()) return directSave(c, data, Environment.DIRECTORY_DOWNLOADS, name);
        if (android.os.Build.VERSION.SDK_INT < 29)
            return legacySave(c, data, Environment.DIRECTORY_DOWNLOADS, name, mime, false);
        ContentResolver cr = c.getContentResolver();
        Uri coll = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String rel = Environment.DIRECTORY_DOWNLOADS + "/NetatmoTemp/";
        Uri uri = null;
        try (Cursor cur = cr.query(coll, new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{name, rel}, null)) {
            if (cur != null && cur.moveToFirst()) uri = android.content.ContentUris.withAppendedId(coll, cur.getLong(0));
        } catch (Exception ignored) {}
        if (uri == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, rel);
            uri = cr.insert(coll, v);
        }
        if (uri == null) throw new IOException("No se pudo crear " + name);
        try (OutputStream os = cr.openOutputStream(uri, "wt")) {
            if (os == null) throw new IOException("No se pudo escribir " + name);
            os.write(data);
        }
        return uri;
    }

    public static Uri save(Context c, byte[] gif, String name) throws IOException {
        if (allFiles()) return directSave(c, gif, Environment.DIRECTORY_PICTURES, name);
        if (android.os.Build.VERSION.SDK_INT < 29)
            return legacySave(c, gif, Environment.DIRECTORY_PICTURES, name, "image/gif", true);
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
