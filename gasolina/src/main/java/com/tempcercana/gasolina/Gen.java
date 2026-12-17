package com.tempcercana.gasolina;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Genera el GIF de precios (y el texto) y lo guarda junto a los de NetatmoTemp. */
final class Gen {
    private Gen() {}

    static final String DEFAULT_REF = "Calle José Saramago, Alcorcón";
    static final String DEFAULT_TAG = "#Ensanchesur";
    static final String GIF = "gasolina.gif", TXT = "gasolina.txt";
    private static final Object LOCK = new Object();
    /** Ancho de los GIF (px). */
    static final int GW = 900;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(Fuel.PREFS, Context.MODE_PRIVATE);
    }

    /** Devuelve un resumen; los errores salen como excepción (y quedan en el registro). */
    static String run(Context c) throws Exception {
        Backup.maybeExport(c); // copia de seguridad cada 6 h
        synchronized (LOCK) {
            SharedPreferences p = prefs(c);
            AppLog.add(c, "Generando…");
            // 1) Punto de referencia.
            String ref = p.getString("ref", DEFAULT_REF).trim();
            double[] at = Fuel.parseCoords(ref);
            if (at == null && !ref.isEmpty()) {
                try { at = Fuel.geocode(c, ref); }
                catch (Exception e) { AppLog.add(c, "No se pudo localizar la dirección: " + e.getMessage()); }
            }
            if (at == null) at = lastLocation(c);
            if (at == null) throw new Exception("Sin punto de referencia: pon una dirección o coordenadas");
            AppLog.add(c, String.format(Locale.US, "Referencia: %.5f, %.5f", at[0], at[1]));
            // 2) Precios.
            int radius = Math.max(500, p.getInt("radius_m", 3000));
            int max = Math.max(1, Math.min(12, p.getInt("max", 8)));
            List<Fuel.Row> g95 = new ArrayList<>(), goa = new ArrayList<>();
            // Si el Ministerio devuelve la lista vacía o sin precios (le pasa a veces), se reintenta;
            // nunca se publica un GIF o un texto vacío.
            for (int attempt = 1; attempt <= 3; attempt++) {
                List<Fuel.Station> all = Fuel.fetch(c, p.getString("province", "28"), at[0], at[1]);
                List<Fuel.Station> near = new ArrayList<>();
                for (Fuel.Station s : all) if (s.distM <= radius) near.add(s);
                AppLog.add(c, "Gasolineras: " + all.size() + " en la provincia, " + near.size() + " a menos de " + radius + " m");
                g95 = Fuel.rows(c, near, Fuel.G95);
                goa = Fuel.rows(c, near, Fuel.GOA);
                if (!g95.isEmpty() || !goa.isEmpty()) break;
                if (attempt == 3) {
                    String why = all.isEmpty() ? "el Ministerio ha devuelto la lista vacía"
                            : near.isEmpty() ? "ninguna gasolinera a menos de " + radius + " m de la referencia (revisa la dirección)"
                            : "las gasolineras cercanas no traen precio";
                    throw new Exception("Sin precios (" + why + "): no se publica nada, se mantienen el GIF y el texto anteriores");
                }
                AppLog.add(c, "Sin precios: reintento en 1 minuto (" + attempt + "/2)");
                Thread.sleep(60_000L);
            }
            // 3) GIF: una página por carburante.
            String where = p.getString("tag", DEFAULT_TAG).trim();
            String sub = (where.isEmpty() ? "" : where + " · ") + "a menos de " + fmtKm(radius);
            // Mismo alto en las dos páginas: el de la que tenga más filas.
            int slots = Math.max(1, Math.max(Math.min(max, g95.size()), Math.min(max, goa.size())));
            // Histórico: se guarda en cada actualización y se copia a Descargas.
            PriceHistory.Point avg = PriceHistory.add(c, g95, goa);
            PriceHistory.export(c);
            AppLog.add(c, String.format(Locale.US, "Histórico guardado · media 95: %.3f € (%d) · gasóleo: %.3f € (%d)",
                    avg.g95.avg, avg.g95.n, avg.goa.avg, avg.goa.n));
            List<PriceHistory.Point> hist = PriceHistory.load(c, 30);
            Bitmap chart = FuelGif.chart(sub, hist, avg, GW, FuelGif.pageHeight(slots, GW));
            // Precios y gráfica de la media, alternados.
            List<Bitmap> pages = new ArrayList<>();
            pages.add(FuelGif.page("Gasolina 95", sub, g95, slots, GW));
            pages.add(chart);
            pages.add(FuelGif.page("Gasóleo A", sub, goa, slots, GW));
            pages.add(chart);
            byte[] gif = GifWriter.encodeFlat(pages, 500);
            Uri u1 = GifWriter.save(c, gif, GIF);
            GifWriter.saveDownload(c, gif, GIF, "image/gif");
            // 4) Texto para X (280 caracteres).
            String txt = tweet(where, g95, goa, avg);
            GifWriter.saveDownload(c, txt.getBytes("UTF-8"), TXT, "text/plain");
            p.edit().putString("last_text", txt).putString("last_uri", u1 == null ? "" : u1.toString())
                    .putLong("last_ok", System.currentTimeMillis()).apply();
            // El texto también al portapapeles (escribir en él está permitido en segundo plano).
            final Context app = c.getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    app.getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Gasolina", txt));
                    AppLog.add(app, "Texto copiado al portapapeles");
                } catch (Exception e) {
                    AppLog.add(app, "No se pudo copiar al portapapeles: " + e.getClass().getSimpleName());
                }
            });
            // 5) Subida a la web (si hay token de GitHub).
            if (WebUpload.enabled(p)) {
                try { AppLog.add(c, "Web: " + WebUpload.upload(c, WebUpload.build(g95, goa, radius))); }
                catch (Exception e) { AppLog.add(c, "Web: no se pudieron subir los precios: " + e.getMessage()); }
            }
            String sum = "GIF y texto guardados en Descargas/NetatmoTemp (" + g95.size() + " de gasolina, " + goa.size() + " de gasóleo)";
            AppLog.add(c, sum);
            return sum;
        }
    }

    private static String fmtKm(int m) {
        return m % 1000 == 0 ? (m / 1000) + " km" : String.format(Locale.getDefault(), "%.1f km", m / 1000f);
    }

    @SuppressWarnings("MissingPermission")
    private static double[] lastLocation(Context c) {
        try {
            LocationManager lm = c.getSystemService(LocationManager.class);
            Location best = null;
            for (String prov : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(prov);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            return best == null ? null : new double[]{best.getLatitude(), best.getLongitude()};
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- Texto ----------

    private static String item(Fuel.Row r, Locale l) {
        String brand = FuelGif.cap1(r.st.brand.isEmpty() ? "Gasolinera" : r.st.brand);
        if (brand.length() > 14) brand = brand.substring(0, 14).trim();
        String ch = "";
        if (!Double.isNaN(r.prev)) {
            double d = r.price - r.prev;
            ch = Math.abs(d) < 0.0005 ? " =" : String.format(l, " %s%.3f", d < 0 ? "▼" : "▲", Math.abs(d));
        }
        return String.format(l, "%.3f %s%s", r.price, brand, ch);
    }

    static String tweet(String where, List<Fuel.Row> g95, List<Fuel.Row> goa, PriceHistory.Point avg) {
        Locale l = new Locale("es", "ES");
        String head = "⛽ Gasolineras más baratas" + (where.isEmpty() ? "" : " cerca de " + where)
                + " (" + new java.text.SimpleDateFormat("dd/MM HH:mm", l).format(new java.util.Date()) + ")";
        String media = avg == null || (avg.g95.n == 0 && avg.goa.n == 0) ? ""
                : "\n📊 Media: 95 " + (avg.g95.n == 0 ? "–" : String.format(l, "%.3f €", avg.g95.avg))
                + " · gasóleo " + (avg.goa.n == 0 ? "–" : String.format(l, "%.3f €", avg.goa.avg));
        for (int withAvg = 1; withAvg >= 0; withAvg--)
        for (int n = 4; n >= 1; n--) {
            if (withAvg == 1 && n < 2) continue; // antes quitar la media que quedarse con una sola gasolinera
            for (int tag = 1; tag >= 0; tag--) {
                StringBuilder b = new StringBuilder(head);
                if (withAvg == 1) b.append(media);
                b.append("\nGasolina 95: ");
                for (int i = 0; i < Math.min(n, g95.size()); i++) b.append(i > 0 ? " · " : "").append(item(g95.get(i), l));
                b.append("\nGasóleo A: ");
                for (int i = 0; i < Math.min(n, goa.size()); i++) b.append(i > 0 ? " · " : "").append(item(goa.get(i), l));
                if (tag == 1) b.append("\n#gasolina #Alcorcón");
                if (xLength(b.toString()) <= 280) return b.toString();
            }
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
