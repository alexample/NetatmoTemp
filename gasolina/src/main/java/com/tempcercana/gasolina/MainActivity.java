package com.tempcercana.gasolina;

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
    private EditText ref, tag, province, radius, max, times, ghToken, ghRepo;
    private CheckBox enabled;
    private TextView status, log;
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
        SharedPreferences p = Gen.prefs(this);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView intro = new TextView(this);
        intro.setText(Html.fromHtml("<b>Gasolina cerca</b><br>Genera un GIF con los precios de gasolina 95 y gasóleo A "
                + "de las gasolineras cercanas, de más barata a más cara, con el cambio respecto al precio anterior de cada una. "
                + "Se guarda en Descargas/NetatmoTemp/" + Gen.GIF + " (y el texto en " + Gen.TXT + ").", Html.FROM_HTML_MODE_COMPACT));
        root.addView(intro);

        ref = field(root, "Referencia: dirección o coordenadas (lat, lon)", p.getString("ref", Gen.DEFAULT_REF));
        tag = field(root, "Lugar en el GIF y el texto", p.getString("tag", Gen.DEFAULT_TAG));
        radius = field(root, "Radio en metros", String.valueOf(p.getInt("radius_m", 3000)));
        radius.setInputType(InputType.TYPE_CLASS_NUMBER);
        max = field(root, "Máximo de gasolineras por carburante (1-12)", String.valueOf(p.getInt("max", 8)));
        max.setInputType(InputType.TYPE_CLASS_NUMBER);
        province = field(root, "Código de provincia (Madrid = 28)", p.getString("province", "28"));
        province.setInputType(InputType.TYPE_CLASS_NUMBER);
        enabled = new CheckBox(this);
        enabled.setText("Generar automáticamente a estas horas");
        enabled.setChecked(p.getBoolean("enabled", true));
        root.addView(enabled);
        times = field(root, "Horas, separadas por comas", p.getString("times", "08:00, 14:00, 20:00"));
        ghToken = field(root, "Token de GitHub para subir los precios a la web (vacío = no subir)", p.getString("gh_token", ""));
        ghToken.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        ghRepo = field(root, "Repositorio de la web", p.getString("gh_repo", WebUpload.DEFAULT_REPO));

        Button apply = new Button(this);
        apply.setText("Aplicar configuración");
        apply.setOnClickListener(v -> {
            save();
            Sched.schedule(this);
            refresh();
            String nx = Gen.prefs(this).getString("next", "");
            Toast.makeText(this, nx.isEmpty() ? "Guardado" : "Guardado. Próxima: " + nx, Toast.LENGTH_LONG).show();
        });
        root.addView(apply);

        Button now = new Button(this);
        now.setText("Generar ahora");
        now.setOnClickListener(v -> {
            save();
            Toast.makeText(this, "Generando… mira el registro", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String msg;
                try { msg = Gen.run(this); } catch (Throwable e) {
                    msg = "Error: " + e.getMessage();
                    AppLog.add(this, "ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                }
                final String m = msg;
                h.post(() -> { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); refresh(); });
            }).start();
        });
        root.addView(now);

        Button share = new Button(this);
        share.setText("Compartir el último GIF");
        share.setOnClickListener(v -> {
            String u = Gen.prefs(this).getString("last_uri", "");
            if (u.isEmpty()) { Toast.makeText(this, "Aún no hay GIF: pulsa Generar ahora", Toast.LENGTH_SHORT).show(); return; }
            String t = Gen.prefs(this).getString("last_text", "");
            if (!t.isEmpty()) getSystemService(android.content.ClipboardManager.class)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Gasolina", t));
            Intent s = new Intent(Intent.ACTION_SEND).setType("image/gif")
                    .putExtra(Intent.EXTRA_STREAM, Uri.parse(u)).putExtra(Intent.EXTRA_TEXT, t)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(s, "Compartir GIF (el texto queda en el portapapeles)"));
        });
        root.addView(share);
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
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
        if (!p.contains("next")) Sched.schedule(this);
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
        e.putString("ref", ref.getText().toString().trim());
        e.putString("tag", tag.getText().toString().trim());
        e.putString("province", province.getText().toString().trim().isEmpty() ? "28" : province.getText().toString().trim());
        try { e.putInt("radius_m", Math.max(500, Math.min(50000, Integer.parseInt(radius.getText().toString().trim())))); } catch (Exception ignored) {}
        try { e.putInt("max", Math.max(1, Math.min(12, Integer.parseInt(max.getText().toString().trim())))); } catch (Exception ignored) {}
        e.putBoolean("enabled", enabled.isChecked());
        e.putString("times", times.getText().toString().trim());
        e.putString("gh_token", ghToken.getText().toString().trim());
        e.putString("gh_repo", ghRepo.getText().toString().trim().isEmpty() ? WebUpload.DEFAULT_REPO : ghRepo.getText().toString().trim());
        e.apply();
        new Thread(() -> { try { Backup.export(getApplicationContext()); } catch (Exception ignored) {} }).start();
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
        String t = p.getString("last_text", "");
        if (!t.isEmpty()) b.append("\n\nÚltimo texto:\n").append(t);
        status.setText(b.toString());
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
