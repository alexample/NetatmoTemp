package com.tempcercana.farmacias;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Registro sencillo de lo que hace la app (últimas 300 líneas), para verlo al final de Ajustes. */
final class AppLog {
    private AppLog() {}

    private static final int MAX = 300;
    private static final Object LOCK = new Object();

    static void add(Context c, String msg) {
        String line = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(new Date()) + "  "
                + (msg == null ? "" : msg.replace('\n', ' '));
        synchronized (LOCK) {
            try {
                List<String> lines = read(c);
                lines.add(line);
                while (lines.size() > MAX) lines.remove(0);
                try (FileOutputStream os = new FileOutputStream(file(c))) {
                    os.write(String.join("\n", lines).getBytes("UTF-8"));
                }
            } catch (Exception ignored) {}
        }
    }

    /** Lo más reciente arriba. */
    static String text(Context c) {
        synchronized (LOCK) {
            List<String> lines = read(c);
            if (lines.isEmpty()) return "(vacío)";
            StringBuilder b = new StringBuilder();
            for (int i = lines.size() - 1; i >= 0; i--) b.append(lines.get(i)).append('\n');
            return b.toString();
        }
    }

    static void clear(Context c) {
        synchronized (LOCK) { file(c).delete(); }
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), "log.txt");
    }

    private static List<String> read(Context c) {
        List<String> out = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return out;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            for (String s : new String(b, 0, off, "UTF-8").split("\n")) if (!s.isEmpty()) out.add(s);
        } catch (Exception ignored) {}
        return out;
    }
}
