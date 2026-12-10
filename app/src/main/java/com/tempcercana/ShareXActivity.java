package com.tempcercana;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Paso intermedio invisible al pulsar "Publicar en X": copia el texto al portapapeles (X ignora el
 * texto que le pasan otras apps junto con un GIF) y abre X con el GIF adjunto.
 */
public class ShareXActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        String text = p.getString("x_text", "");
        String u = p.getString("x_uri", "");
        if (!text.isEmpty()) {
            try {
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Texto para X", text));
                Toast.makeText(this, "Texto copiado: en X mantén pulsado el cuadro de texto y elige Pegar",
                        Toast.LENGTH_LONG).show();
            } catch (Exception ignored) {}
        }
        if (!u.isEmpty()) {
            Uri uri = Uri.parse(u);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("image/gif")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_TEXT, text)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri("GIF", uri));
            try {
                if (getPackageManager().getLaunchIntentForPackage("com.twitter.android") != null) {
                    startActivity(new Intent(send).setPackage("com.twitter.android"));
                } else {
                    startActivity(Intent.createChooser(send, "Publicar"));
                }
            } catch (Exception e) {
                startActivity(Intent.createChooser(send, "Publicar"));
            }
        }
        finish();
    }
}
