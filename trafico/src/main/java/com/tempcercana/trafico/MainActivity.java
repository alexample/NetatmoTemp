package com.tempcercana.trafico;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.text.InputType;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private EditText key, ref, tag, dests, cams, shots, every, incKm, times, mapCenter, mapZoom, roads;
    private CheckBox enabled, watch, major;
    private TextView status, log;
    private android.widget.ImageView preview;
    private long shownOk = -1;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            h.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Gen.migrate(this);
        Gen.migrate3(this);
        Gen.migrate5(this);
        SharedPreferences p = Gen.prefs(this);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView intro = new TextView(this);
        intro.setText(Html.fromHtml("<b>Tráfico cerca</b><br>Genera un GIF con un timelapse de las cámaras de la DGT, "
                + "el mapa de tráfico, los tiempos de viaje a los destinos (comparados con lo habitual a esa hora) y las "
                + "incidencias cercanas. Se guarda en Descargas/NetatmoTemp/" + Gen.GIF + " y el texto en " + Gen.TXT
                + " (también al portapapeles).", Html.FROM_HTML_MODE_COMPACT));
        root.addView(intro);

        // Vista del último GIF generado (animado en Android 9 o superior).
        preview = new android.widget.ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        preview.setPadding(0, pad / 2, 0, pad / 2);
        preview.setOnClickListener(v -> { shownOk = -1; showPreview(); });
        root.addView(preview, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        key = field(root, "Clave de TomTom (gratis en my.tomtom.com)", p.getString("tomtom_key", ""));
        Button getKey = new Button(this);
        getKey.setText("Conseguir clave de TomTom");
        getKey.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://my.tomtom.com/"))));
        root.addView(getKey);
        ref = field(root, "Punto de salida: dirección o coordenadas (lat, lon)", p.getString("ref", Gen.DEFAULT_REF));
        tag = field(root, "Lugar en el GIF y el texto", p.getString("tag", Gen.DEFAULT_TAG));
        dests = field(root, "Destinos, uno por línea: Nombre | dirección o lat, lon", p.getString("dests", Gen.DEFAULT_DESTS));
        dests.setSingleLine(false);
        dests.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        cams = field(root, "Cámaras (una dirección por línea)", p.getString("cams", Gen.DEFAULT_CAMS));
        cams.setSingleLine(false);
        cams.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_VARIATION_URI);
        shots = field(root, "Capturas del timelapse (1-10)", String.valueOf(p.getInt("shots", 6)));
        shots.setInputType(InputType.TYPE_CLASS_NUMBER);
        every = field(root, "Segundos entre capturas (10-600; 240 = 4 min)", String.valueOf(p.getInt("every_s", 240)));
        every.setInputType(InputType.TYPE_CLASS_NUMBER);
        incKm = field(root, "Radio de incidencias desde casa en km (8 incluye el tramo cercano de la M-40)", String.valueOf(p.getInt("inc_km", 8)));
        incKm.setInputType(InputType.TYPE_CLASS_NUMBER);
        roads = field(root, "Carreteras vigiladas (separadas por comas; vacío = todas). Solo se publican incidencias con retraso",
                p.getString("roads", Inc.DEFAULT_ROADS));
        mapCenter = field(root, "Centro del mapa: dirección o coordenadas (por defecto IKEA Alcorcón)",
                p.getString("map_center", Gen.DEFAULT_MAP_CENTER));
        mapZoom = field(root, "Zoom del mapa (10 = muy lejos … 16 = muy cerca)", String.valueOf(p.getInt("map_zoom", 14)));
        mapZoom.setInputType(InputType.TYPE_CLASS_NUMBER);
        enabled = new CheckBox(this);
        enabled.setText("Generar automáticamente a estas horas");
        enabled.setChecked(p.getBoolean("enabled", true));
        root.addView(enabled);
        times = field(root, "Horas, separadas por comas", p.getString("times", Gen.DEFAULT_TIMES));
        watch = new CheckBox(this);
        watch.setText("Vigilar incidencias nuevas cada 30 min en autovías y carreteras: si aparece alguna, "
                + "se escribe " + Inc.GIF + " e " + Inc.TXT + " (y el texto va al portapapeles)");
        watch.setChecked(p.getBoolean("watch", true));
        root.addView(watch);
        major = new CheckBox(this);
        major.setText("Solo incidencias importantes (accidentes, cortes, averías y retenciones de 5 min o más)");
        major.setChecked(p.getBoolean("inc_major", true));
        root.addView(major);
        Button watchNow = new Button(this);
        watchNow.setText("Comprobar incidencias ahora");
        watchNow.setOnClickListener(v -> { save(); Sched.watchNow(this); Toast.makeText(this, "Comprobando…", Toast.LENGTH_SHORT).show(); });
        root.addView(watchNow);

        Button apply = new Button(this);
        apply.setText("Aplicar configuración");
        apply.setOnClickListener(v -> {
            save();
            Sched.schedule(this);
            Sched.scheduleWatch(this);
            refresh();
            String nx = Gen.prefs(this).getString("next", "");
            Toast.makeText(this, nx.isEmpty() ? "Guardado" : "Guardado. Próxima: " + nx, Toast.LENGTH_LONG).show();
        });
        root.addView(apply);

        Button now = new Button(this);
        now.setText("Generar ahora");
        now.setOnClickListener(v -> {
            save();
            Sched.runNow(this);
            Toast.makeText(this, "Generando… con 4 min entre tomas tarda unos 20 min; puedes salir de la app", Toast.LENGTH_LONG).show();
        });
        root.addView(now);
        Button battery = new Button(this);
        battery.setText("Quitar la optimización de batería (para que funcione en segundo plano)");
        battery.setOnClickListener(v -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        root.addView(battery);
        Button allFiles = new Button(this);
        allFiles.setText(GifWriter.allFiles() ? "Acceso a todos los archivos: CONCEDIDO (se sobrescribe siempre el mismo fichero)"
                : "Permitir acceso a todos los archivos (para no crear copias (1), (2)…)");
        allFiles.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT < 30) {
                Toast.makeText(this, "En esta versión de Android no hace falta", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        });
        root.addView(allFiles);

        Button share = new Button(this);
        share.setText("Compartir el último GIF");
        share.setOnClickListener(v -> {
            String u = Gen.prefs(this).getString("last_uri", "");
            if (u.isEmpty()) { Toast.makeText(this, "Aún no hay GIF: pulsa Generar ahora", Toast.LENGTH_SHORT).show(); return; }
            String t = Gen.prefs(this).getString("last_text", "");
            if (!t.isEmpty()) getSystemService(android.content.ClipboardManager.class)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Tráfico", t));
            Intent s = new Intent(Intent.ACTION_SEND).setType("image/gif")
                    .putExtra(Intent.EXTRA_STREAM, Uri.parse(u)).putExtra(Intent.EXTRA_TEXT, t)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(s, "Compartir GIF (el texto queda en el portapapeles)"));
        });
        root.addView(share);

        Backup.attach(this, root, () -> { Sched.schedule(this); recreate(); });
        status = new TextView(this);
        status.setPadding(0, pad, 0, 0);
        status.setTextIsSelectable(true);
        root.addView(status);

        TextView lt = new TextView(this);
        lt.setPadding(0, pad, 0, 0);
        lt.setText(Html.fromHtml("<b>Registro (lo más reciente arriba)</b>", Html.FROM_HTML_MODE_COMPACT));
        root.addView(lt);
        LinearLayout lb = new LinearLayout(this);
        Button copy = new Button(this);
        copy.setText("Copiar");
        copy.setOnClickListener(v -> {
            getSystemService(android.content.ClipboardManager.class)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Registro", AppLog.text(this)));
            Toast.makeText(this, "Registro copiado", Toast.LENGTH_SHORT).show();
        });
        Button clear = new Button(this);
        clear.setText("Borrar");
        clear.setOnClickListener(v -> { AppLog.clear(this); refresh(); });
        lb.addView(copy);
        lb.addView(clear);
        root.addView(lb);
        log = new TextView(this);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        root.addView(log);

        TextView ver = new TextView(this);
        ver.setPadding(0, pad, 0, 0);
        try { ver.setText("Versión " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName); }
        catch (Exception ignored) {}
        root.addView(ver);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
        if (!p.contains("next")) Sched.schedule(this);
        if (!p.contains("watch_next")) Sched.scheduleWatch(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.removeCallbacks(tick);
        h.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }

    private void save() {
        SharedPreferences.Editor e = Gen.prefs(this).edit();
        e.putString("tomtom_key", key.getText().toString().trim());
        e.putString("ref", ref.getText().toString().trim());
        e.putString("tag", tag.getText().toString().trim());
        e.putString("dests", dests.getText().toString().trim());
        e.putString("cams", cams.getText().toString().trim());
        try { e.putInt("shots", Math.max(1, Math.min(10, Integer.parseInt(shots.getText().toString().trim())))); } catch (Exception ignored) {}
        try { e.putInt("every_s", Math.max(10, Math.min(600, Integer.parseInt(every.getText().toString().trim())))); } catch (Exception ignored) {}
        try { e.putInt("inc_km", Math.max(1, Math.min(30, Integer.parseInt(incKm.getText().toString().trim())))); } catch (Exception ignored) {}
        e.putString("map_center", mapCenter.getText().toString().trim());
        try { e.putInt("map_zoom", Math.max(10, Math.min(16, Integer.parseInt(mapZoom.getText().toString().trim())))); } catch (Exception ignored) {}
        e.putBoolean("enabled", enabled.isChecked());
        e.putBoolean("watch", watch.isChecked());
        e.putString("roads", roads.getText().toString().trim());
        e.putBoolean("inc_major", major.isChecked());
        e.putString("times", times.getText().toString().trim());
        e.apply();
        new Thread(() -> { try { Backup.export(getApplicationContext()); } catch (Exception ignored) {} }).start();
    }

    /** Muestra el último GIF (solo lo vuelve a cargar si hay uno nuevo). */
    private void showPreview() {
        long ok = Gen.prefs(this).getLong("last_ok", 0);
        if (ok == shownOk) return;
        java.io.File f = new java.io.File(getFilesDir(), "ultimo.gif");
        if (!f.exists()) { preview.setImageDrawable(null); shownOk = ok; return; }
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                android.graphics.drawable.Drawable d = android.graphics.ImageDecoder.decodeDrawable(
                        android.graphics.ImageDecoder.createSource(f));
                preview.setImageDrawable(d);
                if (d instanceof android.graphics.drawable.AnimatedImageDrawable)
                    ((android.graphics.drawable.AnimatedImageDrawable) d).start();
            } else {
                preview.setImageBitmap(android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath()));
            }
            shownOk = ok;
        } catch (Exception e) {
            AppLog.add(this, "No se pudo mostrar el GIF: " + e.getMessage());
            shownOk = ok;
        }
    }

    private void refresh() {
        SharedPreferences p = Gen.prefs(this);
        StringBuilder b = new StringBuilder();
        b.append("Generación automática: ").append(p.getBoolean("enabled", true) ? "ACTIVADA" : "desactivada");
        String nx = p.getString("next", "");
        if (p.getBoolean("enabled", true)) b.append("\nPróxima: ").append(nx.isEmpty() ? "ninguna (revisa las horas)" : nx);
        long ok = p.getLong("last_ok", 0);
        b.append("\nÚltimo GIF: ").append(ok == 0 ? "ninguno todavía"
                : java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(new java.util.Date(ok)));
        b.append("\nVigilancia de incidencias: ").append(p.getBoolean("watch", true)
                ? "ACTIVADA, próxima " + p.getString("watch_next", "—") : "desactivada");
        String it = p.getString("inc_text", "");
        if (!it.isEmpty()) b.append("\n\nÚltima incidencia nueva:\n").append(it);
        String t = p.getString("last_text", "");
        if (!t.isEmpty()) b.append("\n\nÚltimo texto:\n").append(t);
        status.setText(b.toString());
        showPreview();
        log.setText(AppLog.text(this));
    }

    private EditText field(LinearLayout root, String label, String value) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, (int) (12 * getResources().getDisplayMetrics().density), 0, 0);
        root.addView(l);
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        root.addView(e);
        return e;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Backup.onResult(this, requestCode, resultCode, data, () -> { Sched.schedule(this); recreate(); });
    }
}
