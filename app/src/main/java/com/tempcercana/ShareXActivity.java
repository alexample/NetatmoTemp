package com.tempcercana;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * Paso intermedio al pulsar el aviso de X. Android solo deja escribir en el portapapeles a la app
 * que está en primer plano y con el foco, así que se espera a tener el foco, se copia el texto y,
 * si se ha pulsado "Publicar en X", se abre X con el GIF adjunto.
 */
public class ShareXActivity extends Activity {

    static final String EXTRA_OPEN_X = "open_x";
    private boolean done = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Por si el foco no llega (algunos Samsung con la cortina de avisos abierta): seguir igualmente.
        new Handler(Looper.getMainLooper()).postDelayed(this::go, 900);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) go();
    }

    private void go() {
        if (done || isFinishing()) return;
        done = true;
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        String text = p.getString("x_text", "");
        boolean copied = copy(this, text);
        Toast.makeText(this, copied ? "Texto copiado: en X mantén pulsado el cuadro de texto y elige Pegar"
                : "No se pudo copiar el texto; está en Ajustes de la app", Toast.LENGTH_LONG).show();
        if (!getIntent().getBooleanExtra(EXTRA_OPEN_X, true)) {
            finish();
            return;
        }
        // Un instante para que el portapapeles quede guardado antes de cambiar a X.
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            String err = openX(p.getString("x_uri", ""), text);
            p.edit().putString("x_status", java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                    java.text.DateFormat.SHORT).format(new java.util.Date()) + " · "
                    + (err == null ? "X abierto" : "no se pudo abrir X: " + err)).apply();
            if (err != null) Toast.makeText(this, "No se pudo abrir X: " + err, Toast.LENGTH_LONG).show();
            finish();
        }, 400);
    }

    static boolean copy(Activity a, String text) {
        if (text == null || text.isEmpty()) return false;
        try {
            a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Texto para X", text));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Abre X con el GIF y el texto; devuelve null si ha ido bien o el motivo del fallo. */
    private String openX(String u, String text) {
        Intent send = new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, text);
        if (u == null || u.isEmpty()) {
            send.setType("text/plain"); // sin GIF: al menos el texto
        } else {
            Uri uri = Uri.parse(u);
            send.setType("image/gif")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri("GIF", uri));
        }
        send.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String err = null;
        try {
            startActivity(new Intent(send).setPackage("com.twitter.android"));
            return null;
        } catch (Exception e) {
            err = e.getClass().getSimpleName();
        }
        try {
            startActivity(Intent.createChooser(send, "Publicar").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return null;
        } catch (Exception e) {
            return err + " / " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }
}
