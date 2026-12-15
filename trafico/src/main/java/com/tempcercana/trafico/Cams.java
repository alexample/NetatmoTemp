package com.tempcercana.trafico;

import android.content.Context;
import android.location.Location;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Catálogo de cámaras de la DGT (Punto de Acceso Nacional, DATEX2): posición, carretera, km e imagen.
 * Se descarga una vez por semana y se usa para buscar la cámara más cercana a una incidencia.
 */
final class Cams {
    private Cams() {}

    static final String URL = "https://nap.dgt.es/datex2/v3/dgt/DevicePublication/camaras_datex2_v36.xml";

    static final class Cam {
        String id, road = "", km = "", img;
        double lat, lon;
        float distM;
    }

    private static List<Cam> cache;

    static synchronized List<Cam> all(Context c) throws Exception {
        if (cache != null) return cache;
        File f = new File(c.getFilesDir(), "camaras_dgt.xml");
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 7 * 86400_000L) {
            try {
                byte[] b = Traffic.getBytes(URL);
                try (FileOutputStream os = new FileOutputStream(f)) { os.write(b); }
            } catch (Exception e) {
                if (!f.exists()) throw new Exception("catálogo de cámaras DGT: " + e.getMessage());
            }
        }
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
        }
        cache = parse(new String(b, "UTF-8"));
        AppLog.add(c, "Catálogo de cámaras DGT: " + cache.size() + " cámaras");
        return cache;
    }

    /** Cada cámara se reconoce por su imagen (…/camarasEtraffic/ID.jpg); se buscan posición, vía y km cerca. */
    static List<Cam> parse(String xml) {
        List<Cam> out = new ArrayList<>();
        Pattern img = Pattern.compile("https?://[^<\"\\s]*camarasEtraffic/(\\d+)\\.jpg");
        Pattern lat = Pattern.compile("latitude>\\s*(-?\\d+\\.\\d+)\\s*<");
        Pattern lon = Pattern.compile("longitude>\\s*(-?\\d+\\.\\d+)\\s*<");
        Pattern road = Pattern.compile("(?:roadName|roadNumber|roadIdentifier)>\\s*(?:<[^>]*>\\s*)*([A-Za-z]{1,3}-?\\d+[A-Za-z]?)\\s*<");
        Pattern km = Pattern.compile("(?:kilometerPoint|referencePointDistance|distanceAlong|pk)>\\s*(\\d+(?:\\.\\d+)?)\\s*<");
        Matcher m = img.matcher(xml);
        int prevEnd = 0;
        while (m.find()) {
            // En cada registro la posición, la vía y el km van antes de la imagen (fse:deviceUrl, el
            // último elemento): se toma el tramo desde la imagen anterior y el último valor de cada uno.
            String seg = xml.substring(prevEnd, m.end());
            prevEnd = m.end();
            Cam cam = new Cam();
            cam.id = m.group(1);
            cam.img = m.group(0);
            String la = last(lat, seg), lo = last(lon, seg);
            if (la == null || lo == null) continue;
            cam.lat = Double.parseDouble(la);
            cam.lon = Double.parseDouble(lo);
            String r = last(road, seg);
            if (r != null) cam.road = r.toUpperCase(Locale.ROOT);
            String k = last(km, seg);
            if (k != null) cam.km = k;
            out.add(cam);
        }
        return out;
    }

    private static String last(Pattern p, String s) {
        Matcher m = p.matcher(s);
        String v = null;
        while (m.find()) v = m.group(1);
        return v;
    }

    /** La cámara más cercana a (lat, lon) a menos de maxM metros, preferiblemente de la misma carretera. */
    static Cam nearest(Context c, double lat, double lon, String road, float maxM) throws Exception {
        return nearest(c, lat, lon, road, maxM, false);
    }

    /** sameRoad: solo cámaras de esa misma carretera (para no publicar la imagen de otra vía). */
    static Cam nearest(Context c, double lat, double lon, String road, float maxM, boolean sameRoad) throws Exception {
        float[] d = new float[1];
        Cam best = null;
        float bestScore = Float.MAX_VALUE;
        String r = road == null ? "" : road.replace("-", "").toUpperCase(Locale.ROOT);
        for (Cam cam : all(c)) {
            Location.distanceBetween(lat, lon, cam.lat, cam.lon, d);
            if (d[0] > maxM) continue;
            boolean same = !r.isEmpty() && cam.road.replace("-", "").equals(r);
            if (sameRoad && !same) continue;
            float score = d[0] * (same ? 0.5f : 1f);
            if (score < bestScore) { bestScore = score; best = cam; best.distM = d[0]; }
        }
        return best;
    }
}
