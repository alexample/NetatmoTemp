package com.tempcercana.farmacias;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Copia de seguridad de la app (ajustes, claves incluidas, e históricos) en Descargas/NetatmoTemp/copia_FarmaciasGuardia.zip,
 * para recuperarla tras reinstalar. Se guarda sola cada pocas horas y al aplicar la configuración.
 */
final class Backup {
    private Backup() {}

    static final String FILE = "copia_FarmaciasGuardia.zip";
    private static final String META = "backup_meta";
    private static final int REQ = 7301;
    private static final long EVERY = 12 * 3600_000L; // dos veces al día
    private static final long MAX_FILE = 25L * 1024 * 1024;

    /** Guarda la copia si la última tiene más de 12 h (dos veces al día), siempre sobre el mismo fichero. */
    static void maybeExport(Context c) {
        SharedPreferences m = c.getSharedPreferences(META, Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - m.getLong("last_export", 0) < EVERY) return;
        try { export(c); } catch (Exception e) { AppLog.add(c, "Copia de seguridad: " + e.getMessage()); }
    }

    static synchronized String export(Context c) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int nPrefs = 0, nFiles = 0;
        try (ZipOutputStream z = new ZipOutputStream(bos)) {
            File prefsDir = new File(c.getApplicationInfo().dataDir, "shared_prefs");
            File[] pf = prefsDir.listFiles();
            if (pf != null) for (File f : pf) {
                String name = f.getName();
                if (!name.endsWith(".xml")) continue;
                name = name.substring(0, name.length() - 4);
                if (name.equals(META)) continue;
                JSONObject o = new JSONObject();
                for (Map.Entry<String, ?> e : c.getSharedPreferences(name, Context.MODE_PRIVATE).getAll().entrySet()) {
                    Object v = e.getValue();
                    JSONObject t = new JSONObject();
                    if (v instanceof String) t.put("t", "s").put("v", v);
                    else if (v instanceof Integer) t.put("t", "i").put("v", v);
                    else if (v instanceof Long) t.put("t", "l").put("v", v);
                    else if (v instanceof Float) t.put("t", "f").put("v", ((Float) v).doubleValue());
                    else if (v instanceof Boolean) t.put("t", "b").put("v", v);
                    else if (v instanceof Set) t.put("t", "set").put("v", new JSONArray((Set<?>) v));
                    else continue;
                    o.put(e.getKey(), t);
                }
                z.putNextEntry(new ZipEntry("prefs/" + name + ".json"));
                z.write(o.toString().getBytes("UTF-8"));
                z.closeEntry();
                nPrefs++;
            }
            nFiles = addDir(z, c.getFilesDir(), "files/");
        }
        saveSame(c, bos.toByteArray());
        c.getSharedPreferences(META, Context.MODE_PRIVATE).edit().putLong("last_export", System.currentTimeMillis()).apply();
        String msg = "Copia de seguridad guardada en Descargas/NetatmoTemp/" + FILE + " (" + nPrefs + " ajustes, " + nFiles + " ficheros, "
                + (bos.size() / 1024) + " KB)";
        AppLog.add(c, msg);
        return msg;
    }

    /** Escribe la copia siempre sobre el mismo fichero de Descargas/NetatmoTemp (sin crear "(1)", "(2)"…). */
    private static void saveSame(Context c, byte[] data) throws Exception {
        boolean direct = android.os.Build.VERSION.SDK_INT < 29
                || (android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager());
        if (direct) {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NetatmoTemp");
            dir.mkdirs();
            File f = new File(dir, FILE);
            try (FileOutputStream os = new FileOutputStream(f, false)) { os.write(data); }
            android.media.MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath()}, null, null);
            return;
        }
        android.content.ContentResolver cr = c.getContentResolver();
        Uri coll = android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String base = FILE.substring(0, FILE.lastIndexOf('.'));
        java.util.List<Uri> mine = new java.util.ArrayList<>();
        Uri exact = null;
        try (android.database.Cursor cur = cr.query(coll, new String[]{android.provider.MediaStore.MediaColumns._ID, android.provider.MediaStore.MediaColumns.DISPLAY_NAME},
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + android.provider.MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                new String[]{Environment.DIRECTORY_DOWNLOADS + "/NetatmoTemp/", base + "%"}, null)) {
            while (cur != null && cur.moveToNext()) {
                Uri u = android.content.ContentUris.withAppendedId(coll, cur.getLong(0));
                if (FILE.equals(cur.getString(1))) exact = u; else mine.add(u);
            }
        }
        if (exact != null) mine.add(0, exact);
        // Se sobrescribe el primero que se deje (los creados por esta instalación); el resto de copias sobra.
        Uri target = null;
        for (Uri u : mine) {
            try (java.io.OutputStream os = cr.openOutputStream(u, "wt")) {
                if (os == null) continue;
                os.write(data);
                target = u;
                break;
            } catch (Exception ignored) {}
        }
        if (target == null) {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, FILE);
            v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/zip");
            v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NetatmoTemp/");
            target = cr.insert(coll, v);
            if (target == null) throw new Exception("no se pudo crear " + FILE);
            try (java.io.OutputStream os = cr.openOutputStream(target, "wt")) { os.write(data); }
        }
        for (Uri u : mine) {
            if (u.equals(target)) continue;
            try { cr.delete(u, null, null); } catch (Exception ignored) {} // duplicados "(1)" propios
        }
    }

    private static int addDir(ZipOutputStream z, File dir, String prefix) throws Exception {
        int n = 0;
        File[] fs = dir.listFiles();
        if (fs == null) return 0;
        byte[] buf = new byte[32768];
        for (File f : fs) {
            if (f.isDirectory()) { n += addDir(z, f, prefix + f.getName() + "/"); continue; }
            String nm = f.getName().toLowerCase(java.util.Locale.ROOT);
            // Fuera: cachés grandes que se vuelven a descargar (horario GTFS, GIF, mapas).
            if (f.length() > MAX_FILE || nm.endsWith(".zip") || nm.endsWith(".gif") || nm.endsWith(".png") || nm.endsWith(".tmp")) continue;
            z.putNextEntry(new ZipEntry(prefix + f.getName()));
            try (FileInputStream in = new FileInputStream(f)) {
                int r;
                while ((r = in.read(buf)) > 0) z.write(buf, 0, r);
            }
            z.closeEntry();
            n++;
        }
        return n;
    }

    /** Restaura desde un zip: ajustes (se sobrescriben) y ficheros. */
    static synchronized String restore(Context c, InputStream in) throws Exception {
        int nPrefs = 0, nFiles = 0;
        File base = c.getFilesDir().getCanonicalFile();
        try (ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e;
            byte[] buf = new byte[32768];
            while ((e = z.getNextEntry()) != null) {
                String n = e.getName();
                if (e.isDirectory()) continue;
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                int r;
                while ((r = z.read(buf)) > 0) b.write(buf, 0, r);
                if (n.startsWith("prefs/") && n.endsWith(".json")) {
                    String name = n.substring(6, n.length() - 5);
                    if (name.contains("/") || name.equals(META)) continue;
                    JSONObject o = new JSONObject(b.toString("UTF-8"));
                    SharedPreferences.Editor ed = c.getSharedPreferences(name, Context.MODE_PRIVATE).edit();
                    for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                        String k = it.next();
                        JSONObject t = o.getJSONObject(k);
                        switch (t.getString("t")) {
                            case "s": ed.putString(k, t.getString("v")); break;
                            case "i": ed.putInt(k, t.getInt("v")); break;
                            case "l": ed.putLong(k, t.getLong("v")); break;
                            case "f": ed.putFloat(k, (float) t.getDouble("v")); break;
                            case "b": ed.putBoolean(k, t.getBoolean("v")); break;
                            case "set": {
                                Set<String> set = new HashSet<>();
                                JSONArray a = t.getJSONArray("v");
                                for (int i = 0; i < a.length(); i++) set.add(a.getString(i));
                                ed.putStringSet(k, set);
                                break;
                            }
                        }
                    }
                    ed.commit();
                    nPrefs++;
                } else if (n.startsWith("files/")) {
                    File out = new File(base, n.substring(6)).getCanonicalFile();
                    if (!out.getPath().startsWith(base.getPath() + File.separator)) continue; // nada fuera de la carpeta de la app
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (FileOutputStream os = new FileOutputStream(out)) { b.writeTo(os); }
                    nFiles++;
                }
            }
        }
        c.getSharedPreferences(META, Context.MODE_PRIVATE).edit().putBoolean("seen", true).apply();
        String msg = "Copia restaurada: " + nPrefs + " ajustes y " + nFiles + " ficheros";
        AppLog.add(c, msg);
        return msg;
    }

    /** Fichero de la copia en Descargas (se puede leer sin elegirlo en Android 9 o anterior, o con acceso a todos los archivos). */
    private static File publicFile() {
        return new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NetatmoTemp"), FILE);
    }

    /**
     * Botones "Guardar copia" y "Restaurar copia" y, en la primera apertura tras instalar, la recuperación:
     * automática si se puede leer el fichero; si no, se ofrece elegirlo.
     */
    static void attach(Activity a, LinearLayout root, Runnable afterRestore) {
        Button save = new Button(a);
        save.setText("Guardar copia de seguridad ahora");
        save.setOnClickListener(v -> new Thread(() -> {
            String m;
            try { m = export(a); } catch (Exception e) { m = "No se pudo guardar la copia: " + e.getMessage(); }
            final String msg = m;
            a.runOnUiThread(() -> Toast.makeText(a, msg, Toast.LENGTH_LONG).show());
        }).start());
        root.addView(save);
        Button load = new Button(a);
        load.setText("Restaurar copia de seguridad…");
        load.setOnClickListener(v -> pick(a));
        root.addView(load);

        SharedPreferences m = a.getSharedPreferences(META, Context.MODE_PRIVATE);
        if (m.getBoolean("seen", false)) return;
        m.edit().putBoolean("seen", true).apply();
        // Solo tras una instalación nueva (no al actualizar encima, que conserva los datos).
        try {
            android.content.pm.PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            if (pi.lastUpdateTime - pi.firstInstallTime > 60_000L) return;
        } catch (Exception ignored) {}
        File f = publicFile();
        if (f.canRead()) {
            try (InputStream in = new FileInputStream(f)) {
                String msg = restore(a, in);
                Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
                if (afterRestore != null) afterRestore.run();
                return;
            } catch (Exception ignored) {}
        }
        new AlertDialog.Builder(a)
                .setTitle("¿Recuperar copia de seguridad?")
                .setMessage("Si tenías esta app instalada antes, elige el fichero " + FILE + " de Descargas/NetatmoTemp para recuperar ajustes, claves e históricos.")
                .setPositiveButton("Elegir fichero", (d, w) -> pick(a))
                .setNegativeButton("Empezar de cero", null)
                .show();
    }

    private static void pick(Activity a) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try { a.startActivityForResult(i, REQ); }
        catch (Exception e) { Toast.makeText(a, "No hay selector de ficheros", Toast.LENGTH_LONG).show(); }
    }

    /** Llamar desde onActivityResult de la actividad. Devuelve true si era el resultado del selector. */
    static boolean onResult(Activity a, int req, int res, Intent data, Runnable afterRestore) {
        if (req != REQ) return false;
        if (res != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        Uri u = data.getData();
        try (InputStream in = a.getContentResolver().openInputStream(u)) {
            String msg = restore(a, in);
            Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
            if (afterRestore != null) afterRestore.run();
        } catch (Exception e) {
            Toast.makeText(a, "No se pudo restaurar: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        return true;
    }
}
