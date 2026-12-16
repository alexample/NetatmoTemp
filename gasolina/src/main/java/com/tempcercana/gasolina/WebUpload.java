package com.tempcercana.gasolina;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/**
 * Sube los precios a la web: escribe gasolina.json en la rama "datos" del repositorio de GitHub
 * (API de contenidos). El recolector de la web lo recoge en su siguiente actualización.
 * Hace falta un token de GitHub con permiso de escritura solo en ese repositorio.
 */
final class WebUpload {
    private WebUpload() {}

    static final String DEFAULT_REPO = "alexample/NetatmoTemp";
    static final String BRANCH = "datos";
    static final String PATH = "gasolina.json";

    static boolean enabled(SharedPreferences p) {
        return !p.getString("gh_token", "").trim().isEmpty();
    }

    static JSONObject build(List<Fuel.Row> g95, List<Fuel.Row> goa, int radius) throws Exception {
        JSONObject o = new JSONObject();
        o.put("t", System.currentTimeMillis());
        o.put("ok", true);
        o.put("origen", "app");
        o.put("radioM", radius);
        o.put("g95", rows(g95));
        o.put("goa", rows(goa));
        return o;
    }

    private static JSONArray rows(List<Fuel.Row> list) throws Exception {
        JSONArray a = new JSONArray();
        for (Fuel.Row r : list) {
            JSONObject s = new JSONObject();
            s.put("marca", r.st.brand);
            s.put("dir", r.st.address);
            s.put("muni", r.st.town);
            s.put("distM", Math.round(r.st.distM));
            s.put("lat", r.st.lat);
            s.put("lon", r.st.lon);
            s.put("precio", r.price);
            if (!Double.isNaN(r.prev)) s.put("anterior", r.prev); else s.put("anterior", JSONObject.NULL);
            s.put("desde", r.since);
            a.put(s);
        }
        return a;
    }

    /** Sube el JSON; devuelve un texto para el registro. */
    static String upload(Context c, JSONObject data) throws Exception {
        SharedPreferences p = Gen.prefs(c);
        String token = p.getString("gh_token", "").trim();
        String repo = p.getString("gh_repo", DEFAULT_REPO).trim();
        if (token.isEmpty()) return "sin token de GitHub";
        String api = "https://api.github.com/repos/" + repo + "/contents/" + PATH;

        // sha del fichero actual (si existe) para poder sustituirlo.
        String sha = null;
        Res g = call("GET", api + "?ref=" + BRANCH, token, null);
        if (g.code == 200) sha = new JSONObject(g.body).optString("sha", null);
        else if (g.code != 404) throw new Exception("GitHub " + g.code + ": " + brief(g.body));

        JSONObject put = new JSONObject();
        put.put("message", "Precios de gasolina desde la app");
        put.put("branch", BRANCH);
        put.put("content", Base64.encodeToString(data.toString().getBytes("UTF-8"), Base64.NO_WRAP));
        if (sha != null) put.put("sha", sha);
        Res r = call("PUT", api, token, put.toString());
        if (r.code == 404 && sha == null) {
            // La rama "datos" no existe todavía: se crea desde la principal.
            createBranch(repo, token);
            r = call("PUT", api, token, put.toString());
        }
        if (r.code != 200 && r.code != 201) throw new Exception("GitHub " + r.code + ": " + brief(r.body));
        return "precios subidos a la web";
    }

    private static void createBranch(String repo, String token) throws Exception {
        Res info = call("GET", "https://api.github.com/repos/" + repo, token, null);
        if (info.code != 200) throw new Exception("GitHub " + info.code + ": " + brief(info.body));
        String def = new JSONObject(info.body).optString("default_branch", "main");
        Res ref = call("GET", "https://api.github.com/repos/" + repo + "/git/ref/heads/" + def, token, null);
        if (ref.code != 200) throw new Exception("GitHub " + ref.code + ": " + brief(ref.body));
        String head = new JSONObject(ref.body).getJSONObject("object").getString("sha");
        JSONObject b = new JSONObject();
        b.put("ref", "refs/heads/" + BRANCH);
        b.put("sha", head);
        Res cr = call("POST", "https://api.github.com/repos/" + repo + "/git/refs", token, b.toString());
        if (cr.code != 201 && cr.code != 422) throw new Exception("GitHub " + cr.code + ": " + brief(cr.body));
    }

    private static String brief(String s) {
        try { return new JSONObject(s).optString("message", s); } catch (Exception e) {
            return s == null ? "" : s.substring(0, Math.min(120, s.length()));
        }
    }

    private static final class Res { int code; String body; }

    private static Res call(String method, String url, String token, String body) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setRequestMethod(method);
        con.setConnectTimeout(20000);
        con.setReadTimeout(30000);
        con.setRequestProperty("Authorization", "Bearer " + token);
        con.setRequestProperty("Accept", "application/vnd.github+json");
        con.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        con.setRequestProperty("User-Agent", "GasolinaCerca");
        if (body != null) {
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = con.getOutputStream()) { os.write(body.getBytes("UTF-8")); }
        }
        Res r = new Res();
        r.code = con.getResponseCode();
        InputStream in = r.code >= 400 ? con.getErrorStream() : con.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) try (InputStream is = in) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        }
        r.body = bo.toString("UTF-8");
        con.disconnect();
        return r;
    }
}
