package com.tempcercana;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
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

import java.util.ArrayList;
import java.util.List;

/** Pantalla de configuración: credenciales de Netatmo, intervalo y arranque/parada. */
public class MainActivity extends Activity {

    private EditText clientId, clientSecret, refreshToken, interval;
    private CheckBox asConversation;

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

        clientId = field(root, "Client ID", p.getString("client_id", ""), false);
        clientSecret = field(root, "Client secret", p.getString("client_secret", ""), true);
        refreshToken = field(root, "Refresh token", p.getString("refresh_token", ""), true);
        interval = field(root, "Intervalo de actualización (minutos, mín. 5)",
                String.valueOf(p.getInt("interval_min", 10)), false);
        interval.setInputType(InputType.TYPE_CLASS_NUMBER);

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

        TextView note = new TextView(this);
        note.setPadding(0, pad, 0, 0);
        note.setText("Consejo: desactiva la optimización de batería para esta app para que siga "
                + "actualizándose con la pantalla apagada.");
        root.addView(note);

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

    private void save() {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        SharedPreferences.Editor e = p.edit();
        String rt = refreshToken.getText().toString().trim();
        if (!rt.equals(p.getString("refresh_token", ""))) {
            e.remove("access_token").remove("expires_at"); // credenciales nuevas: forzar renovación
        }
        int min = 10;
        try { min = Math.max(5, Integer.parseInt(interval.getText().toString().trim())); } catch (Exception ignored) {}
        e.putString("client_id", clientId.getText().toString().trim())
                .putString("client_secret", clientSecret.getText().toString().trim())
                .putString("refresh_token", rt)
                .putInt("interval_min", min)
                .putBoolean("as_conversation", asConversation.isChecked())
                .apply();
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
        if (need.isEmpty()) startTempService();
        else requestPermissions(need.toArray(new String[0]), 1);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startTempService();
        } else {
            Toast.makeText(this, "Hace falta el permiso de ubicación", Toast.LENGTH_LONG).show();
        }
    }

    private void startTempService() {
        getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit().putBoolean("enabled", true).commit();
        Intent i = new Intent(this, TempService.class);
        stopService(i); // reinicia para aplicar la configuración nueva
        startForegroundService(i);
        Toast.makeText(this, "Iniciado: mira la barra de notificaciones", Toast.LENGTH_SHORT).show();
    }
}
