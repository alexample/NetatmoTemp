package com.tempcercana.sismo;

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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private EditText minMag, every, worldMin;
    private CheckBox enabled;
    private TextView status, log;
    private ImageView preview;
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
        SharedPreferences p = Check.prefs(this);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView intro = new TextView(this);
        intro.setText(Html.fromHtml("<b>Terremotos España</b><br>Cada pocos minutos mira el canal del Instituto Geográfico "
                + "Nacional (y USGS para todo el mundo). Si hay un terremoto nuevo en España de la magnitud elegida o más, o uno fuerte (5,5 o más) en cualquier parte del mundo, genera un GIF con el mapa "
                + "del epicentro, el mapa de España, profundidad, efectos probables y una gráfica de la actividad reciente. "
                + "Se guarda en Descargas/NetatmoTemp/" + Check.GIF + " y el texto en " + Check.TXT + " (también al portapapeles).",
                Html.FROM_HTML_MODE_COMPACT));
        root.addView(intro);

        preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setPadding(0, pad / 2, 0, pad / 2);
        preview.setOnClickListener(v -> { shownOk = -1; showPreview(); });
        root.addView(preview, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        minMag = field(root, "Magnitud mínima", String.valueOf(p.getFloat("min_mag", 2.5f)));
        minMag.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        worldMin = field(root, "Fuera de España: avisar desde magnitud", String.valueOf(p.getFloat("world_min", 5.5f)));
        worldMin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        every = field(root, "Comprobar cada (minutos, 5 o más)", String.valueOf(p.getInt("every_min", 10)));
        every.setInputType(InputType.TYPE_CLASS_NUMBER);
        enabled = new CheckBox(this);
        enabled.setText("Vigilancia activada");
        enabled.setChecked(p.getBoolean("enabled", true));
        root.addView(enabled);

        Button apply = new Button(this);
        apply.setText("Aplicar configuración");
        apply.setOnClickListener(v -> {
            save();
            Sched.schedule(this);
            Toast.makeText(this, "Guardado", Toast.LENGTH_SHORT).show();
            refresh();
        });
        root.addView(apply);
        Button now = new Button(this);
        now.setText("Comprobar ahora");
        now.setOnClickListener(v -> { save(); Sched.checkNow(this, false); });
        root.addView(now);
        Button test = new Button(this);
        test.setText("Probar: generar el GIF del último terremoto en España");
        test.setOnClickListener(v -> { save(); Sched.checkNow(this, true); Toast.makeText(this, "Generando…", Toast.LENGTH_SHORT).show(); });
        root.addView(test);
        Button share = new Button(this);
        share.setText("Compartir el último GIF");
        share.setOnClickListener(v -> {
            java.io.File f = new java.io.File(getFilesDir(), "ultimo.gif");
            if (!f.exists()) { Toast.makeText(this, "Aún no hay GIF", Toast.LENGTH_SHORT).show(); return; }
            try {
                Uri u = GifWriter.save(this, java.nio.file.Files.readAllBytes(f.toPath()), Check.GIF);
                Intent s = new Intent(Intent.ACTION_SEND).setType("image/gif").putExtra(Intent.EXTRA_STREAM, u)
                        .putExtra(Intent.EXTRA_TEXT, Check.prefs(this).getString("last_text", ""))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(s, "Compartir GIF"));
            } catch (Exception e) {
                Toast.makeText(this, "No se pudo: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        root.addView(share);
        Button battery = new Button(this);
        battery.setText("Quitar la optimización de batería (para que funcione en segundo plano)");
        battery.setOnClickListener(v -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        root.addView(battery);
        Button allFiles = new Button(this);
        allFiles.setText(GifWriter.allFiles() ? "Acceso a todos los archivos: CONCEDIDO (se sobrescribe siempre el mismo fichero)"
                : "Permitir acceso a todos los archivos (para no crear copias (1), (2)…)");
        allFiles.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT < 30) return;
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        });
        root.addView(allFiles);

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
        copy.setOnClickListener(v -> getSystemService(android.content.ClipboardManager.class)
                .setPrimaryClip(android.content.ClipData.newPlainText("Registro", AppLog.text(this))));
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
        try { ver.setText("Versión " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName
                + " · Datos: IGN, EMSC, USGS · Mapas: © colaboradores de OpenStreetMap"); } catch (Exception ignored) {}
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
        if (!p.contains("next")) { Sched.schedule(this); Sched.checkNow(this, false); }
    }

    @Override protected void onResume() { super.onResume(); h.removeCallbacks(tick); h.post(tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }

    private void save() {
        SharedPreferences.Editor e = Check.prefs(this).edit();
        try { e.putFloat("min_mag", Math.max(0f, Float.parseFloat(minMag.getText().toString().trim().replace(',', '.')))); } catch (Exception ignored) {}
        try { e.putFloat("world_min", Math.max(4.5f, Float.parseFloat(worldMin.getText().toString().trim().replace(',', '.')))); } catch (Exception ignored) {}
        try { e.putInt("every_min", Math.max(5, Integer.parseInt(every.getText().toString().trim()))); } catch (Exception ignored) {}
        e.putBoolean("enabled", enabled.isChecked());
        e.apply();
        new Thread(() -> { try { Backup.export(getApplicationContext()); } catch (Exception ignored) {} }).start();
    }

    private void showPreview() {
        long ok = Check.prefs(this).getLong("last_ok", 0);
        if (ok == shownOk) return;
        shownOk = ok;
        java.io.File f = new java.io.File(getFilesDir(), "ultimo.gif");
        if (!f.exists()) return;
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                android.graphics.drawable.Drawable d = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(f));
                preview.setImageDrawable(d);
                if (d instanceof android.graphics.drawable.AnimatedImageDrawable) ((android.graphics.drawable.AnimatedImageDrawable) d).start();
            } else {
                preview.setImageBitmap(android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath()));
            }
        } catch (Exception ignored) {}
    }

    private void refresh() {
        SharedPreferences p = Check.prefs(this);
        StringBuilder b = new StringBuilder();
        b.append("Vigilancia: ").append(p.getBoolean("enabled", true) ? "ACTIVADA, próxima comprobación " + p.getString("next", "—") : "desactivada");
        long ok = p.getLong("last_ok", 0);
        b.append("\nÚltimo GIF: ").append(ok == 0 ? "ninguno todavía"
                : java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(new java.util.Date(ok)));
        String t = p.getString("last_text", "");
        if (!t.isEmpty()) b.append("\n\nÚltimo texto:\n").append(t);
        status.setText(b.toString());
        log.setText(AppLog.text(this));
        showPreview();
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
