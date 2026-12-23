package com.tempcercana;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.text.method.LinkMovementMethod;
import android.text.Html;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Pantalla de configuración: credenciales de Netatmo, intervalo y arranque/parada. */
public class MainActivity extends Activity {

    private EditText clientId, clientSecret, refreshToken, interval, report;
    private EditText anomaly, tolerance;
    private TextView compare, logView;
    private EditText fixedStation, fixedCoords;
    private CheckBox barAlerts;
    private android.widget.RadioGroup themeGroup;
    private EditText barWind, barRain;
    private CheckBox asConversation, moveMode, retroLcd, watchNotif, filterOutliers, gifAuto, xEnabled, xAutoOpen;
    private EditText xTimes, camUrls, tweetPlace, predTimes, predPlace, alertZone;
    private CheckBox predEnabled, alertEnabled;
    private TextView xText;
    private android.widget.RadioGroup viewMode, watchImage;
    private static final String[] VIEW_MODES = {
            "Automático: en marcha, la más fría; parado, de día la media de la zona y de noche la más cercana",
            "Media de la zona", "Estación más cercana", "Estación más fría"};
    private String shownRefresh = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);

        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad * 2, pad, pad);

        TextView help = new TextView(this);
        help.setText(Html.fromHtml(
                "<b>Temperatura de la estación Netatmo más cercana</b><br><br>"
                + "1. Entra en <a href='https://dev.netatmo.com/apps'>dev.netatmo.com/apps</a> con tu cuenta Netatmo "
                + "(gratuita) y crea una app.<br>"
                + "2. Copia el <i>client ID</i> y el <i>client secret</i>.<br>"
                + "3. En la misma página, en <i>Token generator</i>, elige el ámbito <b>read_station</b>, "
                + "pulsa <i>Generate Token</i> y copia el <i>refresh token</i>.<br>",
                Html.FROM_HTML_MODE_COMPACT));
        help.setMovementMethod(LinkMovementMethod.getInstance());
        root.addView(help);
        Backup.attach(this, root, this::recreate);

        clientId = field(root, "Client ID", p.getString("client_id", ""), false);
        clientSecret = field(root, "Client secret", p.getString("client_secret", ""), true);
        shownRefresh = p.getString("refresh_token", "");
        refreshToken = field(root, "Refresh token", p.getString("refresh_token", ""), true);
        interval = field(root, "Intervalo de actualización (minutos, mín. 5)",
                String.valueOf(p.getInt("interval_min", 10)), false);
        interval.setInputType(InputType.TYPE_CLASS_NUMBER);
        anomaly = field(root, "Radio de búsqueda en metros (máx. 1000): se elige la estación más fría",
                String.valueOf(p.getInt("radius_m", 1000)), false);
        anomaly.setInputType(InputType.TYPE_CLASS_NUMBER);
        tolerance = field(root, "Tolerancia máxima respecto a la mediana de la zona (°C): fuera de ella se retira",
                String.format(java.util.Locale.getDefault(), "%.1f", p.getFloat("tolerance_c", 3f)), false);
        tolerance.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        fixedStation = field(root, "Seguir solo una estación: su ID (vacío = elegir automáticamente). "
                + "Los ID salen en la lista de estaciones comprobadas, al final de esta pantalla",
                p.getString("fixed_station", ""), false);
        fixedCoords = field(root, "Ubicación de esa estación si está lejos de ti (lat, lon). En Google Maps mantén "
                + "pulsado el sitio y copia las coordenadas, o pega aquí el enlace",
                p.getString("fixed_coords", ""), false);

        report = field(root, "Parte con todos los datos (humedad, presión, lluvia, viento) cada X minutos (0 = desactivado)",
                String.valueOf(p.getInt("report_min", 60)), false);
        report.setInputType(InputType.TYPE_CLASS_NUMBER);

        TextView vm = new TextView(this);
        vm.setPadding(0, pad, 0, 0);
        vm.setText(Html.fromHtml("<b>Qué temperatura mostrar</b>", Html.FROM_HTML_MODE_COMPACT));
        root.addView(vm);
        viewMode = new android.widget.RadioGroup(this);
        for (int i = 0; i < VIEW_MODES.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setText(VIEW_MODES[i]);
            rb.setId(1000 + i);
            viewMode.addView(rb);
        }
        viewMode.check(1000 + p.getInt("view_mode", 0));
        root.addView(viewMode);
        filterOutliers = new CheckBox(this);
        filterOutliers.setText("Sin dispersión: retirar las estaciones fuera de la tolerancia");
        filterOutliers.setChecked(p.getBoolean("filter_outliers", true));
        root.addView(filterOutliers);

        moveMode = new CheckBox(this);
        moveMode.setText("Modo movimiento: al desplazarte (p. ej. en coche) actualizar cada ~400 m");
        moveMode.setChecked(p.getBoolean("move_mode", true));
        root.addView(moveMode);

        watchNotif = new CheckBox(this);
        watchNotif.setText("Notificación única: la temperatura en una sola notificación que también llega al reloj");
        watchNotif.setChecked(p.getBoolean("watch_notif", false));
        root.addView(watchNotif);

        TextView th = new TextView(this);
        th.setText("Tema del GIF del tiempo:");
        root.addView(th);
        themeGroup = new android.widget.RadioGroup(this);
        String[] topts = {"Normal (fondo oscuro)", "Navideño (fondo blanco, paisaje nevado y luces)",
                "Automático: navideño del 15 de diciembre al 7 de enero"};
        int curTheme = p.getInt("theme", p.getBoolean("xmas", true) ? 2 : 0);
        for (int i = 0; i < topts.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setId(3000 + i);
            rb.setText(topts[i]);
            themeGroup.addView(rb);
        }
        themeGroup.check(3000 + curTheme);
        root.addView(themeGroup);

        barAlerts = new CheckBox(this);
        barAlerts.setText("Viento y lluvia fuertes: mostrar su valor en la barra, al lado de la temperatura");
        barAlerts.setChecked(p.getBoolean("bar_alerts", true));
        root.addView(barAlerts);
        TextView bw = new TextView(this);
        bw.setText("Viento (racha o medio) desde, km/h:");
        root.addView(bw);
        barWind = new EditText(this);
        barWind.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        barWind.setText(String.valueOf(p.getInt("bar_wind_kmh", 40)));
        root.addView(barWind);
        TextView br = new TextView(this);
        br.setText("Lluvia en la última hora desde, mm/h:");
        root.addView(br);
        barRain = new EditText(this);
        barRain.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        barRain.setText(String.valueOf(p.getFloat("bar_rain_mm", 2f)));
        root.addView(barRain);
        TextView wi = new TextView(this);
        wi.setText("Imagen que llega al reloj:");
        root.addView(wi);
        watchImage = new android.widget.RadioGroup(this);
        String[] wopts = {"Pantalla con todos los datos (foto actual)", "Banner GIF animado"};
        for (int i = 0; i < wopts.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setText(wopts[i]);
            rb.setId(2000 + i);
            watchImage.addView(rb);
        }
        watchImage.check(2000 + p.getInt("watch_image", 0));
        root.addView(watchImage);
        // Se aplica al momento: guarda la elección y reenvía la notificación del reloj con la imagen nueva.
        watchImage.setOnCheckedChangeListener((g, id) -> {
            getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit()
                    .putInt("watch_image", Math.max(0, id - 2000)).apply();
            try {
                startForegroundService(new Intent(this, TempService.class).setAction(TempService.ACTION_WATCH));
            } catch (Exception ignored) {}
        });
        camUrls = field(root, "Cámaras encima del banner (una dirección por línea; vacío = sin cámaras)",
                p.getString("cam_urls", TempService.DEFAULT_CAMS), false);
        camUrls.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_VARIATION_URI);
        camUrls.setSingleLine(false);

        Button hideSvc = new Button(this);
        hideSvc.setText("Ocultar la notificación de servicio");
        hideSvc.setOnClickListener(v -> {
            // Android exige una notificación para el servicio, pero deja desactivar su canal: la app sigue funcionando.
            Intent i = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, TempService.SERVICE_CHANNEL);
            try { startActivity(i); } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            }
        });
        root.addView(hideSvc);

        Button gif = new Button(this);
        gif.setText("Crear GIF (rótulo con la información) y compartir");
        gif.setOnClickListener(v -> {
            if (!getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("enabled", false)) {
                Toast.makeText(this, "Primero pulsa «Guardar e iniciar» y espera al primer dato", Toast.LENGTH_LONG).show();
                return;
            }
            Toast.makeText(this, "Creando el GIF…", Toast.LENGTH_SHORT).show();
            startForegroundService(new Intent(this, TempService.class).setAction(TempService.ACTION_GIF));
        });
        root.addView(gif);
        gifAuto = new CheckBox(this);
        gifAuto.setText("Regenerar el GIF en cada actualización (Imágenes/NetatmoTemp/banner.gif)");
        gifAuto.setChecked(p.getBoolean("gif_auto", false));
        root.addView(gifAuto);

        Button hist = new Button(this);
        hist.setText("Exportar histórico (CSV por horas y muestras)");
        hist.setOnClickListener(v -> new Thread(() -> {
            try {
                History h = new History(this);
                java.util.ArrayList<android.net.Uri> uris = new java.util.ArrayList<>();
                android.net.Uri a = h.copyToDownloads(History.HOURS), b = h.copyToDownloads(History.RAW);
                if (a != null) uris.add(a);
                if (b != null) uris.add(b);
                runOnUiThread(() -> {
                    if (uris.isEmpty()) {
                        Toast.makeText(this, "Aún no hay histórico", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Toast.makeText(this, "Guardado en Descargas/NetatmoTemp", Toast.LENGTH_LONG).show();
                    Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/csv")
                            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Compartir histórico"));
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start());
        root.addView(hist);

        xEnabled = new CheckBox(this);
        xEnabled.setText("A estas horas, guardar el GIF y el texto del tuit en Descargas/NetatmoTemp/ (" + TempService.X_FILE + " y " + TempService.X_TEXT_FILE + ", siempre los mismos ficheros)");
        xEnabled.setChecked(p.getBoolean("x_enabled", false));
        root.addView(xEnabled);
        xAutoOpen = new CheckBox(this);
        xAutoOpen.setText("Abrir X automáticamente a esa hora con el GIF (necesita el permiso \"Mostrar sobre otras aplicaciones\")");
        xAutoOpen.setChecked(p.getBoolean("x_auto_open", false));
        xAutoOpen.setOnCheckedChangeListener((v, on) -> {
            if (on && !android.provider.Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Activa \"Permitir mostrar sobre otras aplicaciones\" y vuelve", Toast.LENGTH_LONG).show();
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
                }
            }
        });
        xAutoOpen.setVisibility(android.view.View.GONE); // ya no se abre X: solo se deja el fichero
        root.addView(xAutoOpen);
        xTimes = field(root, "Horas, separadas por comas (p. ej. 09:00, 14:00, 21:00)",
                p.getString("x_times", "09:00, 14:00, 21:00"), false);
        xText = new TextView(this);
        xText.setTextIsSelectable(true);
        xText.setPadding(0, pad / 2, 0, 0);
        root.addView(xText);
        Button copyX = new Button(this);
        copyX.setText("Copiar texto para X");
        copyX.setOnClickListener(v -> {
            String t = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getString("x_text", "");
            Toast.makeText(this, ShareXActivity.copy(this, t) ? "Texto copiado" : "Aún no hay texto preparado",
                    Toast.LENGTH_SHORT).show();
        });
        root.addView(copyX);
        Button testX = new Button(this);
        testX.setText("Probar: guardar el GIF programado dentro de 1 minuto");
        testX.setOnClickListener(v -> {
            try {
                startForegroundService(new Intent(this, TempService.class).setAction(TempService.ACTION_X_SOON));
                Toast.makeText(this, "Dentro de 1 minuto se guardará el GIF", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, "No se pudo: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        TextView predTitle = new TextView(this);
        predTitle.setText(Html.fromHtml("<br><b>Previsión del día en texto</b><br>Guarda Descargas/NetatmoTemp/"
                + TempService.PRED_FILE + " (y lo copia al portapapeles) con la previsión de Open-Meteo: por la mañana, el día; "
                + "por la tarde, lo que queda; desde las 20:00, el día siguiente.", Html.FROM_HTML_MODE_COMPACT));
        root.addView(predTitle);
        predEnabled = new CheckBox(this);
        predEnabled.setText("Generar la previsión a estas horas");
        predEnabled.setChecked(p.getBoolean("pred_enabled", true));
        root.addView(predEnabled);
        predTimes = field(root, "Horas de la previsión", p.getString("pred_times", TempService.DEFAULT_PRED_TIMES), false);
        predPlace = field(root, "Lugar en el texto de la previsión", p.getString("pred_place", TempService.DEFAULT_PRED_PLACE), false);
        Button predNow = new Button(this);
        predNow.setText("Generar la previsión ahora");
        predNow.setOnClickListener(v -> {
            save();
            try {
                startForegroundService(new Intent(this, TempService.class).setAction(TempService.ACTION_PRED_NOW));
                Toast.makeText(this, "Generando la previsión…", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "No se pudo: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        root.addView(predNow);
        TextView alertTitle = new TextView(this);
        alertTitle.setText(Html.fromHtml("<br><b>Avisos de AEMET</b><br>Cada 30 min mira los avisos de la zona. Si hay uno nuevo "
                + "(amarillo, naranja o rojo) guarda Descargas/NetatmoTemp/" + TempService.ALERT_GIF + " y " + TempService.ALERT_TXT
                + ", lo copia al portapapeles y avisa. Mientras dure, sale en la cabecera del informe programado. "
                + "Zona ES219 = Metropolitana y Henares (Alcorcón).", Html.FROM_HTML_MODE_COMPACT));
        root.addView(alertTitle);
        alertEnabled = new CheckBox(this);
        alertEnabled.setText("Vigilar avisos meteorológicos");
        alertEnabled.setChecked(p.getBoolean("alert_enabled", true));
        root.addView(alertEnabled);
        alertZone = field(root, "Zona de aviso (código MeteoAlarm)", p.getString("alert_zone", Alerts.DEFAULT_ZONE), false);
        Button alertNow = new Button(this);
        alertNow.setText("Comprobar avisos ahora (genera el GIF si hay alguno)");
        alertNow.setOnClickListener(v -> {
            save();
            try {
                startForegroundService(new Intent(this, TempService.class).setAction(TempService.ACTION_ALERT_NOW));
                Toast.makeText(this, "Comprobando avisos…", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "No se pudo: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        root.addView(alertNow);
        Button applyX = new Button(this);
        applyX.setText("Aplicar configuración (guardar y reprogramar horas)");
        applyX.setOnClickListener(v -> {
            save();
            try {
                startForegroundService(new Intent(this, TempService.class).setAction(TempService.ACTION_APPLY));
            } catch (Exception e) {
                Toast.makeText(this, "No se pudo: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                refreshXStatus();
                String nx = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getString("x_next", "");
                boolean on = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("x_enabled", false);
                Toast.makeText(this, !on ? "Guardado. Ficheros programados desactivados"
                        : nx.isEmpty() ? "Guardado, pero no hay ninguna hora válida"
                        : "Guardado. Próxima: " + nx, Toast.LENGTH_LONG).show();
            }, 1500);
        });
        tweetPlace = field(root, "Lugar en el tuit y el informe (vacío = el de la estación)",
                p.getString("tweet_place", TempService.DEFAULT_TWEET_PLACE), false);
        root.addView(applyX);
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
        root.addView(testX);

        retroLcd = new CheckBox(this);
        retroLcd.setText("Pantalla retro de móvil antiguo al desplegar la notificación");
        retroLcd.setChecked(p.getBoolean("retro_lcd", true));
        root.addView(retroLcd);

        asConversation = new CheckBox(this);
        asConversation.setText("Mostrar como conversación (por encima de WhatsApp y demás)");
        asConversation.setChecked(p.getBoolean("as_conversation", true));
        root.addView(asConversation);

        Button start = new Button(this);
        start.setText("Guardar e iniciar");
        start.setOnClickListener(v -> { save(); requestAndStart(); });
        root.addView(start);

        Button stop = new Button(this);
        stop.setText("Detener");
        stop.setOnClickListener(v -> {
            getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit().putBoolean("enabled", false).apply();
            stopService(new Intent(this, TempService.class));
            Toast.makeText(this, "Detenido", Toast.LENGTH_SHORT).show();
        });
        root.addView(stop);

        TextView bk = new TextView(this);
        bk.setPadding(0, pad * 2, 0, 0);
        bk.setText(Html.fromHtml("<b>Copia de seguridad</b><br>Exporta justo antes de desinstalar "
                + "y vuelve a importar después de instalar la versión nueva.", Html.FROM_HTML_MODE_COMPACT));
        root.addView(bk);

        Button export = new Button(this);
        export.setText("Exportar configuración");
        export.setOnClickListener(v -> {
            save();
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "netatmotemp-config.json");
            startActivityForResult(i, REQ_EXPORT);
        });
        root.addView(export);

        Button imp = new Button(this);
        imp.setText("Importar configuración");
        imp.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*");
            startActivityForResult(i, REQ_IMPORT);
        });
        root.addView(imp);

        TextView note = new TextView(this);
        note.setPadding(0, pad, 0, 0);
        note.setText("Consejo: desactiva la optimización de batería para esta app para que siga "
                + "actualizándose con la pantalla apagada.");
        root.addView(note);

        TextView ch = new TextView(this);
        ch.setPadding(0, pad * 2, 0, 0);
        ch.setText(Html.fromHtml("<b>Estaciones cercanas (última comprobación)</b>", Html.FROM_HTML_MODE_COMPACT));
        root.addView(ch);
        compare = new TextView(this);
        compare.setTypeface(android.graphics.Typeface.MONOSPACE);
        compare.setTextIsSelectable(true);
        root.addView(compare);

        TextView logTitle = new TextView(this);
        logTitle.setPadding(0, pad, 0, 0);
        logTitle.setText(Html.fromHtml("<b>Registro (lo más reciente arriba)</b>", Html.FROM_HTML_MODE_COMPACT));
        root.addView(logTitle);
        LinearLayout logBtns = new LinearLayout(this);
        Button logRefresh = new Button(this);
        logRefresh.setText("Actualizar");
        logRefresh.setOnClickListener(v -> refreshLog());
        Button logCopy = new Button(this);
        logCopy.setText("Copiar");
        logCopy.setOnClickListener(v -> {
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                    android.content.ClipData.newPlainText("Registro", AppLog.text(this)));
            Toast.makeText(this, "Registro copiado", Toast.LENGTH_SHORT).show();
        });
        Button logClear = new Button(this);
        logClear.setText("Borrar");
        logClear.setOnClickListener(v -> { AppLog.clear(this); refreshLog(); });
        logBtns.addView(logRefresh);
        logBtns.addView(logCopy);
        logBtns.addView(logClear);
        root.addView(logBtns);
        logView = new TextView(this);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextSize(11);
        logView.setTextIsSelectable(true);
        root.addView(logView);

        TextView ver = new TextView(this);
        ver.setPadding(0, pad, 0, 0);
        try {
            ver.setText("Versión " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (Exception ignored) {}
        root.addView(ver);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private EditText field(LinearLayout root, String label, String value, boolean secret) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setPadding(0, 24, 0, 0);
        root.addView(tv);
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(value);
        et.setInputType(InputType.TYPE_CLASS_TEXT
                | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_NORMAL));
        root.addView(et);
        return et;
    }

    private static final int REQ_EXPORT = 10, REQ_IMPORT = 11;
    private static final String[] STR_KEYS = {"client_id", "client_secret", "refresh_token", "access_token"};

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (Backup.onResult(this, requestCode, resultCode, data, this::recreate)) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        try {
            if (requestCode == REQ_EXPORT) {
                JSONObject j = new JSONObject();
                for (String k : STR_KEYS) j.put(k, p.getString(k, ""));
                j.put("expires_at", p.getLong("expires_at", 0));
                j.put("interval_min", p.getInt("interval_min", 10));
                j.put("radius_m", p.getInt("radius_m", 1000));
                j.put("tolerance_c", p.getFloat("tolerance_c", 3f));
                j.put("fixed_station", p.getString("fixed_station", ""));
                j.put("fixed_coords", p.getString("fixed_coords", ""));
                j.put("report_min", p.getInt("report_min", 60));
                j.put("as_conversation", p.getBoolean("as_conversation", true));
                j.put("move_mode", p.getBoolean("move_mode", true));
                j.put("view_mode", p.getInt("view_mode", 0));
                j.put("filter_outliers", p.getBoolean("filter_outliers", true));
                j.put("retro_lcd", p.getBoolean("retro_lcd", true));
                j.put("watch_notif", p.getBoolean("watch_notif", false));
                j.put("watch_image", p.getInt("watch_image", 0));
                j.put("gif_auto", p.getBoolean("gif_auto", false));
                j.put("x_enabled", p.getBoolean("x_enabled", false));
                j.put("x_auto_open", p.getBoolean("x_auto_open", false));
                j.put("x_times", p.getString("x_times", "09:00, 14:00, 21:00"));
                j.put("cam_urls", p.getString("cam_urls", TempService.DEFAULT_CAMS));
                j.put("tweet_place", p.getString("tweet_place", TempService.DEFAULT_TWEET_PLACE));
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    os.write(j.toString(2).getBytes(StandardCharsets.UTF_8));
                }
                Toast.makeText(this, "Configuración exportada", Toast.LENGTH_LONG).show();
            } else if (requestCode == REQ_IMPORT) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                }
                JSONObject j = new JSONObject(bos.toString("UTF-8"));
                SharedPreferences.Editor e = p.edit();
                for (String k : STR_KEYS) {
                    if (!j.has(k)) continue;
                    // No importar un token que Netatmo ya ha sustituido (dejaría la app sin acceso).
                    if (k.equals("refresh_token") && NetatmoClient.isUsedRefresh(this, j.optString(k))) continue;
                    if (k.equals("access_token") && NetatmoClient.isUsedRefresh(this, j.optString("refresh_token"))) continue;
                    e.putString(k, j.optString(k));
                }
                if (j.has("expires_at")) e.putLong("expires_at", j.optLong("expires_at"));
                if (j.has("interval_min")) e.putInt("interval_min", j.optInt("interval_min", 10));
                if (j.has("radius_m")) e.putInt("radius_m", j.optInt("radius_m", 1000));
                if (j.has("tolerance_c")) e.putFloat("tolerance_c", (float) j.optDouble("tolerance_c", 3));
                if (j.has("fixed_station")) e.putString("fixed_station", j.optString("fixed_station", ""));
                if (j.has("fixed_coords")) e.putString("fixed_coords", j.optString("fixed_coords", ""));
                if (j.has("report_min")) e.putInt("report_min", j.optInt("report_min", 60));
                if (j.has("as_conversation")) e.putBoolean("as_conversation", j.optBoolean("as_conversation", true));
                if (j.has("move_mode")) e.putBoolean("move_mode", j.optBoolean("move_mode", true));
                if (j.has("view_mode")) e.putInt("view_mode", j.optInt("view_mode", 0));
                if (j.has("filter_outliers")) e.putBoolean("filter_outliers", j.optBoolean("filter_outliers", true));
                if (j.has("retro_lcd")) e.putBoolean("retro_lcd", j.optBoolean("retro_lcd", true));
                if (j.has("watch_notif")) e.putBoolean("watch_notif", j.optBoolean("watch_notif", false));
                if (j.has("watch_image")) e.putInt("watch_image", j.optInt("watch_image", 0));
                if (j.has("gif_auto")) e.putBoolean("gif_auto", j.optBoolean("gif_auto", false));
                if (j.has("x_enabled")) e.putBoolean("x_enabled", j.optBoolean("x_enabled", false));
                if (j.has("x_auto_open")) e.putBoolean("x_auto_open", j.optBoolean("x_auto_open", false));
                if (j.has("tweet_place")) e.putString("tweet_place", j.optString("tweet_place", TempService.DEFAULT_TWEET_PLACE));
                if (j.has("cam_urls")) e.putString("cam_urls", j.optString("cam_urls", TempService.DEFAULT_CAMS));
                if (j.has("x_times")) e.putString("x_times", j.optString("x_times", "09:00, 14:00, 21:00"));
                e.commit();
                Toast.makeText(this, "Configuración importada. Pulsa «Guardar e iniciar»", Toast.LENGTH_LONG).show();
                recreate(); // recargar los campos con los valores importados
            }
        } catch (Exception ex) {
            Toast.makeText(this, "Error: " + ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void save() {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        SharedPreferences.Editor e = p.edit();
        String rt = refreshToken.getText().toString().trim();
        if (rt.equals(shownRefresh) || NetatmoClient.isUsedRefresh(this, rt)) {
            // No lo ha cambiado el usuario, o es uno ya gastado (Netatmo lo sustituyó por otro):
            // conservar el guardado, que es el vigente.
            rt = p.getString("refresh_token", rt);
            refreshToken.setText(rt);
        } else {
            e.remove("access_token").remove("expires_at"); // credenciales nuevas: forzar renovación
        }
        int rep = 0;
        try { rep = Integer.parseInt(report.getText().toString().trim()); } catch (Exception ignored) {}
        if (rep > 0) rep = Math.max(5, rep);
        int radius = 1000;
        try { radius = Math.max(200, Math.min(NetatmoClient.MAX_RADIUS_M, Integer.parseInt(anomaly.getText().toString().trim()))); }
        catch (Exception ignored) {}
        float tol = 3f;
        try { tol = Math.max(0.5f, Math.min(15f, Float.parseFloat(tolerance.getText().toString().trim().replace(',', '.')))); }
        catch (Exception ignored) {}
        int min = 10;
        try { min = Math.max(5, Integer.parseInt(interval.getText().toString().trim())); } catch (Exception ignored) {}
        e.putString("client_id", clientId.getText().toString().trim())
                .putString("client_secret", clientSecret.getText().toString().trim())
                .putString("refresh_token", rt)
                .putInt("interval_min", min)
                .putInt("radius_m", radius)
                .putFloat("tolerance_c", tol)
                .putString("fixed_station", fixedStation.getText().toString().trim().toLowerCase(java.util.Locale.ROOT))
                .putString("fixed_coords", fixedCoords.getText().toString().trim())
                .putInt("report_min", rep)
                .putBoolean("as_conversation", asConversation.isChecked())
                .putBoolean("move_mode", moveMode.isChecked())
                .putInt("view_mode", Math.max(0, viewMode.getCheckedRadioButtonId() - 1000))
                .putBoolean("filter_outliers", filterOutliers.isChecked())
                .putBoolean("retro_lcd", retroLcd.isChecked())
                .putBoolean("watch_notif", watchNotif.isChecked())
                .putBoolean("bar_alerts", barAlerts.isChecked())
                .putInt("theme", Math.max(0, themeGroup.getCheckedRadioButtonId() - 3000))
                .putInt("bar_wind_kmh", parseIntOr(barWind.getText().toString(), 40))
                .putFloat("bar_rain_mm", (float) parseDoubleOr(barRain.getText().toString(), 2.0))
                .putInt("watch_image", Math.max(0, watchImage.getCheckedRadioButtonId() - 2000))
                .putBoolean("gif_auto", gifAuto.isChecked())
                .putBoolean("x_enabled", xEnabled.isChecked())
                .putBoolean("x_auto_open", xAutoOpen.isChecked())
                .putString("x_times", xTimes.getText().toString().trim())
                .putBoolean("pred_enabled", predEnabled.isChecked())
                .putBoolean("alert_enabled", alertEnabled.isChecked())
                .putString("alert_zone", alertZone.getText().toString().trim().isEmpty() ? Alerts.DEFAULT_ZONE : alertZone.getText().toString().trim().toUpperCase())
                .putString("pred_times", predTimes.getText().toString().trim().isEmpty() ? TempService.DEFAULT_PRED_TIMES : predTimes.getText().toString().trim())
                .putString("pred_place", predPlace.getText().toString().trim())
                .putString("cam_urls", camUrls.getText().toString().trim())
                .putString("tweet_place", tweetPlace.getText().toString().trim())
                .apply();
        shownRefresh = rt; // lo que se ve en el campo es ya lo guardado
        NetatmoClient.resetThrottle(); // credenciales o ajustes nuevos: consultar a Netatmo de verdad
    }

    private void requestAndStart() {
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        // Android 9 o anterior: permiso de almacenamiento para guardar el GIF y los CSV.
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (need.isEmpty()) startTempService();
        else requestPermissions(need.toArray(new String[0]), 1);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == 7) {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                checkStoragePermission();
            return;
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startTempService();
        } else {
            Toast.makeText(this, "Hace falta el permiso de ubicación", Toast.LENGTH_LONG).show();
        }
    }

    private boolean storageAsked = false;

    /**
     * Android 9 o anterior: sin el permiso de almacenamiento no se pueden guardar el GIF ni el texto
     * (tras desinstalar e instalar se pierde). Se pide al abrir la app; si se denegó para siempre,
     * se ofrece abrir los ajustes de la app.
     */
    private void checkStoragePermission() {
        if (Build.VERSION.SDK_INT >= 29
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) return;
        if (!storageAsked) {
            storageAsked = true;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 7);
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Falta el permiso de almacenamiento")
                .setMessage("Sin él no se pueden guardar el GIF ni el texto en Descargas/NetatmoTemp. "
                        + "Abre Permisos → Almacenamiento y actívalo.")
                .setPositiveButton("Abrir ajustes", (d, w) -> startActivity(new Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName()))))
                .setNegativeButton("Ahora no", null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkStoragePermission();
        // El servicio renueva el token: mostrar siempre el vigente (si no lo estás editando).
        if (refreshToken != null && refreshToken.getText().toString().trim().equals(shownRefresh)) {
            String cur = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getString("refresh_token", "");
            refreshToken.setText(cur);
            shownRefresh = cur;
        }
        refreshXStatus();
        logHandler.removeCallbacks(logTick);
        logHandler.post(logTick); // registro y estado al día mientras se ve la pantalla
        if (compare != null) {
            SharedPreferences pp = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
            String err = pp.getString("last_error", "");
            compare.setText(pp.getString("last_compare", "Aún no hay datos. Pulsa «Guardar e iniciar» y vuelve en un momento.")
                    + (err.isEmpty() ? "" : "\n\nÚltimo error (" + pp.getInt("error_count", 0) + " en total):\n" + err));
        }
        // Al abrir la app, el servicio recupera el acceso a la ubicación (Android solo lo da en primer plano
        // tras un reinicio) y pide una posición nueva.
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (p.getBoolean("enabled", false)
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                startForegroundService(new Intent(this, TempService.class).setAction(TempService.ACTION_RESUME));
            } catch (Exception ignored) {}
        }
    }

    private final android.os.Handler logHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable logTick = new Runnable() {
        @Override public void run() {
            refreshLog();
            refreshXStatus();
            logHandler.postDelayed(this, 3000);
        }
    };

    private void refreshLog() {
        if (logView != null) logView.setText(AppLog.text(this));
    }

    @Override
    protected void onPause() {
        super.onPause();
        logHandler.removeCallbacks(logTick);
    }

    private void refreshXStatus() {
        if (xText == null) return;
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        String t = p.getString("x_text", ""), st = p.getString("x_status", ""), nx = p.getString("x_next", "");
        boolean on = p.getBoolean("x_enabled", false);
        StringBuilder b = new StringBuilder();
        b.append("Ficheros programados: ").append(on ? "ACTIVADO" : "desactivado (marca la casilla y pulsa Aplicar)");
        if (on) b.append("\nPróxima hora programada: ").append(nx.isEmpty() ? "ninguna (revisa las horas)" : nx);
        if (!st.isEmpty()) b.append("\nÚltimo GIF programado: ").append(st);
        b.append("\n").append(t.isEmpty() ? "Último texto para X: aún no hay ninguno." : "Último texto para X:\n" + t);
        xText.setText(b.toString());
    }

    private void startTempService() {
        getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit().putBoolean("enabled", true).commit();
        Intent i = new Intent(this, TempService.class);
        stopService(i); // reinicia para aplicar la configuración nueva
        startForegroundService(i);
        Toast.makeText(this, "Iniciado: mira la barra de notificaciones", Toast.LENGTH_SHORT).show();
    }

    private static int parseIntOr(String v, int d) { try { return Math.max(1, Integer.parseInt(v.trim())); } catch (Exception e) { return d; } }
    private static double parseDoubleOr(String v, double d) { try { return Math.max(0.1, Double.parseDouble(v.trim().replace(',', '.'))); } catch (Exception e) { return d; } }
}
