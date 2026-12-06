package com.tempcercana;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.CancellationSignal;
import android.os.Looper;
import android.widget.RemoteViews;
import android.os.PowerManager;
import android.os.SystemClock;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Servicio en primer plano que mantiene la temperatura en la barra de notificaciones. */
public class TempService extends Service {

    static final String CHANNEL = "temp_top";
    static final int NOTIF_ID = 1;
    static final String ACTION_REFRESH = "com.tempcercana.REFRESH";

    private Handler main;
    private HandlerThread workerThread;
    private Handler worker;
    private LocationManager lm;
    private volatile Location lastLocation;
    static final String ACTION_REPOST = "com.tempcercana.REPOST";

    private String lastTempText = "--";
    private volatile String lastIcon = "--";
    private volatile String lastTitle = "Buscando estación…";
    private volatile String lastText = null;
    private volatile String lastBig = null;
    private volatile String myLocInfo = null;
    private volatile double lastTempValue = Double.NaN;
    private volatile double stLat = Double.NaN, stLon = Double.NaN;
    private boolean running = false;

    // --- Modo movimiento: al desplazarse (p. ej. en coche) se consulta sin esperar al intervalo ---
    private static final float MOVE_TRIGGER_M = 400f;      // distancia recorrida para volver a consultar
    private static final long MOVE_MIN_GAP_MS = 60_000L;   // como mucho una consulta por minuto
    private volatile Location lastQueryLoc = null;
    private volatile long lastUpdateMs = 0;

    private boolean moveMode() {
        return getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("move_mode", true);
    }

    private final LocationListener listener = loc -> {
        lastLocation = loc;
        if (!moveMode() || lastQueryLoc == null) return;
        if (loc.distanceTo(lastQueryLoc) >= MOVE_TRIGGER_M
                && System.currentTimeMillis() - lastUpdateMs >= MOVE_MIN_GAP_MS) {
            lastUpdateMs = System.currentTimeMillis();
            worker.post(this::update);
        }
    };

    // --- Programación con AlarmManager: sigue funcionando con el móvil en reposo (Doze) ---
    // Tras un error se reintenta a los 30 s, 1 min, 2 min, 4 min… hasta el intervalo normal.
    static final String ACTION_TICK = "com.tempcercana.TICK";
    private static final long RETRY_FIRST_MS = 30_000L;
    private long retryDelay = RETRY_FIRST_MS;
    private volatile String goodTitle = null, goodText = null;

    private PendingIntent tickIntent() {
        return PendingIntent.getService(this, 6, new Intent(this, TempService.class).setAction(ACTION_TICK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void scheduleNext(long delayMs) {
        AlarmManager am = getSystemService(AlarmManager.class);
        am.cancel(tickIntent());
        long at = SystemClock.elapsedRealtime() + delayMs;
        // Alarma exacta: el aviso normal puede llegar hasta un 75 % tarde (10 min -> ~17 min).
        boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, tickIntent());
            else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, tickIntent());
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, tickIntent());
        }
    }

    private long nextRetry() {
        long d = retryDelay;
        retryDelay = Math.min(retryDelay * 2, intervalMs());
        return d;
    }

    /** Errores de credenciales: reintentar enseguida no sirve, hay que corregirlas. */
    private static boolean isAuthError(Exception e) {
        String m = String.valueOf(e.getMessage());
        return m.contains("invalid_grant") || m.contains("invalid_client") || m.contains("Faltan credenciales");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        workerThread = new HandlerThread("netatmo");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);

        // Importancia normal (sin sonido ni vibración): Android la ordena por delante de las de importancia baja.
        NotificationManager nm = getSystemService(NotificationManager.class);
        try { nm.deleteNotificationChannel("temp"); } catch (Exception ignored) {} // canal antiguo
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Temperatura", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.enableLights(false);
        nm.createNotificationChannel(ch);
        // Canal aparte para el parte periódico: notificación normal (suena según tus ajustes del sistema).
        nm.createNotificationChannel(new NotificationChannel(REPORT_CHANNEL, "Parte meteorológico",
                NotificationManager.IMPORTANCE_DEFAULT));
        publishShortcut("--");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (!getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("enabled", false)) {
            stopSelf(); // el usuario lo detuvo: no revivir
            return START_NOT_STICKY;
        }
        // En las actualizaciones automáticas no se vuelve a pasar a primer plano: desde segundo plano
        // Android podría no permitir el tipo "ubicación" y la app se quedaría sin acceso a ella.
        boolean autoTick = running && ACTION_TICK.equals(action);
        if (!autoTick && !goForeground()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (running && ACTION_REPOST.equals(action)) {
            return START_STICKY; // notificación descartada: goForeground() ya la ha vuelto a poner
        }
        if (running && ACTION_REFRESH.equals(action)) startLocationUpdates();
        if (running && (ACTION_REFRESH.equals(action) || ACTION_TICK.equals(action))) {
            worker.post(this::update);
            return START_STICKY;
        }
        running = true;

        startLocationUpdates();
        worker.post(this::update); // la propia actualización programa la siguiente
        return START_STICKY;
    }

    /**
     * Pasa a primer plano. Intenta el tipo "location"; si Android no lo permite
     * (p. ej. al arrancar tras reiniciar el móvil), usa "specialUse" y la última ubicación guardada.
     */
    private boolean goForeground() {
        Notification n = build(lastIcon, lastTitle, lastText);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_ID, n);
            }
            return true;
        } catch (Exception e) {
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                } else {
                    startForeground(NOTIF_ID, n);
                }
                return true;
            } catch (Exception e2) {
                return false;
            }
        }
    }

    private long intervalMs() {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        int min = Math.max(5, p.getInt("interval_min", 10)); // la API pública se actualiza cada ~10 min
        return min * 60_000L;
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressWarnings("MissingPermission")
    private void startLocationUpdates() {
        if (!hasLocationPermission()) return;
        lm.removeUpdates(listener);
        String[] providers = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? new String[]{LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}
                : new String[]{LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
        boolean any = false;
        for (String prov : providers) {
            try {
                if (lm.getAllProviders().contains(prov)) {
                    // En modo movimiento, posiciones cada 20 s / 100 m (Android las agrupa si estás quieto).
                    if (moveMode()) lm.requestLocationUpdates(prov, 20_000L, 100f, listener, Looper.getMainLooper());
                    else lm.requestLocationUpdates(prov, 2 * 60_000L, 50f, listener, Looper.getMainLooper());
                    if (!LocationManager.PASSIVE_PROVIDER.equals(prov)) any = true;
                }
            } catch (Exception ignored) {}
        }
        // Sin proveedor de red (p. ej. móviles sin servicios de Google): usar GPS con poca frecuencia.
        if (!any) {
            try {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 15 * 60_000L, 500f, listener, Looper.getMainLooper());
                }
            } catch (Exception ignored) {}
        }
    }

    /**
     * Pide una posición nueva en el momento (hasta 20 s). Sin esto, Android puede pasar mucho rato
     * sin dar posiciones a una app en segundo plano y se seguiría usando una antigua.
     */
    @SuppressWarnings("MissingPermission")
    private Location freshLocation() {
        if (!hasLocationPermission() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        List<String> all = lm.getAllProviders();
        String prov = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && all.contains(LocationManager.FUSED_PROVIDER)) {
            prov = LocationManager.FUSED_PROVIDER;
        } else if (all.contains(LocationManager.NETWORK_PROVIDER) && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            prov = LocationManager.NETWORK_PROVIDER;
        } else if (all.contains(LocationManager.GPS_PROVIDER) && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            prov = LocationManager.GPS_PROVIDER;
        }
        if (prov == null) return null;
        final Location[] out = new Location[1];
        final CountDownLatch latch = new CountDownLatch(1);
        CancellationSignal cancel = new CancellationSignal();
        try {
            lm.getCurrentLocation(prov, cancel, getMainExecutor(), loc -> {
                out[0] = loc;
                latch.countDown();
            });
            if (!latch.await(20, TimeUnit.SECONDS)) cancel.cancel();
        } catch (Exception e) {
            cancel.cancel();
        }
        return out[0];
    }

    @SuppressWarnings("MissingPermission")
    private Location bestLocation() {
        // Si ya hay una posición de hace menos de 1 min (p. ej. en marcha), no hace falta pedir otra.
        Location recent = lastLocation;
        boolean isRecent = recent != null && System.currentTimeMillis() - recent.getTime() < 60_000L;
        Location fresh = isRecent ? null : freshLocation();
        if (fresh != null) lastLocation = fresh;
        Location best = lastLocation;
        if (hasLocationPermission()) for (String prov : lm.getAllProviders()) {
            try {
                Location l = lm.getLastKnownLocation(prov);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (Exception ignored) {}
        }
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (best != null) {
            // Guardar para usarla tras un reinicio, cuando Android aún no da acceso a la ubicación.
            p.edit().putString("last_lat", String.valueOf(best.getLatitude()))
                    .putString("last_lon", String.valueOf(best.getLongitude())).apply();
        } else if (p.contains("last_lat")) {
            try {
                best = new Location("saved");
                best.setLatitude(Double.parseDouble(p.getString("last_lat", "0")));
                best.setLongitude(Double.parseDouble(p.getString("last_lon", "0")));
            } catch (Exception e) { best = null; }
        }
        return best;
    }

    /** Actualiza y programa la siguiente ejecución, con el móvil despierto mientras dura. */
    private void update() {
        PowerManager.WakeLock wl = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netatmotemp:update");
        wl.acquire(90_000L);
        long next = intervalMs();
        try {
            next = doUpdate();
        } catch (Throwable ignored) {
        } finally {
            scheduleNext(next);
            if (wl.isHeld()) wl.release();
        }
    }

    /** Devuelve cuánto esperar hasta la próxima actualización. */
    private long doUpdate() {
        try {
            lastUpdateMs = System.currentTimeMillis();
            Location loc = bestLocation();
            if (loc != null) lastQueryLoc = loc;
            if (loc != null) {
                myLocInfo = "Tu posición: " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(
                        loc.getTime() > 0 ? loc.getTime() : System.currentTimeMillis()))
                        + ("saved".equals(loc.getProvider()) ? " (guardada; abre la app para actualizarla)" : "");
            }
            if (loc == null) {
                show(lastTempText, "Esperando ubicación…", null);
                return nextRetry();
            }
            NetatmoClient.Station s = NetatmoClient.nearest(this, loc.getLatitude(), loc.getLongitude());
            if (s == null) {
                show("--", "No hay estaciones Netatmo cerca", null);
                return intervalMs();
            }
            lastTempValue = s.temp;
            lcdHumidity = s.humidity;
            lcdDistance = s.distanceM;
            lastTempText = String.format(Locale.getDefault(), "%.1f°", s.temp);
            String title = String.format(Locale.getDefault(), "%.1f °C", s.temp)
                    + (Double.isNaN(s.humidity) ? "" : String.format(Locale.getDefault(), " · %.0f%% humedad", s.humidity));
            String street = streetOf(s);
            if (!street.isEmpty()) s.street = street;
            String place = !s.street.isEmpty() ? s.street : s.city;
            lcdStreet = place;
            StringBuilder addr = new StringBuilder(s.street);
            if (!s.city.isEmpty()) addr.append(addr.length() > 0 ? ", " : "").append(s.city);
            if (!s.country.isEmpty()) addr.append(" (").append(s.country).append(")");
            String dist = s.distanceM < 1000
                    ? String.format(Locale.getDefault(), "%.0f m", s.distanceM)
                    : String.format(Locale.getDefault(), "%.1f km", s.distanceM / 1000f);
            String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(s.timestamp * 1000));
            String text = (place.isEmpty() ? "Estación" : place) + " · a " + dist + " · " + time;
            StringBuilder big = new StringBuilder();
            big.append("Ubicación: ").append(addr.length() > 0 ? addr : "desconocida").append('\n');
            big.append("Distancia: ").append(dist);
            if (s.altitude != Integer.MIN_VALUE) big.append(" · Altitud: ").append(s.altitude).append(" m");
            String checked = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
            big.append('\n').append("Dato de la estación: ").append(time).append(" · Comprobado: ").append(checked);
            if (myLocInfo != null) big.append('\n').append(myLocInfo);
            long ageMin = (System.currentTimeMillis() / 1000 - s.timestamp) / 60;
            if (ageMin >= 30) big.append(" (la estación lleva ").append(ageMin).append(" min sin enviar datos)");
            big.append('\n').append(String.format(Locale.US, "Coordenadas: %.4f, %.4f", s.lat, s.lon));
            if (!s.id.isEmpty()) big.append('\n').append("ID estación: ").append(s.id);
            if (!s.discarded.isEmpty()) {
                big.append('\n').append("Descartada").append(s.discarded.size() > 1 ? "s" : "")
                        .append(" por dato anómalo: ");
                big.append(String.join("; ", s.discarded));
            }
            stLat = s.lat;
            stLon = s.lon;
            lastBig = big.toString();
            publishShortcut(lastTempText);
            show(lastTempText, title, text);
            goodTitle = title;
            goodText = text;
            broadcast(s, place, dist, time);
            retryDelay = RETRY_FIRST_MS;
            maybeReport(s, addr.toString(), dist, time, loc.getLatitude(), loc.getLongitude());
            return intervalMs();
        } catch (Exception e) {
            if (isAuthError(e)) {
                lastBig = null;
                show(lastTempText, "Error de credenciales", e.getMessage() + " · genera un refresh token nuevo");
                return intervalMs(); // reintentar enseguida no sirve
            }
            if (goodTitle != null) {
                // Mantener el último dato bueno mientras se reintenta.
                show(lastTempText, goodTitle, goodText + " · reintentando…");
            } else {
                lastBig = null;
                show(lastTempText, "Error al actualizar · reintentando…", e.getMessage());
            }
            return nextRetry();
        }
    }

    private void show(String iconText, String title, String text) {
        lastIcon = iconText;
        lastTitle = title;
        lastText = text;
        Notification n = build(iconText, title, text);
        main.post(() -> getSystemService(NotificationManager.class).notify(NOTIF_ID, n));
    }

    private Notification build(String iconText, String title, String text) {
        PendingIntent settings = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = settings;
        PendingIntent map = null;
        if (!Double.isNaN(stLat)) {
            String lat = String.format(Locale.US, "%.5f", stLat);
            String lon = String.format(Locale.US, "%.5f", stLon);
            // Mapa meteorológico de Netatmo centrado en la estación.
            Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://weathermap.netatmo.com/?zoom=15&lat=" + lat + "&lng=" + lon));
            open = PendingIntent.getActivity(this, 3, web,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            // Ubicación exacta de la estación en la app de mapas.
            Intent geo = new Intent(Intent.ACTION_VIEW, Uri.parse(
                    "geo:" + lat + "," + lon + "?q=" + lat + "," + lon + "(Estación Netatmo)"));
            map = PendingIntent.getActivity(this, 4, geo,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        }
        PendingIntent refresh = PendingIntent.getService(this, 1,
                new Intent(this, TempService.class).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent repost = PendingIntent.getService(this, 2,
                new Intent(this, TempService.class).setAction(ACTION_REPOST),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(Icon.createWithBitmap(textIcon(iconText)))
                .setContentTitle(title)
                .setOngoing(true)
                // Notificación coloreada de servicio en primer plano: Android la coloca la primera de la lista.
                .setColorized(true)
                .setColor(tempColor(lastTempValue))
                .setCategory(Notification.CATEGORY_STATUS)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .setDeleteIntent(repost) // si se descarta, se vuelve a mostrar
                .addAction(new Notification.Action.Builder((Icon) null, "Actualizar", refresh).build());
        if (map != null) b.addAction(new Notification.Action.Builder((Icon) null, "Mapa", map).build());
        b.addAction(new Notification.Action.Builder((Icon) null, "Ajustes", settings).build());
        if (text != null) b.setContentText(text);
        boolean details = lastBig != null && text != null && text.equals(lastText);
        if (retroLcd() && details && !Double.isNaN(lastTempValue)) {
            // Pantalla LCD retro al desplegar: dos líneas (calle y temperatura) + barras y batería.
            RemoteViews rv = new RemoteViews(getPackageName(), R.layout.lcd);
            SharedPreferences pr = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
            boolean env = pr.getInt("report_min", 60) > 0
                    && System.currentTimeMillis() - pr.getLong("last_report", 0) < 30 * 60_000L;
            rv.setImageViewBitmap(R.id.lcd, lcdBitmap(lcdStreet, lastTempValue, lcdHumidity, lcdDistance, env));
            b.setStyle(new Notification.DecoratedCustomViewStyle());
            b.setCustomBigContentView(rv);
        } else if (asConversation()) {
            // Disfrazada de conversación: Android pone las conversaciones por encima del resto.
            Person temp = tempPerson(iconText);
            String msg = title + "\n" + (details ? lastBig : (text != null ? text : ""));
            Notification.MessagingStyle ms = new Notification.MessagingStyle(
                    new Person.Builder().setName("Yo").setKey("me").build());
            ms.addMessage(new Notification.MessagingStyle.Message(msg.trim(), System.currentTimeMillis(), temp));
            b.setStyle(ms)
                    .setShortcutId(SHORTCUT_ID)
                    .setCategory(Notification.CATEGORY_MESSAGE);
        } else if (details) {
            // Al desplegar la notificación: todos los datos de la estación.
            b.setStyle(new Notification.BigTextStyle().bigText(lastBig));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    /** Dibuja la temperatura como icono para que se vea directamente en la barra de estado. */
    private String cachedStreetKey = null, cachedStreet = "";

    /**
     * Calle de la estación. Netatmo casi nunca la publica, así que se obtiene de sus coordenadas
     * con el geocodificador de Android (se guarda para no repetir la consulta).
     */
    @SuppressWarnings("deprecation")
    private String streetOf(NetatmoClient.Station s) {
        String key = String.format(Locale.US, "%.5f,%.5f", s.lat, s.lon);
        if (key.equals(cachedStreetKey)) return cachedStreet;
        String street = nearestStreet(s.lat, s.lon, s);
        if (street.isEmpty()) street = stripNumber(s.street); // lo que dé Netatmo, si da algo
        cachedStreetKey = key;
        cachedStreet = street;
        return street;
    }

    /**
     * Nombre de la calle más próxima a un punto, sin número de portal (por privacidad del dueño).
     * Pide varias direcciones y se queda con la que está realmente más cerca, porque la primera
     * que devuelve el geocodificador a veces está a cientos de metros. Si ninguna está a menos
     * de 150 m, devuelve el barrio.
     */
    @SuppressWarnings("deprecation")
    private String nearestStreet(double lat, double lon, NetatmoClient.Station fillCity) {
        try {
            if (!Geocoder.isPresent()) return "";
            List<Address> list = new Geocoder(this, Locale.getDefault()).getFromLocation(lat, lon, 8);
            if (list == null || list.isEmpty()) return "";
            String best = null, area = null;
            float bestD = Float.MAX_VALUE;
            float[] d = new float[1];
            for (Address a : list) {
                if (fillCity != null && fillCity.city.isEmpty() && a.getLocality() != null) fillCity.city = a.getLocality();
                if (area == null && a.getSubLocality() != null) area = a.getSubLocality();
                if (a.getThoroughfare() == null) continue;
                float dist = 0;
                if (a.hasLatitude() && a.hasLongitude()) {
                    Location.distanceBetween(lat, lon, a.getLatitude(), a.getLongitude(), d);
                    dist = d[0];
                }
                if (dist < bestD) { bestD = dist; best = a.getThoroughfare(); }
            }
            if (best != null && bestD <= 150) return best;
            if (area != null) return "zona de " + area;
            return best != null ? "cerca de " + best : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String stripNumber(String street) {
        return street == null ? "" : street.replaceAll("[,\\s]*\\d+.*$", "").trim();
    }

    /** Acción del aviso que reciben MacroDroid, Tasker, etc. en cada actualización correcta. */
    static final String ACTION_DATA = "com.tempcercana.TEMP";

    /**
     * Envía los datos como "intent" a cualquier app de automatización que lo escuche.
     * Todos los extras van como texto para que MacroDroid los guarde directamente en variables.
     */
    private void broadcast(NetatmoClient.Station s, String place, String dist, String time) {
        Locale l = Locale.getDefault();
        Intent i = new Intent(ACTION_DATA);
        i.putExtra("temp", String.format(l, "%.1f", s.temp));
        i.putExtra("humedad", Double.isNaN(s.humidity) ? "" : String.format(l, "%.0f", s.humidity));
        i.putExtra("presion", Double.isNaN(s.pressure) ? "" : String.format(l, "%.1f", s.pressure));
        i.putExtra("lluvia_1h", Double.isNaN(s.rain60) ? "" : String.format(l, "%.1f", s.rain60));
        i.putExtra("lluvia_24h", Double.isNaN(s.rain24) ? "" : String.format(l, "%.1f", s.rain24));
        i.putExtra("viento", Double.isNaN(s.windStrength) ? "" : String.format(l, "%.0f", s.windStrength));
        i.putExtra("rafagas", Double.isNaN(s.gustStrength) ? "" : String.format(l, "%.0f", s.gustStrength));
        i.putExtra("calle", place);
        i.putExtra("ciudad", s.city);
        i.putExtra("distancia", dist);
        i.putExtra("hora", time);
        i.putExtra("estacion", s.id);
        i.putExtra("lat", String.format(Locale.US, "%.5f", s.lat));
        i.putExtra("lon", String.format(Locale.US, "%.5f", s.lon));
        i.putExtra("texto", String.format(l, "%.1f °C", s.temp)
                + (Double.isNaN(s.humidity) ? "" : String.format(l, " · %.0f %%", s.humidity))
                + (place.isEmpty() ? "" : " · " + place));
        try { sendBroadcast(i); } catch (Exception ignored) {}
    }

    static final String REPORT_CHANNEL = "report";
    static final int REPORT_ID = 2;

    /** Envía el parte con todos los datos si toca según el intervalo configurado. */
    private void maybeReport(NetatmoClient.Station s, String addr, String dist, String time,
                             double myLat, double myLon) {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        int every = p.getInt("report_min", 60);
        if (every <= 0) return;
        long now = System.currentTimeMillis();
        // Margen de 1 min para que no se salte un parte por pocos segundos de diferencia.
        if (now - p.getLong("last_report", 0) < every * 60_000L - 60_000L) return;
        p.edit().putLong("last_report", now).apply();

        // Si la estación no mide lluvia o viento, se toman de la estación más cercana que sí lo haga.
        String rainFrom = null, windFrom = null;
        if (Double.isNaN(s.rain60) && Double.isNaN(s.rain24) && Double.isNaN(s.rainLive)) {
            try {
                NetatmoClient.Station r = NetatmoClient.nearestWith(this, myLat, myLon, "rain");
                if (r != null) {
                    s.rain60 = r.rain60; s.rain24 = r.rain24; s.rainLive = r.rainLive;
                    rainFrom = otherStation(r);
                }
            } catch (Exception ignored) {}
        }
        if (Double.isNaN(s.windStrength)) {
            try {
                NetatmoClient.Station w = NetatmoClient.nearestWith(this, myLat, myLon, "wind");
                if (w != null) {
                    s.windStrength = w.windStrength; s.windAngle = w.windAngle;
                    s.gustStrength = w.gustStrength; s.gustAngle = w.gustAngle;
                    windFrom = otherStation(w);
                }
            } catch (Exception ignored) {}
        }

        Locale l = Locale.getDefault();
        StringBuilder b = new StringBuilder();
        b.append(String.format(l, "🌡 Temperatura: %.1f °C", s.temp));
        if (!Double.isNaN(s.humidity)) b.append(String.format(l, "\n💧 Humedad: %.0f %%", s.humidity));
        if (!Double.isNaN(s.pressure)) b.append(String.format(l, "\n⏲ Presión: %.1f hPa", s.pressure));
        if (!Double.isNaN(s.rain60) || !Double.isNaN(s.rain24) || !Double.isNaN(s.rainLive)) {
            b.append("\n🌧 Lluvia:");
            if (!Double.isNaN(s.rainLive)) b.append(String.format(l, " ahora %.1f mm", s.rainLive));
            if (!Double.isNaN(s.rain60)) b.append(String.format(l, " · 1 h %.1f mm", s.rain60));
            if (!Double.isNaN(s.rain24)) b.append(String.format(l, " · 24 h %.1f mm", s.rain24));
            if (rainFrom != null) b.append("\n    (").append(rainFrom).append(")");
        }
        if (!Double.isNaN(s.windStrength)) {
            b.append(String.format(l, "\n💨 Viento: %.0f km/h", s.windStrength));
            if (!Double.isNaN(s.windAngle)) b.append(" ").append(compass(s.windAngle));
            if (!Double.isNaN(s.gustStrength)) {
                b.append(String.format(l, " · ráfagas %.0f km/h", s.gustStrength));
                if (!Double.isNaN(s.gustAngle)) b.append(" ").append(compass(s.gustAngle));
            }
            if (windFrom != null) b.append("\n    (").append(windFrom).append(")");
        }
        b.append("\n📍 ").append(addr.isEmpty() ? "Estación" : addr).append(" · a ").append(dist);
        if (s.altitude != Integer.MIN_VALUE) b.append(" · ").append(s.altitude).append(" m alt.");
        b.append("\n🕒 Dato de las ").append(time);

        String summary = String.format(l, "%.1f °C", s.temp)
                + (Double.isNaN(s.humidity) ? "" : String.format(l, " · %.0f %%", s.humidity))
                + (Double.isNaN(s.pressure) ? "" : String.format(l, " · %.0f hPa", s.pressure))
                + (Double.isNaN(s.windStrength) ? "" : String.format(l, " · %.0f km/h", s.windStrength));

        PendingIntent open = PendingIntent.getActivity(this, 5,
                new Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US,
                        "https://weathermap.netatmo.com/?zoom=15&lat=%.5f&lng=%.5f", s.lat, s.lon))),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, REPORT_CHANNEL)
                .setSmallIcon(Icon.createWithBitmap(textIcon(lastTempText)))
                .setContentTitle("Parte meteorológico")
                .setContentText(summary)
                .setStyle(new Notification.BigTextStyle().bigText(b.toString()))
                .setShowWhen(true)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build();
        main.post(() -> getSystemService(NotificationManager.class).notify(REPORT_ID, n));
    }

    /** Texto "otra estación a 2,3 km · Calle X" para indicar de dónde sale el dato. */
    private String otherStation(NetatmoClient.Station o) {
        String d = o.distanceM < 1000
                ? String.format(Locale.getDefault(), "%.0f m", o.distanceM)
                : String.format(Locale.getDefault(), "%.1f km", o.distanceM / 1000f);
        String street = nearestStreet(o.lat, o.lon, null);
        if (street.isEmpty()) street = !o.street.isEmpty() ? stripNumber(o.street) : o.city;
        return "otra estación a " + d + (street.isEmpty() ? "" : " · " + street);
    }

    private static String compass(double deg) {
        String[] d = {"N", "NE", "E", "SE", "S", "SO", "O", "NO"};
        return d[(int) Math.round(((deg % 360) + 360) % 360 / 45.0) % 8];
    }

    static final String SHORTCUT_ID = "temp_conv";

    // --- Pantalla LCD retro ---
    private volatile String lcdStreet = "";
    private volatile double lcdHumidity = Double.NaN;
    private volatile float lcdDistance = Float.NaN;

    private boolean retroLcd() {
        return getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("retro_lcd", true);
    }

    /**
     * Pantalla al estilo de los móviles de finales de los 90 (LCD verde retroiluminado):
     * barras de cobertura a la izquierda (cercanía de la estación), batería a la derecha (humedad),
     * nombre arriba (calle), dato grande en el centro (temperatura) y sobre abajo (parte reciente).
     * Se dibuja a 100x40 "píxeles" y se amplía x6 sin suavizado, con rejilla, sombra y luz de fondo.
     */
    static Bitmap lcdBitmap(String street, double temp, double humidity, float distance, boolean envelope) {
        final int W = 100, H = 40, K = 6;
        Bitmap small = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(small);
        Paint p = new Paint();
        p.setAntiAlias(false);
        p.setColor(Color.BLACK);

        // Cobertura: columna de 6 rayas, la de arriba más ancha; encendidas según la cercanía.
        int bars = Float.isNaN(distance) ? 0 : distance < 200 ? 5 : distance < 500 ? 4
                : distance < 1000 ? 3 : distance < 3000 ? 2 : 1;
        int lit = Math.round(bars * 6 / 5f);
        for (int i = 0; i < 6; i++) {
            int y = 6 + i * 4, w = 5 - (i * 3) / 5;
            p.setColor(i >= 6 - lit ? Color.BLACK : 0x2D000000);
            c.drawRect(3, y, 3 + w, y + 2, p);
        }
        // Batería: contorno vertical con relleno desde abajo según la humedad.
        p.setColor(Color.BLACK);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(0);
        c.drawRect(90.5f, 9.5f, 95.5f, 30.5f, p);
        p.setStyle(Paint.Style.FILL);
        c.drawRect(91, 7, 95, 9, p);
        if (!Double.isNaN(humidity)) {
            float lv = (float) (Math.max(0, Math.min(100, humidity)) / 100.0 * 19);
            if (lv >= 1) c.drawRect(92, 29 - lv, 94, 29, p);
        }
        // Sobre abajo en el centro: parte meteorológico reciente.
        if (envelope) {
            p.setStyle(Paint.Style.STROKE);
            c.drawRect(46.5f, 33.5f, 53.5f, 38.5f, p);
            c.drawLine(46.5f, 33.5f, 50f, 36.5f, p);
            c.drawLine(50f, 36.5f, 53.5f, 33.5f, p);
            p.setStyle(Paint.Style.FILL);
        }

        // Línea 1: la calle en negrita, como el nombre del operador.
        Paint t1 = new Paint(Paint.ANTI_ALIAS_FLAG);
        t1.setColor(Color.BLACK);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextSize(9);
        t1.setTextAlign(Paint.Align.CENTER);
        String line1 = street == null ? "" : street
                .replace("Calle ", "C/ ").replace("Avenida ", "Av. ").replace("Plaza ", "Pl. ")
                .replace("Paseo ", "Pº ").replace("Carretera ", "Ctra. ").replace("Camino ", "Cno. ");
        while (line1.length() > 1 && t1.measureText(line1) > 76) line1 = line1.substring(0, line1.length() - 1);
        c.drawText(line1.trim(), W / 2f, 12, t1);
        // Línea 2: la temperatura con cifras altas y estrechas, como la hora del original.
        Paint t2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        t2.setColor(Color.BLACK);
        t2.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
        t2.setTextAlign(Paint.Align.CENTER);
        t2.setTextSize(19);
        t2.setTextScaleX(0.72f);
        String line2 = String.format(Locale.getDefault(), "%.1f°", temp);
        if (t2.measureText(line2) > 76) t2.setTextScaleX(0.72f * 76 / t2.measureText(line2));
        c.drawText(line2, W / 2f, 30, t2);

        // Máscara de tinta con umbral para que queden "píxeles" nítidos.
        int[] src = new int[W * H];
        small.getPixels(src, 0, W, 0, 0, W, H);
        float[] ink = new float[W * H];
        for (int i = 0; i < src.length; i++) {
            int a = src[i] >>> 24;
            ink[i] = a > 105 ? 0.9f : (a > 30 ? 0.16f : 0f);
        }

        // Ampliación: luz de fondo verde lima (más clara en el centro), sombra tenue y rejilla casi invisible.
        final int BW = W * K, BH = H * K;
        final int bgR = 0xBE, bgG = 0xE4, bgB = 0x7E, inkR = 0x24, inkG = 0x30, inkB = 0x18;
        int[] out = new int[BW * BH];
        for (int y = 0; y < BH; y++) {
            float dy = (y - BH / 2f) / (BH / 2f);
            for (int x = 0; x < BW; x++) {
                float dx = (x - BW / 2f) / (BW / 2f);
                float light = 1f - 0.22f * (dx * dx * 0.6f + dy * dy * 0.8f);
                if (x % K == 0 || y % K == 0) light *= 0.985f;
                float r = bgR * light, g = bgG * light, b = bgB * light;
                int sx = (x - 4) / K, sy = (y - 4) / K;
                if (x >= 4 && y >= 4 && ink[sy * W + sx] >= 0.9f) {
                    r += (inkR - r) * 0.15f; g += (inkG - g) * 0.15f; b += (inkB - b) * 0.15f;
                }
                float k = ink[(y / K) * W + (x / K)];
                if (k > 0) { r += (inkR - r) * k; g += (inkG - g) * k; b += (inkB - b) * k; }
                out[y * BW + x] = 0xFF000000 | ((int) r << 16) | ((int) g << 8) | (int) b;
            }
        }
        Bitmap big = Bitmap.createBitmap(BW, BH, Bitmap.Config.RGB_565);
        big.setPixels(out, 0, BW, 0, 0, BW, BH);
        return big;
    }

    private boolean asConversation() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("as_conversation", true);
    }

    /** "Contacto" Temperatura: avatar redondo del color de la temperatura con los grados dentro. */
    private Person tempPerson(String iconText) {
        return new Person.Builder()
                .setName("Temperatura")
                .setKey("temperatura")
                .setImportant(true)
                .setIcon(Icon.createWithBitmap(avatar(iconText, tempColor(lastTempValue))))
                .build();
    }

    /** Las conversaciones necesitan un acceso directo de larga duración asociado a una persona. */
    private void publishShortcut(String iconText) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            ShortcutInfo si = new ShortcutInfo.Builder(this, SHORTCUT_ID)
                    .setShortLabel("Temperatura")
                    .setLongLived(true)
                    .setPerson(tempPerson(iconText))
                    .setIcon(Icon.createWithBitmap(avatar(iconText, tempColor(lastTempValue))))
                    .setIntent(new Intent(Intent.ACTION_VIEW, null, this, MainActivity.class))
                    .build();
            getSystemService(ShortcutManager.class).pushDynamicShortcut(si);
        } catch (Exception ignored) {}
    }

    private static Bitmap avatar(String s, int color) {
        int size = 128;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(color);
        c.drawCircle(size / 2f, size / 2f, size / 2f, bg);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        p.setTextSize(size * 0.62f);
        float w = p.measureText(s);
        if (w > size * 0.9f) p.setTextSize(p.getTextSize() * size * 0.9f / w);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, p);
        return bmp;
    }

    /** Color de fondo según la temperatura: azul si hace frío, verde templado, naranja/rojo si hace calor. */
    private static int tempColor(double t) {
        if (Double.isNaN(t)) return 0xFF455A64;
        if (t < 0) return 0xFF1565C0;
        if (t < 10) return 0xFF0288D1;
        if (t < 20) return 0xFF2E7D32;
        if (t < 30) return 0xFFEF6C00;
        return 0xFFC62828;
    }

    /**
     * Icono de la barra de estado: la parte entera en grande y los decimales más pequeños,
     * con letra estrecha y sin el símbolo de grados para aprovechar todo el espacio.
     */
    private static Bitmap textIcon(String s) {
        int size = 128;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        String t = s.replace("°", "").trim();
        if (t.equals("--")) t = "-";
        int sep = Math.max(t.lastIndexOf(','), t.lastIndexOf('.'));
        String big = sep > 0 ? t.substring(0, sep) : t;
        String dec = sep > 0 ? t.substring(sep) : "";
        String deg = "°";

        Paint pb = new Paint(Paint.ANTI_ALIAS_FLAG);
        pb.setColor(Color.WHITE);
        pb.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        pb.setLetterSpacing(-0.06f);
        Paint ps = new Paint(pb);
        final float ratio = 0.52f;

        // Los decimales van abajo y el ° encima de ellos (apilados), para que ocupen menos ancho
        // y la parte entera pueda ser más grande.
        float ts = size / 0.72f;
        float w = 0;
        for (int pass = 0; pass < 2; pass++) {
            pb.setTextSize(ts);
            ps.setTextSize(ts * ratio);
            w = pb.measureText(big) + Math.max(ps.measureText(dec), ps.measureText(deg));
            if (w <= size) break;
            ts *= size / w;
        }
        Rect r = new Rect();
        pb.getTextBounds(big, 0, big.length(), r);
        float y = size / 2f - r.exactCenterY();
        float x = Math.max(0, (size - w) / 2f);
        c.drawText(big, x, y, pb);
        float xs = x + pb.measureText(big);
        if (!dec.isEmpty()) c.drawText(dec, xs, y, ps);
        Rect rd = new Rect();
        ps.getTextBounds(deg, 0, 1, rd);
        float degX = xs + Math.max(ps.measureText(dec), ps.measureText(deg)) - ps.measureText(deg);
        c.drawText(deg, degX, y + r.top - rd.top, ps); // ° arriba a la derecha, a la altura de los números
        return bmp;
    }

    @Override
    public void onDestroy() {
        try { getSystemService(AlarmManager.class).cancel(tickIntent()); } catch (Exception ignored) {}
        try { lm.removeUpdates(listener); } catch (Exception ignored) {}
        workerThread.quitSafely();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
