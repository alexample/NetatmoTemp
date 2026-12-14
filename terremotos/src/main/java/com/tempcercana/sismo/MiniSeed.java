package com.tempcercana.sismo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Calendar;
import java.util.TimeZone;

/** Lector mínimo de miniSEED 2 (enteros, reales, Steim1 y Steim2), un solo canal. */
final class MiniSeed {
    private MiniSeed() {}

    static final class Result {
        float[] data;
        double sps;
        long start;
    }

    static Result read(byte[] b) throws Exception {
        float[] out = new float[1 << 16];
        int n = 0, pos = 0;
        double sps = 0;
        long start = 0;
        while (pos + 48 <= b.length) {
            ByteBuffer bb = ByteBuffer.wrap(b, pos, Math.min(4096, b.length - pos)).slice();
            // Orden de bytes: el año debe ser razonable.
            bb.order(ByteOrder.BIG_ENDIAN);
            int year = bb.getShort(20) & 0xFFFF;
            if (year < 1900 || year > 2100) bb.order(ByteOrder.LITTLE_ENDIAN);
            year = bb.getShort(20) & 0xFFFF;
            int doy = bb.getShort(22) & 0xFFFF, hh = bb.get(24) & 0xFF, mm = bb.get(25) & 0xFF, ss = bb.get(26) & 0xFF;
            int frac = bb.getShort(28) & 0xFFFF;
            int ns = bb.getShort(30) & 0xFFFF;
            int fac = bb.getShort(32), mul = bb.getShort(34);
            int beginData = bb.getShort(44) & 0xFFFF, blk = bb.getShort(46) & 0xFFFF;
            int encoding = 11, recLen = 4096;
            ByteOrder dataOrder = ByteOrder.BIG_ENDIAN;
            // Blockette 1000: codificación, orden y tamaño del registro.
            int guard = 0;
            while (blk > 0 && blk + 8 <= bb.capacity() && guard++ < 8) {
                int type = bb.getShort(blk) & 0xFFFF, next = bb.getShort(blk + 2) & 0xFFFF;
                if (type == 1000) {
                    encoding = bb.get(blk + 4) & 0xFF;
                    dataOrder = (bb.get(blk + 5) & 0xFF) == 1 ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN;
                    recLen = 1 << (bb.get(blk + 6) & 0xFF);
                }
                blk = next;
            }
            if (recLen < 128 || recLen > 65536) recLen = 512;
            double rate = fac > 0 && mul > 0 ? fac * (double) mul : fac > 0 ? -fac / (double) mul
                    : mul > 0 ? -mul / (double) fac : 1.0 / ((double) fac * mul);
            if (sps == 0 && rate > 0) sps = rate;
            if (start == 0) {
                Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
                cal.clear();
                cal.set(year, 0, 1, hh, mm, ss);
                cal.add(Calendar.DAY_OF_YEAR, doy - 1);
                start = cal.getTimeInMillis() + frac / 10;
            }
            if (pos + recLen > b.length) break;
            ByteBuffer d = ByteBuffer.wrap(b, pos + beginData, recLen - beginData).slice().order(dataOrder);
            float[] rec = decode(d, encoding, ns);
            if (n + rec.length > out.length) out = java.util.Arrays.copyOf(out, Math.max(out.length * 2, n + rec.length));
            System.arraycopy(rec, 0, out, n, rec.length);
            n += rec.length;
            pos += recLen;
        }
        if (n == 0) throw new Exception("miniSEED sin datos");
        Result r = new Result();
        r.data = java.util.Arrays.copyOf(out, n);
        r.sps = sps;
        r.start = start;
        return r;
    }

    private static float[] decode(ByteBuffer d, int enc, int ns) throws Exception {
        float[] o = new float[ns];
        switch (enc) {
            case 1: for (int i = 0; i < ns; i++) o[i] = d.getShort(i * 2); return o;
            case 3: for (int i = 0; i < ns; i++) o[i] = d.getInt(i * 4); return o;
            case 4: for (int i = 0; i < ns; i++) o[i] = d.getFloat(i * 4); return o;
            case 5: for (int i = 0; i < ns; i++) o[i] = (float) d.getDouble(i * 8); return o;
            case 10: case 11: return steim(d, ns, enc == 11);
            default: throw new Exception("codificación miniSEED " + enc + " no soportada");
        }
    }

    private static int sx(int v, int bits) {
        return (v << (32 - bits)) >> (32 - bits);
    }

    /** Steim1 / Steim2: marcos de 64 bytes con diferencias empaquetadas. */
    private static float[] steim(ByteBuffer d, int ns, boolean s2) {
        float[] o = new float[ns];
        int[] diffs = new int[ns + 8];
        int nd = 0;
        int x0 = 0;
        int frames = d.capacity() / 64;
        outer:
        for (int f = 0; f < frames; f++) {
            int base = f * 64;
            int ctrl = d.getInt(base);
            for (int w = 1; w < 16; w++) {
                int nib = (ctrl >>> (30 - 2 * w)) & 3;
                int word = d.getInt(base + w * 4);
                if (f == 0 && w == 1) { x0 = word; continue; }
                if (f == 0 && w == 2) continue; // Xn
                if (nib == 0) continue;
                if (nib == 1) {
                    for (int k = 0; k < 4; k++) diffs[nd++] = (byte) (word >>> (24 - 8 * k));
                } else if (!s2) {
                    if (nib == 2) { diffs[nd++] = (short) (word >>> 16); diffs[nd++] = (short) word; }
                    else diffs[nd++] = word;
                } else {
                    int dnib = (word >>> 30) & 3;
                    if (nib == 2) {
                        if (dnib == 1) diffs[nd++] = sx(word & 0x3FFFFFFF, 30);
                        else if (dnib == 2) { diffs[nd++] = sx((word >>> 15) & 0x7FFF, 15); diffs[nd++] = sx(word & 0x7FFF, 15); }
                        else if (dnib == 3) for (int k = 0; k < 3; k++) diffs[nd++] = sx((word >>> (20 - 10 * k)) & 0x3FF, 10);
                    } else {
                        if (dnib == 0) for (int k = 0; k < 5; k++) diffs[nd++] = sx((word >>> (24 - 6 * k)) & 0x3F, 6);
                        else if (dnib == 1) for (int k = 0; k < 6; k++) diffs[nd++] = sx((word >>> (25 - 5 * k)) & 0x1F, 5);
                        else if (dnib == 2) for (int k = 0; k < 7; k++) diffs[nd++] = sx((word >>> (24 - 4 * k)) & 0xF, 4);
                    }
                }
                if (nd >= ns) break outer;
                if (nd > diffs.length - 8) break outer;
            }
        }
        long x = x0;
        if (ns > 0) o[0] = x0;
        for (int i = 1; i < ns && i < nd; i++) { x += diffs[i]; o[i] = x; }
        return o;
    }
}
