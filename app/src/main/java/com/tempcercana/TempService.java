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

import java.net.HttpURLConnection;
import java.net.URL;
import java.text.DateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Servicio en primer plano que mantiene la temperatura en la barra de notificaciones. */
public class TempService extends Service {

    static final String CHANNEL = "temp_top";
    static final int NOTIF_ID = 1;
    static final String ACTION_REFRESH = "com.tempcercana.REFRESH";
    static final String ACTION_GIF = "com.tempcercana.GIF";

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
    /** El último dato mostrado es la estimada de Open-Meteo (Netatmo sin conexión). */
    private volatile boolean lastIsEstimate = false;
    private volatile double stLat = Double.NaN, stLon = Double.NaN;
    private boolean running = false;

    // --- Modo movimiento: al desplazarse (p. ej. en coche) se consulta sin esperar al intervalo ---
    private static final float MOVE_TRIGGER_M = 400f;      // distancia recorrida para volver a consultar
    private static final long MOVE_MIN_GAP_MS = 60_000L;   // como mucho una consulta por minuto
    private volatile Location lastQueryLoc = null;
    /** Posición de la consulta anterior, para saber si estás parado. */
    private volatile Location prevLoc = null;
    private volatile String lastPlace = null;
    /** Histórico de mediciones (ficheros CSV) y cambios en 1 h / 24 h. */
    private History history;

    private void record(Location loc, String place, String src, double temp, double hum, double pres,
                        double rain1h, double rain24, double wind) {
        if (history == null || loc == null) return;
        History.Sample h = new History.Sample();
        h.t = System.currentTimeMillis();
        h.lat = loc.getLatitude(); h.lon = loc.getLongitude();
        h.place = place == null ? "" : place; h.src = src;
        h.temp = temp; h.hum = hum; h.pres = pres; h.rain1h = rain1h; h.rain24 = rain24; h.wind = wind;
        history.add(h);
    }
    /** Última posición usada, para la temperatura estimada si Netatmo no responde. */
    private volatile Location lastFixLoc = null;

    /**
     * Respaldo cuando Netatmo no responde: temperatura y humedad estimadas por Open-Meteo para tu
     * zona, marcadas como estimadas. Devuelve false si tampoco hay dato de Open-Meteo.
     */
    private boolean showEstimate(Location loc) {
        try {
            forecast = WeatherClient.fetch(loc.getLatitude(), loc.getLongitude());
        } catch (Exception ignored) {}
        WeatherClient.Forecast f = forecast;
        if (f == null || Double.isNaN(f.curTemp)) return false;
        Locale l = Locale.getDefault();
        lastTempValue = f.curTemp;
        lastTempText = String.format(l, "%.1f°", f.curTemp);
        lcdHumidity = f.curHum;
        lcdStreet = "ESTIMADA";
        lcdDataTs = 0;
        String now = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
        String title = String.format(l, "%.1f °C estimada", f.curTemp)
                + (Double.isNaN(f.curHum) ? "" : String.format(l, " · %.0f%% humedad", f.curHum));
        String text = "Netatmo no responde · dato de Open-Meteo · " + now;
        lastBig = text;
        show(lastTempText, title, text);
        watchStatus = "⚠ Netatmo no responde, temperatura estimada";
        postWatch(title, "Estimada (Open-Meteo)", "--", now);
        lastIsEstimate = true; // la estimada no se guarda en el histórico ni cuenta para máx./mín.
        return true;
    }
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
        // getForegroundService: la alarma puede volver a arrancar el servicio aunque el sistema lo haya cerrado.
        return PendingIntent.getForegroundService(this, 6, new Intent(this, TempService.class).setAction(ACTION_TICK),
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
    /** Sin conexión a internet (o la conexión de la app está bloqueada). */
    private static boolean isNetworkError(Exception e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof java.net.UnknownHostException || t instanceof java.net.ConnectException
                    || t instanceof java.net.SocketTimeoutException || t instanceof java.net.NoRouteToHostException) return true;
            t = t.getCause();
        }
        return false;
    }

    private volatile boolean waitingForNetwork = false;

    /** En cuanto vuelve la conexión, se reintenta sin esperar al siguiente reintento programado. */
    private final android.net.ConnectivityManager.NetworkCallback netCallback =
            new android.net.ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(android.net.Network network) {
                    if (waitingForNetwork && main != null && worker != null) {
                        waitingForNetwork = false;
                        main.postDelayed(() -> worker.post(TempService.this::update), 2000);
                    }
                }
            };

    private static boolean isAuthError(Exception e) {
        String m = String.valueOf(e.getMessage());
        return m.contains("invalid_grant") || m.contains("invalid_client") || m.contains("Faltan credenciales");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        history = new History(this);
        try {
            getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(netCallback);
        } catch (Exception ignored) {}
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
        // Canal del reloj: notificación normal (no fija) para que Galaxy Wearable/Wear OS la envíe al reloj.
        // Silenciosa en el móvil; en el reloj avisa según sus propios ajustes.
        NotificationChannel wch = new NotificationChannel(WATCH_CHANNEL, "Temperatura en el reloj",
                NotificationManager.IMPORTANCE_DEFAULT);
        wch.setSound(null, null);
        wch.enableVibration(false);
        wch.setShowBadge(false);
        nm.createNotificationChannel(wch);
        // Canal del servicio en modo "notificación única": mínimo y silencioso; se puede desactivar en
        // Ajustes y la app sigue funcionando (Android exige esta notificación para el servicio).
        NotificationChannel svc = new NotificationChannel(SERVICE_CHANNEL, "Servicio en segundo plano (se puede ocultar)",
                NotificationManager.IMPORTANCE_MIN);
        svc.setShowBadge(false);
        svc.setSound(null, null);
        svc.enableVibration(false);
        nm.createNotificationChannel(svc);
        NotificationChannel bar = new NotificationChannel(BAR_CHANNEL, "Viento y lluvia fuertes en la barra",
                NotificationManager.IMPORTANCE_LOW);
        bar.setShowBadge(false);
        bar.setSound(null, null);
        bar.enableVibration(false);
        nm.createNotificationChannel(bar);
        nm.createNotificationChannel(new NotificationChannel(REPORT_CHANNEL, "Parte meteorológico",
                NotificationManager.IMPORTANCE_DEFAULT));
        publishShortcut("--");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (!ACTION_TICK.equals(action) && !ACTION_RESUME.equals(action))
            AppLog.add(this, "Servicio: orden " + (action == null ? "INICIAR" : action.replace("com.tempcercana.", "")));
        if (!getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("enabled", false)) {
            // El usuario lo detuvo: no revivir. Si lo ha lanzado la alarma, Android exige pasar
            // un instante a primer plano antes de pararse.
            goForeground();
            try { getSystemService(AlarmManager.class).cancel(tickIntent()); } catch (Exception ignored) {}
        try { getSystemService(AlarmManager.class).cancel(xAlarmIntent()); } catch (Exception ignored) {}
            stopSelf();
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
        if (ACTION_APPLY.equals(action)) {
            // Botón "Aplicar configuración": reprogramar las horas sin reiniciar nada más.
            scheduleX();
            schedulePred();
            if (running) return START_STICKY;
        }
        if (ACTION_X_SOON.equals(action)) {
            // Prueba real: la misma alarma que a la hora programada, dentro de 1 minuto.
            long at = System.currentTimeMillis() + 60_000L;
            AlarmManager am = getSystemService(AlarmManager.class);
            try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, xAlarmIntent()); }
            catch (SecurityException e) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, xAlarmIntent()); }
            xStatus("prueba programada para " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(at)));
            if (running) return START_STICKY;
        }
        if (ACTION_ALERT_NOW.equals(action)) {
            new Thread(() -> {
                try { checkAlerts(true); } catch (Exception e) { AppLog.add(this, "Avisos de AEMET: " + e.getMessage()); }
            }).start();
            if (running) return START_STICKY;
        }
        if (ACTION_PRED.equals(action) || ACTION_PRED_NOW.equals(action)) {
            // Previsión en texto del día: no depende de la estación, se hace ya en segundo plano.
            new Thread(this::makePrediction).start();
            if (ACTION_PRED.equals(action)) schedulePred();
            if (running) return START_STICKY;
        }
        if (ACTION_X.equals(action)) {
            xStatus("alarma de X recibida" + (running ? "" : " (servicio arrancando)"));
            if (running) {
                worker.post(this::prepareX);
                return START_STICKY;
            }
            pendingX = true; // el servicio arranca ahora: se preparará con el primer dato
        }
        if (ACTION_WATCH.equals(action)) {
            // Cambio de imagen del reloj en Ajustes: volver a enviar el último dato con la imagen nueva.
            if (running) {
                worker.post(() -> {
                    String[] a = lastWatchArgs;
                    if (a != null) postWatch(a[0], a[1], a[2], a[3]);
                });
                return START_STICKY;
            }
        }
        if (running && ACTION_GIF.equals(action)) {
            worker.post(() -> makeBanner(true));
            return START_STICKY;
        }
        if (running && ACTION_RESUME.equals(action)) {
            startLocationUpdates(); // al abrir la app: solo recuperar la ubicación, sin consultar a Netatmo
            return START_STICKY;
        }
        if (running && ACTION_REFRESH.equals(action)) {
            startLocationUpdates();
            // Botón Actualizar: no consultar si la última actualización es de hace menos de 1 minuto.
            if (System.currentTimeMillis() - lastUpdateDone < 60_000L) return START_STICKY;
        }
        if (running && (ACTION_REFRESH.equals(action) || ACTION_TICK.equals(action))) {
            worker.post(this::update);
            return START_STICKY;
        }
        running = true;

        startLocationUpdates();
        scheduleX();
        schedulePred();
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
    /** Una sola actualización a la vez en toda la app (aunque el servicio se reinicie). */
    private static final java.util.concurrent.atomic.AtomicBoolean UPDATING = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile long lastUpdateDone = 0;
    static final String ACTION_RESUME = "com.tempcercana.RESUME";

    private void update() {
        if (!UPDATING.compareAndSet(false, true)) return; // ya hay una en curso: no lanzar otra
        try {
            updateOnce();
        } finally {
            lastUpdateDone = System.currentTimeMillis();
            UPDATING.set(false);
        }
    }

    private void updateOnce() {
        PowerManager.WakeLock wl = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netatmotemp:update");
        wl.acquire(300_000L); // margen para las pausas entre consultas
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
            // Parado (menos de 200 m desde la consulta anterior): media de la zona; en marcha, la más fría.
            boolean stationary = prevLoc == null || loc.distanceTo(prevLoc) < 200;
            prevLoc = loc;
            // Tipo elegido en Ajustes; 0 = automático (parado: media; en marcha: la más fría).
            int mode = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getInt("view_mode", 0);
            // Automático: en marcha, la más fría; parado, de día (sol sobre el horizonte) la media de
            // la zona y de noche la estación más cercana.
            if (mode == 0) mode = !stationary ? NetatmoClient.MODE_COLDEST
                    : sunUp(loc.getLatitude(), loc.getLongitude(), System.currentTimeMillis())
                    ? NetatmoClient.MODE_AVERAGE : NetatmoClient.MODE_NEAREST;
            lastFixLoc = loc;
            NetatmoClient.Station s = NetatmoClient.select(this, loc.getLatitude(), loc.getLongitude(), mode);
            if (s == null) {
                show("--", "No hay estaciones Netatmo a menos de 1 km", null);
                return intervalMs();
            }
            lastTempValue = s.temp;
            lastIsEstimate = false;
            fillFromNeighbours(s, loc.getLatitude(), loc.getLongitude());
            lcdHumidity = s.humidity;
            lcdDistance = s.distanceM;
            lcdPressure = s.pressure;
            lcdWind = s.windStrength;
            lcdGust = s.gustStrength;
            lcdRain60 = s.rain60;
            updateBarAlerts(s.windStrength, s.gustStrength, s.rain60);
            lcdWindDir = Double.isNaN(s.windAngle) ? "" : compass(s.windAngle);
            lastTempText = String.format(Locale.getDefault(), "%.1f°", s.temp);
            String title = String.format(Locale.getDefault(), "%.1f °C", s.temp)
                    + (Double.isNaN(s.humidity) ? "" : String.format(Locale.getDefault(), " · %.0f%% humedad", s.humidity));
            String place;
            if (s.averageCount > 0) {
                // Barrio o zona donde están las estaciones de la media.
                String area = areaName(s.centerLat, s.centerLon);
                place = "Media de " + s.averageCount + (area.isEmpty() ? " estaciones" : " · " + area);
                lcdStreet = area.isEmpty() ? "MEDIA " + s.averageCount + " EST." : "MEDIA " + area;
            } else {
                String street = streetOf(s);
                if (!street.isEmpty()) s.street = street;
                place = !s.street.isEmpty() ? s.street : s.city;
                lcdStreet = place;
            }
            StringBuilder addr = new StringBuilder(s.street);
            if (!s.city.isEmpty()) addr.append(addr.length() > 0 ? ", " : "").append(s.city);
            if (!s.country.isEmpty()) addr.append(" (").append(s.country).append(")");
            String dist = s.distanceM < 1000
                    ? String.format(Locale.getDefault(), "%.0f m", s.distanceM)
                    : String.format(Locale.getDefault(), "%.1f km", s.distanceM / 1000f);
            String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(s.timestamp * 1000));
            lcdTime = time;
            lcdDiscarded = s.discardedTemps.isEmpty() ? Double.NaN : s.discardedTemps.get(0);
            lcdDiscardedCount = s.discardedTemps.size();
            lcdDataTs = s.timestamp;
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
            refreshForecast(loc); // antes de mostrar, para que el icono y la gráfica salgan ya
            show(lastTempText, title, text);
            AppLog.add(this, "Dato Netatmo: " + title + " · " + place);
            goodTitle = title;
            goodText = text;
            watchStatus = "";
            postWatch(title, place, dist, time);
            {   // Guardar en el histórico (lluvia y viento: los de la estación o, si no los mide, Open-Meteo).
                WeatherClient.Forecast hf = forecast;
                double r1 = !Double.isNaN(s.rain60) ? s.rain60 : (hf != null ? hf.curPrecip : Double.NaN);
                double wv = !Double.isNaN(s.windStrength) ? s.windStrength : (hf != null ? hf.curWind : Double.NaN);
                record(loc, place, s.averageCount > 0 ? "media de " + s.averageCount
                                : (s.id == null || s.id.isEmpty() ? "estacion" : "estacion " + s.id),
                        s.temp, s.humidity, s.pressure, r1, s.rain24, wv);
            }
            Backup.maybeExport(this); // copia de seguridad cada 6 h
            maybeCheckAlerts(); // avisos de AEMET cada 30 min
            if (getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("gif_auto", false)) makeBanner(false);
            lastPlace = place;
            if (pendingX) prepareX();
            else catchUpX();
            broadcast(s, place, dist, time);
            retryDelay = RETRY_FIRST_MS;
            maybeReport(s, addr.toString(), dist, time, loc.getLatitude(), loc.getLongitude());
            return intervalMs();
        } catch (Exception e) {
            // Guardar el error completo (hora, tipo y mensaje) para verlo en Ajustes.
            String detail = e.getClass().getSimpleName() + ": " + e.getMessage();
            StackTraceElement[] st = e.getStackTrace();
            for (StackTraceElement el : st) {
                if (el.getClassName().startsWith("com.tempcercana")) {
                    detail += "\n  en " + el.getClassName().replace("com.tempcercana.", "") + "." + el.getMethodName()
                            + ":" + el.getLineNumber();
                    break;
                }
            }
            AppLog.add(this, "ERROR actualización: " + detail);
            getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit()
                    .putString("last_error", DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date()) + " · " + detail)
                    .putInt("error_count", getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getInt("error_count", 0) + 1)
                    .apply();
            if (isAuthError(e)) {
                lastBig = null;
                show(lastTempText, "Error de credenciales", e.getMessage() + " · genera un refresh token nuevo");
                watchError("⚠ error de credenciales: genera un refresh token nuevo");
                return intervalMs(); // reintentar enseguida no sirve
            }
            boolean net = isNetworkError(e);
            if (net) waitingForNetwork = true;
            boolean serverDown = e instanceof NetatmoClient.ApiException && ((NetatmoClient.ApiException) e).httpCode >= 500;
            // Netatmo no responde: mostrar la temperatura estimada de Open-Meteo mientras tanto.
            if (serverDown && lastFixLoc != null && showEstimate(lastFixLoc)) {
                retryDelay = Math.max(retryDelay, 2 * 60_000L); // no insistir demasiado a un servidor caído
                return nextRetry();
            }
            if (serverDown) retryDelay = Math.max(retryDelay, 2 * 60_000L);
            String msg = String.valueOf(e.getMessage());
            if (msg.length() > 60) msg = msg.substring(0, 60) + "…";
            watchError(net ? "⚠ sin conexión, reintentando" : "⚠ " + msg + ", reintentando");
            if (goodTitle != null) {
                // Mantener el último dato bueno mientras se reintenta.
                show(lastTempText, goodTitle, goodText + (net ? " · sin conexión, reintentando…" : " · reintentando…"));
            } else if (net) {
                lastBig = null;
                show(lastTempText, "Sin conexión a internet · reintentando…",
                        "Se actualizará en cuanto vuelva la conexión");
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
        if (watchEnabled()) {
            // Modo notificación única: la visible es la del reloj; esta, la del servicio, es mínima.
            return new Notification.Builder(this, SERVICE_CHANNEL)
                    .setSmallIcon(Icon.createWithBitmap(thermometerIcon()))
                    .setContentTitle("Temp. Netatmo en marcha")
                    .setContentText(title + (text != null ? " · " + text : ""))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                            PendingIntent.FLAG_IMMUTABLE))
                    .build();
        }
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
                // Con la notificación del reloj activa, la temperatura va en esa y aquí un termómetro
                // genérico; si no, aquí la temperatura, para que no falte nunca en la barra.
                .setSmallIcon(Icon.createWithBitmap(watchEnabled() ? thermometerIcon() : textIcon(iconText)))
                .setContentTitle(title)
                .setOngoing(true)
                // Notificación coloreada de servicio en primer plano: Android la coloca la primera de la lista.
                .setColorized(true)
                // Con la pantalla retro, marco gris oscuro como la carcasa de un móvil; si no, color según la temperatura.
                .setColor(retroLcd() ? 0xFF263238 : tempColor(lastTempValue))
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
        RemoteViews lcdView = null;
        if (retroLcd() && details && !Double.isNaN(lastTempValue)) {
            // Pantalla LCD retro al desplegar: dos líneas (calle y temperatura) + barras y batería.
            RemoteViews rv = new RemoteViews(getPackageName(), R.layout.lcd);
            SharedPreferences pr = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
            boolean env = pr.getInt("report_min", 60) > 0
                    && System.currentTimeMillis() - pr.getLong("last_report", 0) < 30 * 60_000L;
            // Pantallas que se alternan cada 3 s: temperatura, humedad, presión o viento, y hora del dato.
            Locale l = Locale.getDefault();
            List<String[]> frames = new ArrayList<>();
            WeatherClient.Forecast fc = forecast;
            String icon = fc == null ? null : WeatherClient.icon(fc.code, fc.day);
            frames.add(new String[]{lcdStreet, String.format(l, "%.1f°", lastTempValue), "1", icon});
            // Si se ha saltado la estación más cercana por dato anómalo, se avisa con su temperatura.
            if (!Double.isNaN(lcdDiscarded)) frames.add(new String[]{"DESCARTADA", String.format(l, "%.1f°", lcdDiscarded), ""});
            if (fc != null) frames.add(new String[]{"#chart"});
            if (!Double.isNaN(lcdHumidity)) frames.add(new String[]{"HUMEDAD", String.format(l, "%.0f%%", lcdHumidity), ""});
            if (!Double.isNaN(lcdPressure)) frames.add(new String[]{"PRESION HPA", String.format(l, "%.0f", lcdPressure), ""});
            // Viento: el de la estación si lo mide; si no, el de Open-Meteo para tu zona.
            double wind = lcdWind, gust = lcdGust;
            String wdir = lcdWindDir;
            if (Double.isNaN(wind) && fc != null) {
                wind = fc.curWind; gust = fc.curGust;
                wdir = Double.isNaN(fc.curWindDir) ? "" : compass(fc.curWindDir);
            }
            if (!Double.isNaN(wind)) {
                frames.add(new String[]{("VIENTO " + wdir).trim(), String.format(l, "%.0f KM/H", wind), ""});
                if (!Double.isNaN(gust)) frames.add(new String[]{"RACHAS", String.format(l, "%.0f KM/H", gust), ""});
            }
            // Lluvia de la última hora: la de la estación si tiene pluviómetro; si no, Open-Meteo.
            double rain = !Double.isNaN(lcdRain60) ? lcdRain60 : (fc != null ? fc.curPrecip : Double.NaN);
            if (!Double.isNaN(rain)) frames.add(new String[]{"LLUVIA 1H", String.format(l, "%.1f MM", rain), ""});
            if (!lcdTime.isEmpty()) frames.add(new String[]{"DATO DE LAS", lcdTime, ""});
            double battery = freshnessLevel();
            // Pantalla principal (fija ~7 s): la calle en su propia línea, que se desplaza si no cabe,
            // y debajo icono + temperatura. Después, el resto de pantallas van pasando ~7 s y se vuelve.
            String[] m = frames.get(0);
            Bitmap main = lcdBitmap("", m[1], m.length > 3 ? m[3] : null, battery, lcdDistance, env);
            int k = main.getWidth() / LW, midW = (LCD_MID_X1 - LCD_MID_X0) * k, splitY = LCD_STRIP_H * k;
            rv.setImageViewBitmap(R.id.lcd_left, Bitmap.createBitmap(main, 0, 0, LCD_MID_X0 * k, main.getHeight()));
            rv.setImageViewBitmap(R.id.lcd_right, Bitmap.createBitmap(main, LCD_MID_X1 * k, 0,
                    (LW - LCD_MID_X1) * k, main.getHeight()));
            Bitmap mainFull = Bitmap.createBitmap(main, LCD_MID_X0 * k, 0, midW, main.getHeight());
            // Mismo objeto para las repeticiones: Android solo envía una copia de cada imagen.
            java.util.Map<Bitmap, Bitmap> crops = new java.util.IdentityHashMap<>();
            List<Bitmap> strips = new ArrayList<>();
            for (Bitmap strip : lcdTicker(m[0])) {
                Bitmap crop = crops.get(strip);
                if (crop == null) {
                    crop = Bitmap.createBitmap(strip, LCD_MID_X0 * k, 0, midW, splitY);
                    crops.put(strip, crop);
                }
                strips.add(crop);
            }
            List<Bitmap> others = new ArrayList<>();
            for (String[] f : frames.subList(1, frames.size())) {
                Bitmap bmp = "#chart".equals(f[0]) ? lcdChart(fc, battery, lcdDistance)
                        : lcdBitmap(f[0], f[1], f.length > 3 ? f[3] : null, battery, lcdDistance, false);
                others.add(Bitmap.createBitmap(bmp, LCD_MID_X0 * k, 0, midW, bmp.getHeight()));
            }
            // Una sola secuencia, todas las pantallas con el mismo tiempo: la principal se intercala
            // entre cada una de las demás (principal, previsión, principal, humedad, principal…),
            // así está a la vista la mitad del tiempo y nunca cambian dos cosas a la vez.
            int slots = Math.max(1, others.size());
            for (int i = 0; i < slots; i++) {
                RemoteViews mainView = new RemoteViews(getPackageName(), R.layout.lcd_main);
                mainView.setImageViewBitmap(R.id.lcd_main_full, mainFull);
                for (Bitmap st : strips) {
                    RemoteViews sv = new RemoteViews(getPackageName(), R.layout.lcd_strip);
                    sv.setImageViewBitmap(R.id.strip, st);
                    mainView.addView(R.id.ticker, sv);
                }
                rv.addView(R.id.flipper, mainView);
                if (i < others.size()) {
                    RemoteViews fr = new RemoteViews(getPackageName(), R.layout.lcd_frame);
                    fr.setImageViewBitmap(R.id.lcd, others.get(i));
                    rv.addView(R.id.flipper, fr);
                }
            }
            lcdView = rv;
        }
        if (asConversation()) {
            // Disfrazada de conversación: Android pone las conversaciones por encima del resto.
            Person temp = tempPerson(iconText);
            String msg = title + "\n" + (details ? lastBig : (text != null ? text : ""));
            Notification.MessagingStyle ms = new Notification.MessagingStyle(
                    new Person.Builder().setName("Yo").setKey("me").build());
            ms.addMessage(new Notification.MessagingStyle.Message(msg.trim(), System.currentTimeMillis(), temp));
            b.setStyle(ms)
                    .setShortcutId(SHORTCUT_ID)
                    .setCategory(Notification.CATEGORY_MESSAGE);
            // Plegada como conversación (va por encima del resto) y, al desplegar, la pantalla retro.
            if (lcdView != null) b.setCustomBigContentView(lcdView);
        } else if (lcdView != null) {
            b.setStyle(new Notification.DecoratedCustomViewStyle());
            b.setCustomBigContentView(lcdView);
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
    private final java.util.Map<String, String> streetCache = new java.util.HashMap<>();

    private String nearestStreet(double lat, double lon, NetatmoClient.Station fillCity) {
        String key = String.format(Locale.US, "%.4f,%.4f", lat, lon);
        synchronized (streetCache) {
            String c = streetCache.get(key);
            if (c != null) return c;
        }
        String st = osmStreet(lat, lon, fillCity);           // trazado real de las calles
        if (st.isEmpty()) st = geocoderStreet(lat, lon, fillCity); // si falla, el del móvil
        synchronized (streetCache) {
            if (streetCache.size() > 50) streetCache.clear();
            if (!st.isEmpty()) streetCache.put(key, st);
        }
        return st;
    }

    /**
     * Calle más próxima según OpenStreetMap (Nominatim), que mide la distancia al trazado de la
     * calle y no al portal más cercano. Uso ligero: una consulta por estación, guardada en caché.
     */
    private final java.util.Map<String, String> areaCache = new java.util.HashMap<>();

    /** Barrio o zona (OpenStreetMap) de un punto; se guarda para no repetir la consulta. */
    private String areaName(double lat, double lon) {
        if (Double.isNaN(lat)) return "";
        String key = String.format(Locale.US, "%.3f,%.3f", lat, lon);
        synchronized (areaCache) {
            String c = areaCache.get(key);
            if (c != null) return c;
        }
        String area = "";
        HttpURLConnection con = null;
        try {
            String url = String.format(Locale.US,
                    "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.5f&lon=%.5f&zoom=15&layer=address&accept-language=es",
                    lat, lon);
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(10000);
            con.setReadTimeout(10000);
            con.setRequestProperty("User-Agent", "NetatmoTemp/1.58 (app Android de uso personal)");
            if (con.getResponseCode() == 200) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream is = con.getInputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                }
                org.json.JSONObject a = new org.json.JSONObject(bos.toString("UTF-8")).optJSONObject("address");
                if (a != null) {
                    for (String k : new String[]{"neighbourhood", "quarter", "suburb", "city_district", "town", "city", "village"}) {
                        String v = a.optString(k, "");
                        if (!v.isEmpty()) { area = v; break; }
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (con != null) con.disconnect();
        }
        synchronized (areaCache) {
            if (areaCache.size() > 50) areaCache.clear();
            if (!area.isEmpty()) areaCache.put(key, area);
        }
        return area;
    }

    private String osmStreet(double lat, double lon, NetatmoClient.Station fillCity) {
        HttpURLConnection con = null;
        try {
            String url = String.format(Locale.US,
                    "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.6f&lon=%.6f&zoom=17&layer=address&accept-language=es",
                    lat, lon);
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(10000);
            con.setReadTimeout(10000);
            con.setRequestProperty("User-Agent", "NetatmoTemp/1.33 (app Android de uso personal)");
            if (con.getResponseCode() != 200) return "";
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream is = con.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            org.json.JSONObject a = new org.json.JSONObject(bos.toString("UTF-8")).optJSONObject("address");
            if (a == null) return "";
            if (fillCity != null && fillCity.city.isEmpty()) {
                fillCity.city = a.optString("city", a.optString("town", a.optString("village", "")));
            }
            for (String k : new String[]{"road", "pedestrian", "footway", "residential", "square"}) {
                String v = a.optString(k, "");
                if (!v.isEmpty()) return v;
            }
            String area = a.optString("neighbourhood", a.optString("suburb", a.optString("quarter", "")));
            return area.isEmpty() ? "" : "zona de " + area;
        } catch (Exception e) {
            return "";
        } finally {
            if (con != null) con.disconnect();
        }
    }

    @SuppressWarnings("deprecation")
    private String geocoderStreet(double lat, double lon, NetatmoClient.Station fillCity) {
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
                if (!a.hasLatitude() || !a.hasLongitude()) continue; // sin posición no se puede comparar
                Location.distanceBetween(lat, lon, a.getLatitude(), a.getLongitude(), d);
                float dist = d[0];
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

    static final String WATCH_CHANNEL = "watch";
    static final String ACTION_WATCH = "com.tempcercana.WATCH";
    static final String ACTION_X_SOON = "com.tempcercana.XSOON";
    static final String ACTION_APPLY = "com.tempcercana.APPLY";
    static final String X_FILE = "programado.gif";
    static final String X_TEXT_FILE = "programado.txt";
    private volatile byte[] lastGifBytes;
    static final String SERVICE_CHANNEL = "service";
    static final int WATCH_ID = 3;

    /**
     * Notificación aparte para el reloj (las fijas no se envían a los relojes), con una pantalla retro
     * que lo reúne todo. Se sustituye en cada actualización sin volver a sonar.
     */
    private volatile String watchStatus = "";
    private volatile String[] lastWatchArgs = null;

    /** En modo notificación única, los errores se avisan en la notificación visible (con el último dato). */
    private void watchError(String status) {
        String[] a = lastWatchArgs;
        watchStatus = status + " · " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
        if (a != null) postWatch(a[0], a[1], a[2], a[3]);
    }

    private void postWatch(String title, String place, String dist, String time) {
        if (!getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("watch_notif", false)) {
            getSystemService(NotificationManager.class).cancel(WATCH_ID);
            return;
        }
        lastWatchArgs = new String[]{title, place, dist, time};
        // Dato de la estación y hora de la última comprobación (o el aviso de error), para ver si actualiza.
        String status = watchStatus.isEmpty()
                ? "comprobado " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date()) : watchStatus;
        time = "dato " + time + " · " + status;
        String msg = title + "\n" + (place.isEmpty() ? "" : place + " · ") + "a " + dist + " · " + time;
        Notification.Builder b = new Notification.Builder(this, WATCH_CHANNEL)
                // La temperatura va en el icono de esta notificación.
                .setSmallIcon(Icon.createWithBitmap(textIcon(lastTempText)))
                .setContentTitle(title)
                .setContentText((place.isEmpty() ? "" : place + " · ") + time)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(PendingIntent.getActivity(this, 7, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder((Icon) null, "Actualizar",
                        PendingIntent.getService(this, 8, new Intent(this, TempService.class).setAction(ACTION_REFRESH),
                                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
        if (!Double.isNaN(stLat)) {
            String la = String.format(Locale.US, "%.5f", stLat), lo = String.format(Locale.US, "%.5f", stLon);
            b.addAction(new Notification.Action.Builder((Icon) null, "Mapa", PendingIntent.getActivity(this, 9,
                    new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + la + "," + lo + "?q=" + la + "," + lo + "(Estación Netatmo)")),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        // Pantalla retro con todo junto: ubicación, icono y temperatura, humedad, presión y viento.
        Locale l = Locale.getDefault();
        WeatherClient.Forecast fc = forecast;
        String icon = fc == null ? null : WeatherClient.icon(fc.code, fc.day);
        double wind = lcdWind;
        String wdir = lcdWindDir;
        if (Double.isNaN(wind) && fc != null) { // si la estación no mide viento
            wind = fc.curWind;
            wdir = Double.isNaN(fc.curWindDir) ? "" : compass(fc.curWindDir);
        }
        // Abreviado para que quepa entre la cobertura y la batería: H humedad, P presión (hPa), V viento.
        String l3 = "H " + (Double.isNaN(lcdHumidity) ? "--" : String.format(l, "%.0f%%", lcdHumidity))
                + (Double.isNaN(lcdPressure) ? "" : String.format(l, " P %.0f", lcdPressure));
        String l4 = "V " + (Double.isNaN(wind) ? "--" : String.format(l, "%.0f KM/H %s", wind, wdir).trim());
        // Imagen elegida en Ajustes: la pantalla (foto) o el rótulo en imagen fija.
        boolean bannerImg = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getInt("watch_image", 0) == 1;
        String sl2 = "", sl3 = "";
        if (bannerImg) {
            double[] dt = history != null ? history.change(false) : new double[]{Double.NaN, Double.NaN};
            sl2 = "1H" + signed(dt[0], 1) + " 24H" + signed(dt[1], 1);
            sl3 = (Double.isNaN(lcdHumidity) ? "" : String.format(l, "H%.0f%% ", lcdHumidity))
                    + (Double.isNaN(lcdPressure) ? "" : String.format(l, "P%.0f ", lcdPressure))
                    + (Double.isNaN(wind) ? "" : String.format(l, "V%.0f", wind));
        }
        // Rótulo: se envía el GIF animado del banner. El teléfono lo muestra animado (Android 12+);
        // el reloj recibe además un fotograma fijo, porque no reproduce animaciones.
        Uri gifUri = null;
        Bitmap lcd;
        if (bannerImg) {
            gifUri = makeBanner(false);
            lcd = lastBannerStill != null ? lastBannerStill
                    : lcdBannerStill(lcdStreet, String.format(l, "%.1f°", lastTempValue), sl2, sl3);
        } else {
            lcd = lcdWatch(lcdStreet, String.format(l, "%.1f°", lastTempValue), icon, l3, l4,
                    freshnessLevel(), lcdDistance);
        }
        Notification.BigPictureStyle bps = new Notification.BigPictureStyle();
        if (gifUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { grantUriPermission("com.android.systemui", gifUri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) {}
            bps.bigPicture(Icon.createWithContentUri(gifUri));
        } else {
            bps.bigPicture(lcd);
        }
        if (gifUri != null) {
            b.addAction(new Notification.Action.Builder((Icon) null, "GIF", PendingIntent.getActivity(this, 10,
                    new Intent(Intent.ACTION_VIEW).setDataAndType(gifUri, "image/gif")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        b.setLargeIcon(Icon.createWithBitmap(avatar(lastTempText, tempColor(lastTempValue))))
                .setStyle(bps
                        .setSummaryText((place.isEmpty() ? "" : place + " · ") + time
                                + (lcdDiscardedCount > 0 ? " · " + lcdDiscardedCount
                                + (lcdDiscardedCount > 1 ? " estaciones descartadas" : " estación descartada") : "")));
        Notification n = b.build();
        // Copia fija para el reloj (Galaxy Watch lee la imagen del aviso, no el GIF).
        if (gifUri != null) n.extras.putParcelable(Notification.EXTRA_PICTURE, lcd);
        main.post(() -> getSystemService(NotificationManager.class).notify(WATCH_ID, n));
    }

    static final String BAR_CHANNEL = "bar_alerts";
    static final int BAR_WIND_ID = 4501, BAR_RAIN_ID = 4502;

    /**
     * Si el viento (racha o medio) o la lluvia de la última hora superan los umbrales, pone un icono
     * con el valor en la barra de estado, junto al de la temperatura. Se quita al bajar del umbral.
     */
    private void updateBarAlerts(double wind, double gust, double rain60) {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        NotificationManager nm = getSystemService(NotificationManager.class);
        boolean on = p.getBoolean("bar_alerts", true);
        double wLim = p.getInt("bar_wind_kmh", 40), rLim = p.getFloat("bar_rain_mm", 2f);
        double w = Double.isNaN(gust) ? wind : (Double.isNaN(wind) ? gust : Math.max(wind, gust));
        String hora = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
        if (on && !Double.isNaN(w) && w >= wLim) {
            String title = String.format(Locale.getDefault(), "💨 Viento fuerte: %.0f km/h", w);
            String txt = (Double.isNaN(gust) ? "" : String.format(Locale.getDefault(), "racha %.0f km/h", gust))
                    + (Double.isNaN(wind) ? "" : String.format(Locale.getDefault(), "%smedio %.0f km/h",
                    Double.isNaN(gust) ? "" : " · ", wind))
                    + (lcdWindDir.isEmpty() ? "" : " · " + lcdWindDir) + " · " + hora;
            postBar(nm, BAR_WIND_ID, barIcon(true, Math.round(w)), title, txt);
        } else nm.cancel(BAR_WIND_ID);
        if (on && !Double.isNaN(rain60) && rain60 >= rLim) {
            String title = String.format(Locale.getDefault(), "🌧️ Lluvia fuerte: %.1f mm/h", rain60);
            postBar(nm, BAR_RAIN_ID, barIcon(false, rain60), title, "última hora · " + hora);
        } else nm.cancel(BAR_RAIN_ID);
    }

    private void postBar(NotificationManager nm, int id, Bitmap icon, String title, String text) {
        Notification n = new Notification.Builder(this, BAR_CHANNEL)
                .setSmallIcon(Icon.createWithBitmap(icon))
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setShowWhen(true)
                .setGroup("bar_" + id) // grupos propios: Android no los junta y cada icono se ve en la barra
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(PendingIntent.getActivity(this, id, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE))
                .build();
        main.post(() -> nm.notify(id, n));
    }

    /** Icono de barra: símbolo (viento o gota) arriba y el valor grande debajo. */
    static Bitmap barIcon(boolean wind, double value) {
        int size = 128;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint st = new Paint(Paint.ANTI_ALIAS_FLAG);
        st.setColor(Color.WHITE);
        st.setStyle(Paint.Style.STROKE);
        st.setStrokeCap(Paint.Cap.ROUND);
        st.setStrokeWidth(9f);
        if (wind) {
            // Tres líneas de viento con rizo al final.
            android.graphics.Path a = new android.graphics.Path();
            a.moveTo(14, 14); a.lineTo(84, 14); a.cubicTo(104, 14, 104, -6, 88, 0);
            a.moveTo(6, 30); a.lineTo(108, 30); a.cubicTo(128, 30, 128, 50, 110, 46);
            a.moveTo(22, 46); a.lineTo(70, 46);
            c.drawPath(a, st);
        } else {
            // Gota.
            Paint f = new Paint(st);
            f.setStyle(Paint.Style.FILL);
            android.graphics.Path d = new android.graphics.Path();
            d.moveTo(64, 0);
            d.cubicTo(64, 0, 40, 26, 40, 38);
            d.cubicTo(40, 52, 52, 58, 64, 58);
            d.cubicTo(76, 58, 88, 52, 88, 38);
            d.cubicTo(88, 26, 64, 0, 64, 0);
            c.drawPath(d, f);
        }
        String t = wind || value >= 10 ? String.valueOf(Math.round(value))
                : String.format(Locale.getDefault(), "%.1f", value);
        Paint pb = new Paint(Paint.ANTI_ALIAS_FLAG);
        pb.setColor(Color.WHITE);
        pb.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        pb.setTextAlign(Paint.Align.CENTER);
        float ts = 80f;
        pb.setTextSize(ts);
        float w = pb.measureText(t);
        if (w > size) { ts *= size / w; pb.setTextSize(ts); }
        Rect r = new Rect();
        pb.getTextBounds(t, 0, t.length(), r);
        c.drawText(t, size / 2f, size - 2 - r.bottom, pb);
        return bmp;
    }

    private boolean watchEnabled() {
        return getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("watch_notif", false);
    }

    /** Termómetro blanco genérico para la barra de estado. */
    private static Bitmap thermometerIcon() {
        int n = 96;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawRoundRect(38, 6, 58, 66, 10, 10, p);   // tubo
        c.drawCircle(48, 74, 17, p);                  // depósito
        Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
        clear.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        c.drawRoundRect(44, 12, 52, 40, 4, 4, clear); // parte vacía del tubo
        p.setStrokeWidth(4);
        for (int y = 20; y <= 56; y += 12) c.drawLine(62, y, 70, y, p); // marcas de la escala
        return bmp;
    }

    /** Pequeño reloj de pulsera blanco para la barra de estado. */
    private static Bitmap watchIcon() {
        int n = 96;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawRoundRect(36, 4, 60, 26, 4, 4, p);    // correa de arriba
        c.drawRoundRect(36, 70, 60, 92, 4, 4, p);   // correa de abajo
        c.drawRoundRect(22, 20, 74, 76, 16, 16, p); // caja
        Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
        clear.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        c.drawRoundRect(30, 28, 66, 68, 10, 10, clear); // pantalla hueca
        p.setStrokeWidth(5);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(48, 48, 48, 36, p);              // agujas
        c.drawLine(48, 48, 57, 53, p);
        return bmp;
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

    // --- Previsión (Open-Meteo) para el icono del tiempo y la gráfica ---
    private volatile WeatherClient.Forecast forecast = null;

    /** Pide la previsión si no hay, si tiene más de 30 min o si te has movido más de 3 km. */
    private void refreshForecast(Location loc) {
        if (!retroLcd()) return;
        WeatherClient.Forecast f = forecast;
        float[] d = new float[1];
        if (f != null) Location.distanceBetween(f.lat, f.lon, loc.getLatitude(), loc.getLongitude(), d);
        if (f == null || System.currentTimeMillis() - f.fetchedAt > 30 * 60_000L || d[0] > 3000) {
            try {
                forecast = WeatherClient.fetch(loc.getLatitude(), loc.getLongitude());
            } catch (Exception ignored) {}
        }
    }

    // --- Pantalla LCD retro ---
    private volatile String lcdStreet = "";
    private volatile double lcdHumidity = Double.NaN;
    private volatile float lcdDistance = Float.NaN;
    private volatile double lcdPressure = Double.NaN, lcdWind = Double.NaN, lcdGust = Double.NaN, lcdRain60 = Double.NaN;
    private volatile String lcdWindDir = "", lcdTime = "";
    private volatile long lcdDataTs = 0;
    private volatile double lcdDiscarded = Double.NaN;
    private volatile int lcdDiscardedCount = 0;

    /**
     * Nivel de la "batería": lo reciente que es el dato. La batería entera son 15 minutos:
     * llena con un dato recién medido y vacía cuando tiene 15 min. Cada una de las 4 rayas, 3,75 min.
     */
    private double freshnessLevel() {
        if (lcdDataTs == 0) return Double.NaN;
        double ageMin = Math.max(0, (System.currentTimeMillis() / 1000.0 - lcdDataTs) / 60.0);
        int segs = (int) Math.ceil((15 - ageMin) / 3.75);
        return Math.max(0, Math.min(4, segs)) * 25.0;
    }

    private boolean retroLcd() {
        return getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getBoolean("retro_lcd", true);
    }

    /**
     * Pantalla al estilo de los móviles de finales de los 90 (LCD verde retroiluminado):
     * barras de cobertura a la izquierda (cercanía de la estación), batería a la derecha (humedad),
     * nombre arriba (calle), dato grande en el centro (temperatura) y sobre abajo (parte reciente).
     * Se dibuja a 100x40 "píxeles" y se amplía x6 sin suavizado, con rejilla, sombra y luz de fondo.
     */
    private static final String FONT_CHARS = "+% 0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZÑ-.,/:°'()";
    private static final int[][] FONT = {{0,4,4,31,4,4,0},{24,25,2,4,8,19,3},{0,0,0,0,0,0,0},{14,17,19,21,25,17,14},{4,12,4,4,4,4,14},{14,17,1,2,4,8,31},{31,2,4,2,1,17,14},{2,6,10,18,31,2,2},{31,16,30,1,1,17,14},{6,8,16,30,17,17,14},{31,1,2,4,8,8,8},{14,17,17,14,17,17,14},{14,17,17,15,1,2,12},{14,17,17,17,31,17,17},{30,17,17,30,17,17,30},{14,17,16,16,16,17,14},{28,18,17,17,17,18,28},{31,16,16,30,16,16,31},{31,16,16,30,16,16,16},{14,17,16,23,17,17,15},{17,17,17,31,17,17,17},{14,4,4,4,4,4,14},{7,2,2,2,2,18,12},{17,18,20,24,20,18,17},{16,16,16,16,16,16,31},{17,27,21,21,17,17,17},{17,17,25,21,19,17,17},{14,17,17,17,17,17,14},{30,17,17,30,16,16,16},{14,17,17,17,21,18,13},{30,17,17,30,20,18,17},{15,16,16,14,1,1,30},{31,4,4,4,4,4,4},{17,17,17,17,17,17,14},{17,17,17,17,17,10,4},{17,17,17,21,21,21,10},{17,17,10,4,10,17,17},{17,17,17,10,4,4,4},{31,1,2,4,8,16,31},{13,22,17,25,21,19,17},{0,0,0,31,0,0,0},{0,0,0,0,0,12,12},{0,0,0,0,12,4,8},{0,1,2,4,8,16,0},{0,12,12,0,12,12,0},{12,18,18,12,0,0,0},{4,4,8,0,0,0,0},{2,4,8,8,8,4,2},{8,4,2,2,2,4,8}};

    private static final int LW = 100, LH = 40;
    /** Franja central que se desplaza (columnas 11 a 86); fuera quedan cobertura y batería. */
    private static final int LCD_MID_X0 = 11, LCD_MID_X1 = 87;
    /** Alto (en puntos) de la línea de la calle, que se desplaza por separado. */
    private static final int LCD_STRIP_H = 12;
    /** Ancho visible para la calle (columnas 14 a 85) y máximo de pasos del desplazamiento. */
    private static final int TICKER_X0 = 14, TICKER_W = 72, TICKER_MAX_FRAMES = 26;

    /**
     * Línea de la calle. Si cabe, una sola imagen centrada. Si no, varias imágenes que la van
     * desplazando un carácter cada vez (como un rótulo), con una pausa al principio y al final.
     */
    /**
     * GIF tipo rótulo: pantalla retro con cobertura, batería, icono y temperatura fijos y, arriba,
     * una línea con toda la información que entra por la derecha y sale por la izquierda.
     * Se guarda como Imágenes/NetatmoTemp/banner.gif; con {@code share}, se abre el menú de compartir.
     */
    /** Texto del rótulo: lugar, temperatura, cambios en 1 h/24 h, lluvia, humedad, presión, viento y hora. */
    private String bannerInfo() {
        Locale l = Locale.getDefault();
        WeatherClient.Forecast fc = forecast;
        double wind = lcdWind;
        String wdir = lcdWindDir;
        if (Double.isNaN(wind) && fc != null) {
            wind = fc.curWind;
            wdir = Double.isNaN(fc.curWindDir) ? "" : compass(fc.curWindDir);
        }
        StringBuilder info = new StringBuilder(lcdStreet);
        info.append(String.format(l, " - %.1f°", lastTempValue));
        if (history != null) {
            // Cambios en 1 h y 24 h (con signo) y lluvia acumulada en 24 h, del histórico.
            double[] dt = history.change(false), dp = history.change(true);
            if (!Double.isNaN(dt[0]) || !Double.isNaN(dt[1]))
                info.append(" - TEMP 1H ").append(signed(dt[0], 1)).append(" 24H ").append(signed(dt[1], 1));
            if (!Double.isNaN(dp[0]) || !Double.isNaN(dp[1]))
                info.append(" - PRES 1H ").append(signed(dp[0], 1)).append(" 24H ").append(signed(dp[1], 1));
            double r24 = history.rain24();
            if (!Double.isNaN(r24)) info.append(String.format(l, " - LLUVIA 24H %.1f MM", r24));
        }
        if (!Double.isNaN(lcdHumidity)) info.append(String.format(l, " - HUMEDAD %.0f%%", lcdHumidity));
        if (!Double.isNaN(lcdPressure)) info.append(String.format(l, " - PRESION %.0f HPA", lcdPressure));
        if (!Double.isNaN(wind)) info.append(String.format(l, " - VIENTO %.0f KM/H %s", wind, wdir).trim());
        if (!lcdTime.isEmpty()) info.append(" - DATO ").append(lcdTime);
        return info.toString();
    }

    /**
     * Rótulo en imagen fija (para el reloj, que no reproduce animaciones): temperatura grande arriba
     * y tres líneas cortas (caben ~15 caracteres): lugar, cambio de temperatura en 1 h y 24 h, y
     * humedad, presión y viento.
     */
    static Bitmap lcdBannerStill(String place, String bigText, String l2, String l3) {
        float[] ink = new float[LW * LH];
        lcdDraw(ink, lcdText(bigText.replace('.', ',')), LW / 2, 1, 2);
        String[] lines = {place, l2, l3};
        for (int i = 0; i < 3; i++) {
            String t = lcdText(lines[i] == null ? "" : lines[i].replace('.', ',')).trim();
            while (!t.isEmpty() && lcdWidth(t, 1) > 94) t = t.substring(0, t.length() - 1);
            lcdDraw(ink, t.trim(), LW / 2, 17 + i * 8, 1);
        }
        return lcdRender(ink);
    }


    static final String DEFAULT_CAMS = "https://etraffic.dgt.es/camarasEtraffic/799.jpg\nhttps://etraffic.dgt.es/camarasEtraffic/796.jpg";

    /** Descarga las cámaras configuradas y las ajusta al ancho del banner (todas al mismo alto). */
    /** Máximo de fotogramas que se toman de una imagen animada (a 70 ms: unos 4 s). */
    private static final int MAX_ANIM_FRAMES = 60;

    /**
     * Descarga las imágenes configuradas (fotos o GIF animados) y las ajusta al ancho del banner,
     * todas al mismo alto. De un GIF animado se toma un fotograma cada 70 ms (el ritmo del banner).
     */
    private List<List<Bitmap>> fetchCams(int width) {
        List<List<Bitmap>> out = new ArrayList<>();
        String list = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getString("cam_urls", DEFAULT_CAMS);
        int th = 0;
        for (String u : list.split("[\\s,;]+")) {
            u = u.trim();
            if (!u.startsWith("http")) continue;
            HttpURLConnection con = null;
            try {
                con = (HttpURLConnection) new URL(u + (u.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis()).openConnection();
                con.setConnectTimeout(15000);
                con.setReadTimeout(30000);
                con.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) NetatmoTemp");
                if (con.getResponseCode() != 200) continue;
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in = con.getInputStream()) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0 && bos.size() < 20_000_000) bos.write(buf, 0, n);
                }
                byte[] data = bos.toByteArray();
                List<Bitmap> frames = new ArrayList<>();
                boolean gif = data.length > 6 && data[0] == 'G' && data[1] == 'I' && data[2] == 'F';
                @SuppressWarnings("deprecation")
                android.graphics.Movie mv = gif ? android.graphics.Movie.decodeByteArray(data, 0, data.length) : null;
                if (mv != null && mv.duration() > 0 && mv.width() > 0 && mv.height() > 0) {
                    if (th == 0) th = Math.max(1, Math.round(width * (float) mv.height() / mv.width()));
                    int n = Math.max(1, Math.min(MAX_ANIM_FRAMES, (mv.duration() + 69) / 70));
                    for (int k = 0; k < n; k++) {
                        Bitmap f = Bitmap.createBitmap(width, th, Bitmap.Config.RGB_565); // la mitad de memoria
                        Canvas cv = new Canvas(f);
                        cv.drawColor(0xFF000000);
                        cv.scale(width / (float) mv.width(), th / (float) mv.height());
                        mv.setTime((k * 70) % mv.duration());
                        mv.draw(cv, 0, 0);
                        frames.add(f);
                    }
                } else {
                    Bitmap b = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (b == null) continue;
                    if (th == 0) th = Math.max(1, Math.round(width * (float) b.getHeight() / b.getWidth()));
                    frames.add(Bitmap.createScaledBitmap(b, width, th, true));
                }
                out.add(frames);
            } catch (Exception ignored) {
            } finally {
                if (con != null) con.disconnect();
            }
        }
        return out;
    }

    private static Bitmap stack(Bitmap top, Bitmap bottom) {
        Bitmap r = Bitmap.createBitmap(bottom.getWidth(), top.getHeight() + bottom.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(r);
        c.drawBitmap(top, 0, 0, null);
        c.drawBitmap(bottom, 0, top.getHeight(), null);
        return r;
    }

    /** ¿Está el sol sobre el horizonte? (altura > -0,833°, como el orto y el ocaso oficiales; fórmulas de la NOAA). */
    static boolean sunUp(double lat, double lon, long ms) {
        double jd = ms / 86400000.0 + 2440587.5, t = (jd - 2451545.0) / 36525.0;
        double l0 = (280.46646 + t * (36000.76983 + 0.0003032 * t)) % 360;
        double m = Math.toRadians(357.52911 + t * (35999.05029 - 0.0001537 * t));
        double e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t);
        double c = Math.sin(m) * (1.914602 - t * (0.004817 + 0.000014 * t))
                + Math.sin(2 * m) * (0.019993 - 0.000101 * t) + Math.sin(3 * m) * 0.000289;
        double omega = Math.toRadians(125.04 - 1934.136 * t);
        double lambda = Math.toRadians(l0 + c - 0.00569 - 0.00478 * Math.sin(omega));
        double eps = Math.toRadians(23 + (26 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60) / 60
                + 0.00256 * Math.cos(omega));
        double decl = Math.asin(Math.sin(eps) * Math.sin(lambda));
        double y = Math.tan(eps / 2) * Math.tan(eps / 2), l0r = Math.toRadians(l0);
        double eqTime = 4 * Math.toDegrees(y * Math.sin(2 * l0r) - 2 * e * Math.sin(m)
                + 4 * e * y * Math.sin(m) * Math.cos(2 * l0r) - 0.5 * y * y * Math.sin(4 * l0r)
                - 1.25 * e * e * Math.sin(2 * m)); // minutos
        double utcMin = ((ms % 86400000L) + 86400000L) % 86400000L / 60000.0;
        double ha = Math.toRadians((utcMin + eqTime + 4 * lon) / 4 - 180);
        double la = Math.toRadians(lat);
        double elev = Math.toDegrees(Math.asin(Math.sin(la) * Math.sin(decl) + Math.cos(la) * Math.cos(decl) * Math.cos(ha)));
        return elev > -0.833;
    }

    private volatile Bitmap lastBannerStill;

    private Uri makeBanner(boolean share) {
        return makeBanner(share, "banner.gif");
    }

    private Uri makeBanner(boolean share, String fileName) {
        try {
            if (Double.isNaN(lastTempValue)) return null;
            Locale l = Locale.getDefault();
            WeatherClient.Forecast fc = forecast;
            String icon = fc == null ? null : WeatherClient.icon(fc.code, fc.day);
            double wind = lcdWind;
            String wdir = lcdWindDir;
            if (Double.isNaN(wind) && fc != null) {
                wind = fc.curWind;
                wdir = Double.isNaN(fc.curWindDir) ? "" : compass(fc.curWindDir);
            }
            // Banner moderno: condiciones actuales y previsión 24 h, fijo; encima rotan las cámaras.
            ModernBanner.Data d = new ModernBanner.Data();
            d.place = lcdStreet;
            // Hora de publicación (la de generar el GIF), no la del dato.
            d.time = new java.text.SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(new Date());
            if (history != null) {
                double[] td = history.statsToday();
                if (td != null) {
                    boolean cur = !Double.isNaN(lastTempValue) && !lastIsEstimate;
                    d.stMin = cur ? Math.min(td[0], lastTempValue) : td[0];
                    d.stMax = cur ? Math.max(td[1], lastTempValue) : td[1];
                }
            }
            d.temp = lastTempValue;
            d.humidity = lcdHumidity;
            d.pressure = lcdPressure;
            d.wind = wind;
            d.windDir = wdir == null ? "" : wdir;
            if (history != null) {
                double[] dt = history.change(false);
                d.change1h = dt[0];
                d.change24h = dt[1];
                d.rain24 = history.rain24();
            }
            if (fc != null) {
                d.code = fc.code;
                d.day = fc.day;
                d.hours = fc.hours;
                d.temps = fc.temps;
                d.probs = fc.probs;
                d.codes = fc.codes;
                d.days = fc.days;
                d.dDates = fc.dDates;
                d.dCodes = fc.dCodes;
                d.dProbs = fc.dProbs;
                d.dMax = fc.dMax;
                d.dMin = fc.dMin;
                d.dRain = fc.dRain;
            }
            final int W = 900;
            // Tema: 0 normal, 1 navideño, 2 automático (navideño del 15 de diciembre al 7 de enero).
            SharedPreferences tp = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
            int theme = tp.getInt("theme", tp.getBoolean("xmas", true) ? 2 : 0);
            boolean xmasOn = theme == 1 || (theme == 2 && Xmas.active(0));
            d.festive = xmasOn;
            Bitmap banner = ModernBanner.render(d, W);
            // Abajo se alternan el tiempo actual y la previsión por días (~6 s cada uno).
            Bitmap week = d.dDates != null && d.dDates.length > 0 ? ModernBanner.renderWeek(d, W) : null;
            List<List<Bitmap>> cams = fetchCams(W);
            // 1 de enero: felicitación del año nuevo en la rotación de imágenes.
            if (NewYear.today()) {
                int th = cams.isEmpty() ? Math.round(W * 9 / 16f) : cams.get(0).get(0).getHeight();
                String brand = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getString("brand", "MeteoEnsanche");
                cams.add(0, NewYear.frames(W, th, brand, java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)));
            }
            // Navidad: franja con luces, nieve y mensaje según el tiempo encima del banner.
            List<Bitmap> xb = null, xw = null;
            if (xmasOn) {
                String msg = Xmas.message(d.code, d.temp, d.probs);
                xb = Xmas.frames(banner, msg);
                if (week != null) xw = Xmas.frames(week, msg);
                banner = xb.get(0);
                if (week != null) week = xw.get(0);
            }
            lastBannerStill = cams.isEmpty() ? banner : stack(cams.get(0).get(0), banner);
            byte[] gif;
            if (cams.isEmpty() && xb != null) {
                // Sin cámaras: cada página ~6 s, con las luces y la nieve en movimiento.
                List<Bitmap> fr = new ArrayList<>();
                for (int k = 0; k < 12; k++) fr.add(xb.get(k % Xmas.PHASES));
                if (xw != null) for (int k = 0; k < 12; k++) fr.add(xw.get(k % Xmas.PHASES));
                gif = GifWriter.encode(fr, 50);
            } else if (cams.isEmpty()) {
                List<Bitmap> one = new ArrayList<>();
                one.add(banner);
                if (week != null) one.add(week);
                gif = GifWriter.encode(one, week != null ? 600 : 100);
            } else {
                // Foto: ~3 s fija; GIF animado: lo que dure (hasta ~4 s). Transición de ~1,5 s.
                int speed = 42, trans = cams.size() > 1 ? (W + speed - 1) / speed : 0, cycle = 0;
                int[] holds = new int[cams.size()];
                for (int i = 0; i < cams.size(); i++) {
                    holds[i] = Math.max(43, cams.get(i).size());
                    cycle += holds[i] + trans;
                }
                // Vueltas completas de cámaras que cubran las dos páginas de abajo, para que el GIF
                // se repita sin saltos.
                int block = 86, total = cycle;
                if (week != null) total = cycle * (int) Math.ceil(2.0 * block / cycle);
                int half = total / 2;
                List<Bitmap> frames = new ArrayList<>();
                for (int i = 0; i < total; i++) {
                    boolean top = week == null || i < half;
                    List<Bitmap> xs = top ? xb : xw;
                    // Con Navidad, la franja cambia cada ~0,4 s (6 fotogramas).
                    frames.add(xs != null ? xs.get((i / 6) % Xmas.PHASES) : top ? banner : week);
                }
                gif = GifWriter.encodeAnimatedTops(frames, 7, cams, holds, speed);
            }
            lastGifBytes = gif;
            Uri uri = GifWriter.save(this, gif, fileName);
            if (share) {
                Intent send = new Intent(Intent.ACTION_SEND)
                        .setType("image/gif")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "Compartir GIF").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            return uri;
        } catch (Throwable e) {
            AppLog.add(this, "ERROR GIF (" + fileName + "): " + e.getClass().getSimpleName() + ": " + e.getMessage());
            if (android.os.Build.VERSION.SDK_INT < 29 && String.valueOf(e.getMessage()).contains("Permission denied")) {
                // Tras reinstalar en Android 9 o anterior se pierde el permiso de almacenamiento: avisar.
                Notification pn = new Notification.Builder(this, REPORT_CHANNEL)
                        .setSmallIcon(android.R.drawable.stat_notify_error)
                        .setContentTitle("NetatmoTemp no puede guardar el GIF")
                        .setContentText("Falta el permiso de almacenamiento: toca para abrir la app y concederlo")
                        .setAutoCancel(true)
                        .setContentIntent(PendingIntent.getActivity(this, 4601, new Intent(this, MainActivity.class),
                                PendingIntent.FLAG_IMMUTABLE))
                        .build();
                getSystemService(NotificationManager.class).notify(4601, pn);
            }
            getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit()
                    .putString("last_error", DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date())
                            + " · GIF: " + e.getClass().getSimpleName() + ": " + e.getMessage()).apply();
            return null;
        }
    }

    // --- Publicación programada en X: a las horas elegidas se prepara el GIF y un aviso que abre X ---
    static final String ACTION_ALERT_NOW = "com.tempcercana.ALERT_NOW";
    static final String ACTION_PRED = "com.tempcercana.PRED";
    static final String ACTION_PRED_NOW = "com.tempcercana.PRED_NOW";
    static final String PRED_FILE = "prediccion.txt";
    static final String DEFAULT_PRED_TIMES = "07:30, 15:00";
    static final String DEFAULT_PRED_PLACE = "#Alcorcón";

    private PendingIntent predAlarmIntent() {
        return PendingIntent.getForegroundService(this, 12, new Intent(this, TempService.class).setAction(ACTION_PRED),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Próxima hora de la previsión en texto (por defecto 07:30 y 15:00). */
    private void schedulePred() {
        AlarmManager am = getSystemService(AlarmManager.class);
        am.cancel(predAlarmIntent());
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (!p.getBoolean("pred_enabled", true)) { p.edit().remove("pred_next").apply(); return; }
        long now = System.currentTimeMillis(), next = Long.MAX_VALUE;
        for (String part : p.getString("pred_times", DEFAULT_PRED_TIMES).split("[,;\\s]+")) {
            String[] hm = part.trim().split("[:.h]");
            try {
                int h = Integer.parseInt(hm[0].trim()), m = hm.length > 1 && !hm[1].isEmpty() ? Integer.parseInt(hm[1].trim()) : 0;
                if (h < 0 || h > 23 || m < 0 || m > 59) continue;
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.set(java.util.Calendar.HOUR_OF_DAY, h);
                cal.set(java.util.Calendar.MINUTE, m);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                if (cal.getTimeInMillis() <= now + 30_000) cal.add(java.util.Calendar.DAY_OF_MONTH, 1);
                next = Math.min(next, cal.getTimeInMillis());
            } catch (Exception ignored) {}
        }
        if (next == Long.MAX_VALUE) { p.edit().remove("pred_next").apply(); return; }
        p.edit().putString("pred_next", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(next))).apply();
        try {
            boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, predAlarmIntent());
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, predAlarmIntent());
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, predAlarmIntent());
        }
    }

    /** Escribe prediccion.txt (tuit con la previsión del día en Alcorcón) y lo copia al portapapeles. */
    private void makePrediction() {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        android.os.PowerManager.WakeLock wl = null;
        try {
            wl = getSystemService(android.os.PowerManager.class).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "tempcercana:pred");
            wl.acquire(2 * 60_000L);
            double[] at = NetatmoClient.parseCoords(p.getString("pred_coords", ""));
            if (at == null) at = new double[]{40.3458, -3.8249}; // Alcorcón (centro)
            String place = p.getString("pred_place", DEFAULT_PRED_PLACE).trim();
            String txt = DayForecast.text(DayForecast.fetch(at[0], at[1]), place);
            if (txt == null) throw new Exception("sin datos de previsión");
            GifWriter.saveDownload(this, txt.getBytes("UTF-8"), PRED_FILE, "text/plain");
            p.edit().putString("pred_text", txt).putLong("pred_last", System.currentTimeMillis()).apply();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Previsión", txt));
                } catch (Exception ignored) {}
            });
            AppLog.add(this, "Previsión del día guardada en Descargas/NetatmoTemp/" + PRED_FILE + " y copiada al portapapeles");
        } catch (Exception e) {
            AppLog.add(this, "Previsión del día: " + e.getMessage());
        } finally {
            if (wl != null && wl.isHeld()) wl.release();
        }
    }

    static final String ACTION_X = "com.tempcercana.XPOST";
    static final int X_NOTIF_ID = 5;
    private volatile boolean pendingX = false;

    private PendingIntent xAlarmIntent() {
        return PendingIntent.getForegroundService(this, 11, new Intent(this, TempService.class).setAction(ACTION_X),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Programa la próxima hora de la lista (p. ej. "09:00, 14:00, 21:00"); la cancela si está desactivado. */
    private void scheduleX() {
        AlarmManager am = getSystemService(AlarmManager.class);
        am.cancel(xAlarmIntent());
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (!p.getBoolean("x_enabled", false)) { p.edit().remove("x_next").apply(); AppLog.add(this, "Horas programadas: desactivadas"); return; }
        long now = System.currentTimeMillis(), next = Long.MAX_VALUE;
        for (String part : p.getString("x_times", "09:00, 14:00, 21:00").split("[,;\\s]+")) {
            String[] hm = part.trim().split("[:.h]");
            try {
                int h = Integer.parseInt(hm[0].trim()), m = hm.length > 1 && !hm[1].isEmpty() ? Integer.parseInt(hm[1].trim()) : 0;
                if (h < 0 || h > 23 || m < 0 || m > 59) continue;
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.set(java.util.Calendar.HOUR_OF_DAY, h);
                cal.set(java.util.Calendar.MINUTE, m);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                if (cal.getTimeInMillis() <= now + 30_000) cal.add(java.util.Calendar.DAY_OF_MONTH, 1);
                next = Math.min(next, cal.getTimeInMillis());
            } catch (Exception ignored) {}
        }
        if (next == Long.MAX_VALUE) { p.edit().remove("x_next").apply(); AppLog.add(this, "Horas programadas: ninguna hora válida en \"" + p.getString("x_times", "") + "\""); return; }
        p.edit().putString("x_next", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(next))).apply();
        AppLog.add(this, "Horas programadas: próxima " + p.getString("x_next", ""));
        try {
            boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, xAlarmIntent());
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, xAlarmIntent());
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, xAlarmIntent());
        }
    }

    /**
     * Texto del tuit (máx. 280 caracteres de X): "Ahora tenemos X °C en <lugar>, N grados más/menos
     * que ayer a esta hora. En las próximas horas se prevé <cielo>, con temperaturas que … #tiempo".
     */
    private String legacyTweetText() {
        Locale l = new Locale("es", "ES");
        WeatherClient.Forecast fc = forecast;
        String where = tweetPlace();
        // Diferencia con ayer: del histórico; si no hay dato de hace 24 h, de Open-Meteo (modelo).
        double d = Double.NaN;
        if (history != null) d = history.change(false)[1];
        if (Double.isNaN(d) && lastFixLoc != null) {
            try { d = WeatherClient.yesterdayDelta(lastFixLoc.getLatitude(), lastFixLoc.getLongitude()); }
            catch (Exception ignored) {}
        }
        String now = String.format(l, "A las %s tenemos %.1f °C",
                new java.text.SimpleDateFormat("HH:mm", l).format(new Date()), lastTempValue);
        String place = where.isEmpty() ? "" : " en " + where;
        String vsYesterday = "";
        if (!Double.isNaN(d)) {
            double ad = Math.abs(d);
            if (ad < 0.5) vsYesterday = ", prácticamente lo mismo que ayer a esta hora";
            else vsYesterday = String.format(l, ", %.1f %s %s que ayer a esta hora", ad,
                    Math.round(ad * 10) == 10 ? "grado" : "grados", d > 0 ? "más" : "menos");
        }
        String sky = "", temps = "", rain = "";
        if (fc != null && fc.temps != null && fc.temps.length > 2) {
            int n = Math.min(13, fc.temps.length);
            // Cielo: el estado más repetido en las próximas 12 h.
            java.util.Map<String, Integer> count = new java.util.HashMap<>();
            String best = "";
            int bc = 0;
            for (int i = 1; i < n; i++) {
                String dsc = skyPhrase(fc.codes == null ? -1 : fc.codes[i]);
                if (dsc.isEmpty()) continue;
                int c = count.merge(dsc, 1, Integer::sum);
                if (c > bc) { bc = c; best = dsc; }
            }
            sky = best;
            double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
            int imn = -1, imx = -1, ip = -1, pmax = 0;
            for (int i = 1; i < n; i++) {
                double v = fc.temps[i];
                if (!Double.isNaN(v)) {
                    if (v < mn) { mn = v; imn = i; }
                    if (v > mx) { mx = v; imx = i; }
                }
                if (fc.probs != null && fc.probs[i] > pmax) { pmax = fc.probs[i]; ip = i; }
            }
            if (imn >= 0 && mn < lastTempValue - 1 && (imx < 0 || mx <= lastTempValue + 1 || imn < imx))
                temps = String.format(l, "temperaturas que bajarán hasta %.0f °C hacia las %02d:00", mn, fc.hours[imn]);
            else if (imx >= 0 && mx > lastTempValue + 1)
                temps = String.format(l, "temperaturas que subirán hasta %.0f °C hacia las %02d:00", mx, fc.hours[imx]);
            else if (imn >= 0)
                temps = String.format(l, "temperaturas estables en torno a %.0f °C", (mn + mx) / 2);
            if (pmax >= 30 && ip >= 0) rain = String.format(l, " y probabilidad de lluvia del %d %% hacia las %02d:00", pmax, fc.hours[ip]);
        }
        String forecastTxt = "";
        if (!sky.isEmpty() || !temps.isEmpty()) {
            forecastTxt = " En las próximas horas se prevé " + (sky.isEmpty() ? "" : sky)
                    + (!sky.isEmpty() && !temps.isEmpty() ? ", con " : (sky.isEmpty() ? "" : ""))
                    + (sky.isEmpty() && !temps.isEmpty() ? "que haya " : "") + temps;
        }
        String tag = " #tiempo";
        String precip = precipSentence(l), stats = statsSentence(l);
        // Por orden, lo que se quita si no cabe: hashtag, estadísticas, previsión de lluvia,
        // precipitación caída y, por último, el lugar.
        String[][] tries = {
                {place, rain, tag, precip, stats}, {place, rain, "", precip, stats}, {place, rain, "", precip, ""},
                {place, "", "", precip, ""}, {place, "", "", "", ""}, {"", "", "", "", ""}};
        for (String[] tr : tries) {
            String txt = now + tr[0] + vsYesterday + "." + tr[3] + forecastTxt + tr[1]
                    + (forecastTxt.isEmpty() ? "" : ".") + tr[4] + tr[2];
            if (xLength(txt) <= 280) return txt;
        }
        String txt = now + vsYesterday + ".";
        return txt.length() > 280 ? txt.substring(0, 280) : txt;
    }

    private static String skyPhrase(int code) {
        if (code == 0) return "cielo despejado";
        if (code == 1) return "cielo poco nuboso";
        if (code == 2) return "cielo parcialmente nublado";
        if (code == 3) return "cielo cubierto";
        String dsc = WeatherClient.describe(code);
        return dsc.isEmpty() ? "" : dsc.toLowerCase(new Locale("es", "ES"));
    }

    /** Longitud aproximada para X: los caracteres fuera del plano básico (emoji) cuentan doble. */
    private static int xLength(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            n += (cp > 0x2000) ? 2 : 1;
            i += Character.charCount(cp);
        }
        return n;
    }

    /** Crea el GIF con el último dato y avisa con un botón que abre X con el GIF y el texto ya puestos. */
    private void prepareX() {
        // Mantener el móvil despierto mientras se descargan las cámaras y se hace el GIF.
        PowerManager.WakeLock wl = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netatmotemp:x");
        wl.acquire(300_000L);
        try {
            prepareXLocked();
        } catch (Throwable e) {
            xStatus("error: " + e.getClass().getSimpleName() + " " + e.getMessage());
            scheduleX();
        } finally {
            if (wl.isHeld()) wl.release();
        }
    }

    /**
     * Abre una pantalla desde segundo plano. Desde Android 15 el permiso "Mostrar sobre otras
     * aplicaciones" solo vale si la app tiene una ventana superpuesta visible: se pone una diminuta
     * e invisible al tacto, se abre la pantalla y se quita a los pocos segundos.
     */
    private void launchFromBackground(Intent i) {
        main.post(() -> {
            android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
            android.view.View v = new android.view.View(this);
            v.setBackgroundColor(0x01000000);
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(2, 2,
                    android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            boolean added = false;
            try { wm.addView(v, lp); added = true; } catch (Exception e) {
                xStatus("no se pudo poner la ventana superpuesta: " + e.getClass().getSimpleName());
            }
            final boolean fAdded = added;
            main.postDelayed(() -> {
                try { startActivity(i); } catch (Exception e) {
                    xStatus("no se pudo abrir X solo: " + e.getClass().getSimpleName() + " " + e.getMessage());
                }
            }, 400);
            main.postDelayed(() -> { if (fAdded) try { wm.removeView(v); } catch (Exception ignored) {} }, 6000);
        });
    }

    private void xStatus(String msg) {
        AppLog.add(this, "Programado: " + msg);
        getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit().putString("x_status",
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date()) + " · " + msg).apply();
    }

    /** Hora programada más reciente que ya ha pasado (o 0). */
    private long lastXSlot(long now) {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        long best = 0;
        for (String part : p.getString("x_times", "09:00, 14:00, 21:00").split("[,;\\s]+")) {
            String[] hm = part.trim().split("[:.h]");
            try {
                int h = Integer.parseInt(hm[0].trim()), m = hm.length > 1 && !hm[1].isEmpty() ? Integer.parseInt(hm[1].trim()) : 0;
                if (h < 0 || h > 23 || m < 0 || m > 59) continue;
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.setTimeInMillis(now);
                cal.set(java.util.Calendar.HOUR_OF_DAY, h);
                cal.set(java.util.Calendar.MINUTE, m);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                if (cal.getTimeInMillis() > now) cal.add(java.util.Calendar.DAY_OF_MONTH, -1);
                best = Math.max(best, cal.getTimeInMillis());
            } catch (Exception ignored) {}
        }
        return best;
    }

    /** Si la alarma de X no ha llegado (Android la ha retrasado o perdido), hacerlo en la siguiente actualización. */
    private void catchUpX() {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (!p.getBoolean("x_enabled", false)) return;
        long now = System.currentTimeMillis(), slot = lastXSlot(now);
        if (slot > 0 && now - slot < 45 * 60_000L && p.getLong("x_done_slot", 0) < slot) prepareX();
    }

    private void prepareXLocked() {
        if (Double.isNaN(lastTempValue)) {
            // Sin dato de Netatmo (sin conexión, token caducado…): usar la temperatura estimada de
            // Open-Meteo para no quedarse sin GIF a la hora programada.
            Location loc = lastFixLoc;
            if (loc == null) {
                try {
                    android.location.LocationManager lm = getSystemService(android.location.LocationManager.class);
                    for (String prov : lm.getProviders(true)) {
                        @SuppressWarnings("MissingPermission") Location l2 = lm.getLastKnownLocation(prov);
                        if (l2 != null && (loc == null || l2.getTime() > loc.getTime())) loc = l2;
                    }
                } catch (Exception ignored) {}
            }
            if (loc == null || !showEstimate(loc)) {
                pendingX = true;
                xStatus("sin dato de temperatura (Netatmo no responde y no hay ubicación); se hará con el primer dato");
                scheduleX();
                return;
            }
        }
        pendingX = false;
        getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit()
                .putLong("x_done_slot", lastXSlot(System.currentTimeMillis())).apply();
        xStatus("haciendo el GIF…");
        // A las horas programadas: el GIF se deja siempre en el mismo fichero (se sobrescribe).
        Uri uri = makeBanner(false, X_FILE);
        if (uri == null) uri = makeBanner(false, X_FILE); // segundo intento
        scheduleX();
        xStatus(uri != null ? "GIF guardado en Imágenes/NetatmoTemp/" + X_FILE : "no se pudo hacer el GIF");
        // Texto del tuit, literal, en un fichero junto a una copia del GIF (Descargas/NetatmoTemp).
        String text = tweetText();
        String report = hourlyReport(text);
        StringBuilder t = new StringBuilder(text);
        try {
            byte[] gif = lastGifBytes;
            if (gif != null) GifWriter.saveDownload(this, gif, X_FILE, "image/gif");
            GifWriter.saveDownload(this, text.getBytes("UTF-8"), X_TEXT_FILE, "text/plain");
            GifWriter.saveDownload(this, report.getBytes("UTF-8"), "informe.txt", "text/plain");
            xStatus((uri != null ? "GIF guardado" : "sin GIF") + "; texto y GIF en Descargas/NetatmoTemp/");
            // El informe también al portapapeles (escribir en él está permitido desde segundo plano).
            final boolean gifOk = uri != null;
            main.post(() -> {
                try {
                    getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                            android.content.ClipData.newPlainText("Informe meteorológico", report));
                    xStatus((gifOk ? "GIF guardado" : "sin GIF")
                            + "; texto, informe y GIF en Descargas/NetatmoTemp/; informe horario (tuit) copiado al portapapeles");
                } catch (Exception e) {
                    xStatus("GIF y texto guardados; no se pudo copiar al portapapeles: " + e.getClass().getSimpleName());
                }
            });
        } catch (Exception e) {
            xStatus("no se pudo guardar el texto: " + e.getClass().getSimpleName() + " " + e.getMessage());
        }

        // El texto se deja en el portapapeles (X ignora el texto que acompaña a un GIF compartido).
        getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).edit()
                .putString("x_text", t.toString()).putString("x_uri", uri == null ? "" : uri.toString()).apply();
    }

    /**
     * Presión: siempre de la estación más cercana que no sea la elegida (su barómetro da un valor erróneo).
     * Viento y lluvia: si la estación no los mide, de la estación cercana más próxima con dato reciente.
     */
    private void fillFromNeighbours(NetatmoClient.Station s, double lat, double lon) {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        try {
            NetatmoClient.Station ps = NetatmoClient.nearestWith(this, lat, lon, "pressure", s.id);
            if (ps != null) {
                s.pressure = ps.pressure;
                String src = ps.id == null ? "" : ps.id;
                if (!src.equals(p.getString("pres_src", ""))) {
                    p.edit().putString("pres_src", src).putLong("pres_since", System.currentTimeMillis()).apply();
                    AppLog.add(this, String.format(Locale.getDefault(), "Presión: estación a %.0f m (%.1f hPa)", ps.distanceM, ps.pressure));
                }
            } else {
                s.pressure = Double.NaN; // mejor sin dato que con el del barómetro erróneo
            }
        } catch (Exception e) {
            s.pressure = Double.NaN;
        }
        WeatherClient.Forecast fc = forecastFor(lat, lon);
        lcdRainFrom = "";
        if (Double.isNaN(s.rain60) && Double.isNaN(s.rain24) && Double.isNaN(s.rainLive)) {
            try {
                NetatmoClient.Station r = NetatmoClient.nearestWith(this, lat, lon, "rain");
                if (r != null) { s.rain60 = r.rain60; s.rain24 = r.rain24; s.rainLive = r.rainLive; lcdRainFrom = r.id; }
            } catch (Exception ignored) {}
        }
        if (Double.isNaN(s.windStrength)) {
            try {
                NetatmoClient.Station w = NetatmoClient.nearestWith(this, lat, lon, "wind");
                if (w != null) {
                    s.windStrength = w.windStrength; s.windAngle = w.windAngle;
                    s.gustStrength = w.gustStrength; s.gustAngle = w.gustAngle;
                }
            } catch (Exception ignored) {}
        }
        // Con estación fija, el viento (velocidad, racha y dirección) siempre de Open-Meteo en su posición.
        lcdWindFrom = "";
        if (!p.getString("fixed_station", "").trim().isEmpty()) {
            WeatherClient.Forecast fw = (Double.isNaN(s.lat) || s.lat == 0) ? fc : forecastFor(s.lat, s.lon);
            if (fw != null && !Double.isNaN(fw.curWind)) {
                s.windStrength = fw.curWind;
                s.windAngle = fw.curWindDir;
                s.gustStrength = fw.curGust;
                s.gustAngle = fw.curWindDir;
                lcdWindFrom = "openmeteo";
            }
        }
        // Último recurso para cada dato: Open-Meteo (modelo).
        if (fc != null) {
            if (Double.isNaN(s.pressure) && !Double.isNaN(fc.curPres)) {
                s.pressure = fc.curPres;
                if (!"openmeteo".equals(p.getString("pres_src", "")))
                    p.edit().putString("pres_src", "openmeteo").putLong("pres_since", System.currentTimeMillis()).apply();
            }
            if (Double.isNaN(s.humidity)) s.humidity = fc.curHum;
            if (Double.isNaN(s.windStrength)) {
                s.windStrength = fc.curWind;
                s.windAngle = fc.curWindDir;
                s.gustStrength = fc.curGust;
            }
            if (Double.isNaN(s.rain60) && Double.isNaN(s.rain24) && Double.isNaN(s.rainLive)) {
                s.rain60 = fc.curPrecip;
                lcdRainFrom = "openmeteo";
                long now = System.currentTimeMillis();
                if (now - rainModelAt > 30 * 60_000L) {
                    try { rainModelToday = WeatherClient.rainTodaySoFar(lat, lon); rainModelAt = now; } catch (Exception ignored) {}
                }
                s.rain24 = rainModelToday;
            }
        }
    }

    private volatile String lcdWindFrom = "";

    /** Previsión de Open-Meteo de menos de 30 min y a menos de 3 km (la pide si hace falta). */
    private WeatherClient.Forecast forecastFor(double lat, double lon) {
        WeatherClient.Forecast f = forecast;
        float[] d = new float[1];
        if (f != null) Location.distanceBetween(f.lat, f.lon, lat, lon, d);
        if (f == null || System.currentTimeMillis() - f.fetchedAt > 30 * 60_000L || d[0] > 3000) {
            try { forecast = f = WeatherClient.fetch(lat, lon); } catch (Exception ignored) {}
        }
        return f;
    }

    private volatile double rainModelToday = Double.NaN;
    private volatile long rainModelAt = 0;

    private volatile String lcdRainFrom = "";

    static final String ALERT_GIF = "alerta.gif", ALERT_TXT = "alerta.txt";

    /** Comprueba los avisos de AEMET como mucho cada 30 min (en el hilo de trabajo). */
    private void maybeCheckAlerts() {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (!p.getBoolean("alert_enabled", true)) return;
        long now = System.currentTimeMillis();
        if (now - p.getLong("alert_last_check", 0) < 30 * 60_000L) return;
        p.edit().putLong("alert_last_check", now).apply();
        try { checkAlerts(false); } catch (Exception e) { AppLog.add(this, "Avisos de AEMET: " + e.getMessage()); }
    }

    /**
     * Lee los avisos de la zona; si hay uno nuevo (o sube de nivel) genera alerta.gif y alerta.txt, los copia
     * y avisa. Guarda la cabecera para el informe programado.
     */
    void checkAlerts(boolean force) throws Exception {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        String zone = p.getString("alert_zone", Alerts.DEFAULT_ZONE).trim().toUpperCase(Locale.ROOT);
        List<Alerts.Alert> all = Alerts.fetch(this, zone.isEmpty() ? Alerts.DEFAULT_ZONE : zone);
        long now = System.currentTimeMillis();
        // Cabecera: avisos en vigor o que empiezan en las próximas 24 h.
        StringBuilder hdr = new StringBuilder();
        long until = 0;
        for (Alerts.Alert a : all) {
            if (a.onset > now + 24 * 3600_000L) continue;
            if (hdr.length() > 0) hdr.append("\n");
            hdr.append("⚠️").append(a.levelEmoji()).append(" Aviso ").append(a.levelName()).append(" por ").append(a.typeName())
                    .append(" · ").append(Alerts.when(a));
            until = Math.max(until, a.expires);
        }
        p.edit().putString("alert_header", hdr.toString()).putLong("alert_until", until).apply();
        if (all.isEmpty()) {
            if (!p.getString("alert_seen", "{}").equals("{}")) AppLog.add(this, "Avisos de AEMET: ya no hay avisos en " + zone);
            p.edit().putString("alert_seen", "{}").apply();
            if (force) AppLog.add(this, "Avisos de AEMET: ninguno en vigor en " + zone);
            return;
        }
        org.json.JSONObject seen = new org.json.JSONObject(p.getString("alert_seen", "{}"));
        org.json.JSONObject nowSeen = new org.json.JSONObject();
        boolean fresh = force;
        for (Alerts.Alert a : all) {
            String key = a.id.isEmpty() ? a.type + "|" + a.onset : a.id;
            if (seen.optInt(key, 0) < a.level) fresh = true;
            nowSeen.put(key, a.level);
        }
        p.edit().putString("alert_seen", nowSeen.toString()).apply();
        AppLog.add(this, "Avisos de AEMET en " + all.get(0).zone + ": " + all.size() + (fresh ? " (nuevo)" : " (ya publicado)"));
        if (!fresh) return;

        String tag = tweetPlace();
        byte[] gif = GifWriter.encode(AlertGif.frames(all, tag), 60);
        GifWriter.saveDownload(this, gif, ALERT_GIF, "image/gif");
        String txt = alertTweet(all, tag);
        GifWriter.saveDownload(this, txt.getBytes("UTF-8"), ALERT_TXT, "text/plain");
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("Aviso", txt));
            } catch (Exception ignored) {}
        });
        Alerts.Alert top = all.get(0);
        try {
            Notification n = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(Icon.createWithBitmap(thermometerIcon()))
                    .setContentTitle("⚠️ Aviso " + top.levelName() + " por " + top.typeName())
                    .setContentText(top.zone + " · " + Alerts.when(top))
                    .setStyle(new Notification.BigTextStyle().bigText(txt))
                    .setAutoCancel(true)
                    .build();
            getSystemService(NotificationManager.class).notify(4401, n);
        } catch (Exception ignored) {}
        AppLog.add(this, "Aviso " + top.levelName() + " por " + top.typeName() + ": guardados " + ALERT_GIF + " y " + ALERT_TXT);
    }

    private String alertHeader() {
        SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        if (p.getLong("alert_until", 0) < System.currentTimeMillis()) return "";
        return p.getString("alert_header", "");
    }

    private static String alertTweet(List<Alerts.Alert> all, String tag) {
        Alerts.Alert a = all.get(0);
        String head = "⚠️" + a.levelEmoji() + " Aviso " + a.levelName() + " por " + a.typeName()
                + (tag.isEmpty() ? "" : " en " + tag) + (a.zone.isEmpty() ? "" : " (" + a.zone + ")");
        String when = "🕒 " + AlertGif.cap1(Alerts.when(a));
        String more = all.size() > 1 ? "➕ " + (all.size() - 1) + " aviso(s) más: " + joinTypes(all) : "";
        String foot = "Fuente: AEMET #Aviso" + AlertGif.cap1(a.levelName());
        String desc = a.description.isEmpty() ? a.headline : a.description;
        for (int cut = 400; cut >= 0; cut -= 10) {
            String d = desc.length() > cut ? (cut == 0 ? "" : desc.substring(0, cut).trim() + "…") : desc;
            StringBuilder b = new StringBuilder(head).append("\n").append(when);
            if (!d.isEmpty()) b.append("\n").append(a.typeEmoji()).append(" ").append(d);
            if (!more.isEmpty()) b.append("\n").append(more);
            b.append("\n").append(foot);
            if (xLength(b.toString()) <= 280) return b.toString();
        }
        return head + "\n" + when;
    }

    private static String joinTypes(List<Alerts.Alert> all) {
        StringBuilder b = new StringBuilder();
        for (int i = 1; i < all.size(); i++) {
            if (b.length() > 0) b.append(", ");
            b.append(all.get(i).typeName()).append(" (").append(all.get(i).levelName()).append(")");
        }
        return b.toString();
    }

    /** Texto del tuit y del informe: formato de ficha (hora, estado, temperatura, humedad, presión, lluvia…). */
    private String tweetText() {
        return statusText();
    }

    private String hourlyReport(String tweet) {
        return tweet;
    }

    private static String arrow(double d) {
        return d > 0.05 ? "↗️" : d < -0.05 ? "↘️" : "➡️";
    }

    /**
     * 🕒 |12:06H| 🌫️
     * #Alcorcón
     * 🌡️ 9.8° |(↗️0.7°) ↘️1H |(↘️3.7°) ↘️24 horas
     * Sensación term 🌬️🌡️ 9.1°
     * 💧 81%
     * 📉 (↘️↘️↘️) ↘️24H
     * 🌧️   0.0mm |(0.0mm) ↘️1H|0.0mm mes|104.6mm año|
     * 💨 1.9Km/h N
     *
     * 🔺13.2° 10:24 AM
     * 🔻3.8° 8:19 AM
     */
    private String statusText() {
        Locale us = Locale.US;
        WeatherClient.Forecast fc = forecast;
        double t = lastTempValue;
        String icon = fc != null ? WeatherClient.emoji(fc.code, fc.day) : "";
        String head = "🕒 |" + new java.text.SimpleDateFormat("HH:mm", us).format(new Date()) + "H|" + (icon.isEmpty() ? "" : " " + icon);
        String place = tweetPlace();
        String alertHead = alertHeader();
        if (!alertHead.isEmpty()) head = alertHead + "\n" + head;

        String temp = "";
        if (!Double.isNaN(t)) {
            double[] ch = history != null ? history.change(false) : new double[]{Double.NaN, Double.NaN};
            temp = String.format(us, "🌡️ %.1f°", t);
            if (!Double.isNaN(ch[0])) temp += String.format(us, " |(%s%.1f°) ↘️1H", arrow(ch[0]), Math.abs(ch[0]));
            double d24 = ch[1];
            if (Double.isNaN(d24) && lastFixLoc != null) {
                try { d24 = WeatherClient.yesterdayDelta(lastFixLoc.getLatitude(), lastFixLoc.getLongitude()); } catch (Exception ignored) {}
            }
            if (!Double.isNaN(d24)) temp += String.format(us, " |(%s%.1f°) ↘️24 horas", arrow(d24), Math.abs(d24));
        }

        double hum = !Double.isNaN(lcdHumidity) ? lcdHumidity : (fc != null ? fc.curHum : Double.NaN);
        double wind = !Double.isNaN(lcdWind) ? lcdWind : (fc != null ? fc.curWind : Double.NaN);
        String feels = "";
        if (!Double.isNaN(t) && !Double.isNaN(hum)) {
            // Temperatura aparente (Steadman / BoM): humedad y viento.
            double e = hum / 100 * 6.105 * Math.exp(17.27 * t / (237.7 + t));
            double ws = Double.isNaN(wind) ? 0 : wind / 3.6;
            feels = String.format(us, "Sensación term 🌬️🌡️ %.1f°", t + 0.33 * e - 0.70 * ws - 4.00);
        }
        String humTxt = Double.isNaN(hum) ? "" : String.format(us, "💧 %.0f%%", hum);

        String pres = "";
        if (!Double.isNaN(lcdPressure)) {
            double[] pc = history != null ? history.change(true) : null;
            // La diferencia solo si la presión lleva 24 h saliendo de la misma estación (cada barómetro tiene su desvío).
            long since = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getLong("pres_since", 0);
            boolean sameSrc = System.currentTimeMillis() - since >= 23 * 3600_000L;
            if (pc != null && !Double.isNaN(pc[1]) && sameSrc) {
                double d = pc[1], a = Math.abs(d);
                int n = a < 1 ? 0 : a < 3 ? 1 : a < 6 ? 2 : 3;
                String arr = n == 0 ? "➡️" : new String(new char[n]).replace("\0", d > 0 ? "↗️" : "↘️");
                pres = String.format(us, "%s %.1fhPa |(%s %s%.1fhPa) ↘️24H", d >= 0 ? "📈" : "📉", lcdPressure, arr, d > 0.05 ? "+" : d < -0.05 ? "-" : "", a);
            } else {
                pres = String.format(us, "⏲️ %.1fhPa", lcdPressure);
            }
        }

        String rain = "";
        double[] rt = rainTotals();
        if (rt != null) rain = String.format(us, "🌧️   %.1fmm |(%.1fmm) ↘️1H|%.1fmm mes|%.1fmm año|", rt[0], rt[1], rt[2], rt[3]);

        String windTxt = Double.isNaN(wind) ? "" : String.format(us, "💨 %.1fKm/h%s", wind, lcdWindDir == null || lcdWindDir.isEmpty() ? "" : " " + lcdWindDir);

        String mm = "";
        double[] st = history != null ? history.statsTodayT() : null;
        if (st != null && st[2] - st[0] >= 0.05) {
            java.text.SimpleDateFormat ampm = new java.text.SimpleDateFormat("h:mm a", us);
            mm = String.format(us, "🔺%.1f° %s\n🔻%.1f° %s", st[2], ampm.format(new Date((long) st[3])), st[0], ampm.format(new Date((long) st[1])));
        }

        // Si no cabe en 280, se quitan por este orden: sensación, presión, lluvia, viento, máx/mín, lugar.
        String[] parts = {head, place, temp, feels, humTxt, pres, rain, windTxt, mm};
        int[] dropOrder = {3, 5, 6, 7, 8, 1};
        for (int k = 0; k <= dropOrder.length; k++) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                boolean dropped = false;
                for (int j = 0; j < k; j++) if (dropOrder[j] == i) dropped = true;
                if (dropped || parts[i].isEmpty()) continue;
                if (i == 8 && b.length() > 0) b.append('\n'); // línea en blanco antes de máx/mín
                if (b.length() > 0) b.append('\n');
                b.append(parts[i]);
            }
            if (xLength(b.toString()) <= 280) return b.toString();
        }
        return head + (temp.isEmpty() ? "" : "\n" + temp);
    }

    /**
     * Lluvia: {hoy, última hora, mes, año} en mm. Días de la estación (histórico por horas) y, los que falten,
     * del modelo de Open-Meteo (una consulta al día). Null si no hay forma de saberlo.
     */
    private double[] rainTotals() {
        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
        String today = df.format(new Date());
        java.util.Map<String, double[]> st = history != null ? history.rainByDay() : new java.util.HashMap<>();
        double r1h = lcdRain60;
        double[] td = st.get(today);
        double rToday = (td != null ? td[0] : 0) + (Double.isNaN(r1h) ? 0 : r1h);
        boolean stationRain = td != null || !Double.isNaN(r1h);
        if (!stationRain) {
            double r24 = history != null ? history.rain24() : Double.NaN;
            if (!Double.isNaN(r24)) { rToday = r24; stationRain = true; }
        }
        // Base (días anteriores a hoy de este mes y año), guardada por día.
        android.content.SharedPreferences p = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE);
        double month, year;
        if (today.equals(p.getString("rain_base_day", ""))) {
            month = p.getFloat("rain_base_month", 0);
            year = p.getFloat("rain_base_year", 0);
        } else {
            java.util.Map<String, Double> model = null;
            if (lastFixLoc != null) {
                try {
                    String jan1 = today.substring(0, 4) + "-01-01";
                    java.util.Calendar y = java.util.Calendar.getInstance();
                    y.add(java.util.Calendar.DAY_OF_MONTH, -1);
                    if (!today.equals(jan1))
                        model = WeatherClient.dailyPrecip(lastFixLoc.getLatitude(), lastFixLoc.getLongitude(), jan1, df.format(y.getTime()));
                } catch (Exception e) {
                    AppLog.add(this, "Lluvia del año (Open-Meteo): " + e.getMessage());
                }
            }
            if (model == null && st.isEmpty() && !today.endsWith("-01-01")) return stationRain ? new double[]{rToday, Double.isNaN(r1h) ? 0 : r1h, rToday, rToday} : null;
            month = 0;
            year = 0;
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.set(java.util.Calendar.DAY_OF_YEAR, 1);
            int stationDays = 0, modelDays = 0;
            while (!df.format(c.getTime()).equals(today)) {
                String d = df.format(c.getTime());
                double[] sd = st.get(d);
                double v;
                if (sd != null && sd[1] >= 20) { v = sd[0]; stationDays++; }
                else if (model != null && model.containsKey(d)) { v = model.get(d); modelDays++; }
                else v = 0;
                year += v;
                if (d.substring(0, 7).equals(today.substring(0, 7))) month += v;
                c.add(java.util.Calendar.DAY_OF_MONTH, 1);
            }
            p.edit().putString("rain_base_day", today).putFloat("rain_base_month", (float) month).putFloat("rain_base_year", (float) year).apply();
            AppLog.add(this, String.format(Locale.getDefault(), "Lluvia acumulada: %d días de la estación y %d del modelo (año %.1f mm hasta ayer)",
                    stationDays, modelDays, year));
        }
        return new double[]{rToday, Double.isNaN(r1h) ? 0 : r1h, month + rToday, year + rToday};
    }

    /** Lugar en los textos: el de Ajustes (p. ej. #Ensanchesur) o, si está vacío, el de la estación. */
    private String tweetPlace() {
        String fixed = getSharedPreferences(NetatmoClient.PREFS, MODE_PRIVATE).getString("tweet_place", DEFAULT_TWEET_PLACE).trim();
        if (!fixed.isEmpty()) return fixed;
        return lastPlace == null ? "" : lastPlace.replaceFirst("^Media de \\d+( estaciones)?( · )?", "").trim();
    }

    static final String DEFAULT_TWEET_PLACE = "#Ensanchesur";

    /** Lluvia caída: " Ha llovido 2,4 mm en las últimas 24 h." (o vacío si no ha llovido). */
    private String precipSentence(Locale l) {
        double r24 = history != null ? history.rain24() : Double.NaN;
        WeatherClient.Forecast fc = forecast;
        double now = fc != null ? fc.curPrecip : Double.NaN;
        StringBuilder b = new StringBuilder();
        if (!Double.isNaN(now) && now >= 0.1) b.append(String.format(l, " Está lloviendo (%.1f mm en la última hora).", now));
        if (!Double.isNaN(r24) && r24 >= 0.1) b.append(String.format(l, " Llevamos %.1f mm en 24 h.", r24));
        return b.toString();
    }

    /** Estadística de la estación: " Hoy: máx 14,1 °C y mín 5,2 °C." */
    private String statsSentence(Locale l) {
        double[] st = history != null ? history.statsToday() : null;
        if (st == null || st[1] - st[0] < 0.05) return "";
        return String.format(l, " Hoy: máx %.1f °C y mín %.1f °C.", st[1], st[0]);
    }

    /**
     * Informe horario en formato tuit (máx. 280 caracteres de X): la frase de ahora y ayer, el estado
     * actual y la previsión cada 2 h. Si no cabe, se quitan horas por el final y luego detalles.
     */
    private String legacyHourlyReport(String tweet) {
        Locale l = new Locale("es", "ES");
        WeatherClient.Forecast fc = forecast;
        // Primera frase del tuit: "Ahora tenemos X °C en …, N grados más/menos que ayer a esta hora."
        int cut = tweet.indexOf(" En las próximas horas");
        // (la primera frase ya lleva la hora: "A las 13:00 tenemos …")
        String first = cut > 0 ? tweet.substring(0, cut) : tweet.replace(" #tiempo", "");
        String firstNoPlace = first.replaceFirst(" en [^,.]+", "");
        List<String> nowParts = new ArrayList<>();
        if (fc != null && !WeatherClient.describe(fc.code).isEmpty())
            nowParts.add(WeatherClient.emoji(fc.code, fc.day) + " " + WeatherClient.describe(fc.code));
        if (!Double.isNaN(lcdHumidity)) nowParts.add(String.format(l, "💧%.0f%%", lcdHumidity));
        double wind = Double.isNaN(lcdWind) && fc != null ? fc.curWind : lcdWind;
        if (!Double.isNaN(wind)) nowParts.add(String.format(l, "💨%.0f km/h", wind));
        double r24 = history != null ? history.rain24() : Double.NaN;
        double rNow = fc != null ? fc.curPrecip : Double.NaN;
        String precip = (!Double.isNaN(rNow) && rNow >= 0.1 ? String.format(l, "🌧️ lloviendo %.1f mm/h", rNow) : "");
        if (!Double.isNaN(r24) && r24 >= 0.1) precip += (precip.isEmpty() ? "" : " · ") + String.format(l, "☔%.1f mm en 24 h", r24);
        double[] st = history != null ? history.statsToday() : null;
        String stats = st == null || st[1] - st[0] < 0.05 ? "" : String.format(l, "📊 Hoy: máx %.1f° · mín %.1f°", st[1], st[0]);
        List<String> hours = new ArrayList<>();
        if (fc != null && fc.temps != null) {
            for (int i = 2; i < Math.min(13, fc.temps.length); i += 2) {
                if (Double.isNaN(fc.temps[i])) continue;
                int code = fc.codes == null ? -1 : fc.codes[i];
                boolean day = fc.days == null || fc.days[i];
                int prob = fc.probs == null ? 0 : fc.probs[i];
                hours.add(String.format(l, "%02dh %s%.0f°", fc.hours[i], WeatherClient.emoji(code, day), fc.temps[i])
                        + (prob >= 30 ? String.format(l, " ☔%d%%", prob) : ""));
            }
        }
        // Intentos de más a menos completo hasta que quepa.
        for (int withPlace = 1; withPlace >= 0; withPlace--) {
          for (int wp = 1; wp >= 0; wp--) {
           for (int ws = 1; ws >= 0; ws--) {
            for (int np = nowParts.size(); np >= 0; np--) {
                for (int nh = hours.size(); nh >= 0; nh--) {
                    for (int tag = 1; tag >= 0; tag--) {
                        StringBuilder b = new StringBuilder(withPlace == 1 ? first : firstNoPlace);
                        if (np > 0) b.append('\n').append(String.join(" · ", nowParts.subList(0, np)));
                        if (wp == 1 && !precip.isEmpty()) b.append('\n').append(precip);
                        if (ws == 1 && !stats.isEmpty()) b.append('\n').append(stats);
                        if (nh > 0) b.append("\nPróximas horas: ").append(String.join(" · ", hours.subList(0, nh)));
                        if (tag == 1) b.append("\n#tiempo");
                        if (xLength(b.toString()) <= 280) return b.toString();
                    }
                }
            }
           }
          }
        }
        return tweet;
    }

    private static String signed(double v, int dec) {
        if (Double.isNaN(v)) return "--";
        String s = String.format(Locale.getDefault(), "%." + dec + "f", Math.abs(v));
        return (v > 0.05 ? "+" : v < -0.05 ? "-" : "") + s;
    }

    /**
     * Fotogramas del rótulo: sin cobertura ni batería. Arriba, la temperatura grande y fija; abajo,
     * una línea a todo lo ancho con el resto de datos, que avanza 2 puntos por fotograma.
     */
    static List<Bitmap> lcdBanner(String info, String bigText, String icon, double battery, float distance) {
        final int X0 = 2, X1 = LW - 3, LINE_Y = 30;
        List<Bitmap> out = new ArrayList<>();
        String t = lcdText(info.replace('.', ',')).trim();
        int w = lcdWidth(t, 1), view = X1 - X0 + 1;
        // Temperatura: lo más grande que quepa (x3; si no, x2).
        float[] base = new float[LW * LH];
        String big = lcdText(bigText.replace('.', ','));
        if (lcdWidth(big, 3) <= view) lcdDraw(base, big, LW / 2, 3, 3);
        else lcdDraw(base, big, LW / 2, 8, 2);
        for (int off = 0; off <= w + view; off += 2) {
            float[] ink = base.clone();
            float[] line = new float[LW * LH];
            int x0 = X0 + view - off; // entra por la derecha
            lcdDraw(line, t, x0 + w / 2, LINE_Y, 1);
            for (int y = LINE_Y; y < LINE_Y + 7; y++)
                for (int x = X0; x <= X1; x++)
                    if (line[y * LW + x] > 0) ink[y * LW + x] = line[y * LW + x];
            out.add(lcdRender(ink));
        }
        return out;
    }

    /** Icono del tiempo y temperatura grande, como en la pantalla principal. */
    private static void lcdBig(float[] ink, String bigText, String icon) {
        String l2 = lcdText(bigText.replace('.', ','));
        int idx = -1;
        for (int i = 0; icon != null && i < ICON_NAMES.length; i++) if (ICON_NAMES[i].equals(icon)) idx = i;
        int cx = LW / 2, maxW = 74;
        if (idx >= 0) {
            String[] g = ICONS[idx];
            for (int y = 0; y < g.length; y++)
                for (int x = 0; x < g[y].length(); x++)
                    if (g[y].charAt(x) == '#') ink[(14 + y) * LW + 13 + x] = 0.9f;
            cx = 57;
            maxW = 58;
        }
        int sc = lcdWidth(l2, 2) <= maxW ? 2 : 1;
        lcdDraw(ink, l2, cx, sc == 2 ? 14 : 18, sc);
    }

    static List<Bitmap> lcdTicker(String street) {
        List<Bitmap> out = new ArrayList<>();
        String t = lcdText(street).trim();
        int w = lcdWidth(t, 1);
        if (w <= TICKER_W) {
            float[] ink = new float[LW * LH];
            lcdDraw(ink, t, LW / 2, 4, 1);
            out.add(lcdRender(ink));
            return out;
        }
        // Paso de un carácter (6 puntos); si la calle es muy larga, de dos, para no pasar de 12 imágenes.
        int chars = (int) Math.ceil((w - TICKER_W) / 6.0);
        int stepPx = 6 * Math.max(1, (int) Math.ceil(chars / 12.0));
        int steps = (int) Math.ceil((w - TICKER_W) / (double) stepPx);
        List<Bitmap> uniq = new ArrayList<>();
        for (int i = 0; i <= steps; i++) {
            float[] ink = new float[LW * LH];
            int x0 = TICKER_X0 - Math.min(i * stepPx, w - TICKER_W);
            lcdDraw(ink, t, x0 + w / 2, 4, 1);
            // Recortar a la zona visible para que no asome por los lados.
            for (int y = 0; y < LCD_STRIP_H; y++)
                for (int x = 0; x < LW; x++)
                    if (x < TICKER_X0 - 1 || x > TICKER_X0 + TICKER_W) ink[y * LW + x] = 0;
            uniq.add(lcdRender(ink));
        }
        // Pausa: repetir la primera y la última (sin animación entre ellas, así que no se nota).
        for (int i = 0; i < 4; i++) out.add(uniq.get(0));
        for (int i = 1; i < uniq.size() - 1; i++) out.add(uniq.get(i));
        for (int i = 0; i < 4; i++) out.add(uniq.get(uniq.size() - 1));
        while (out.size() > TICKER_MAX_FRAMES) out.remove(out.size() / 2);
        return out;
    }

    /** Mayúsculas sin tildes (conservando la Ñ) y abreviaturas, como en la agenda de un móvil antiguo. */
    private static String lcdText(String s) {
        if (s == null) return "";
        String[][] ab = {{"Calle ", "C/ "}, {"Avenida ", "Av. "}, {"Plaza ", "Pl. "}, {"Paseo ", "P. "},
                {"Carretera ", "Ctra. "}, {"Camino ", "Cno. "}, {"Polígono ", "Pol. "}, {"Poligono ", "Pol. "}};
        for (String[] r : ab) s = s.replace(r[0], r[1]);
        s = s.toUpperCase(Locale.ROOT).replace('Ñ', '\u0001');
        s = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .replace('\u0001', 'Ñ');
        StringBuilder b = new StringBuilder();
        for (char ch : s.toCharArray()) if (FONT_CHARS.indexOf(ch) >= 0) b.append(ch);
        return b.toString();
    }

    /** Columnas que ocupa un carácter: letras y cifras, las 5; signos, solo las que usan. */
    private static int[] span(char ch) {
        if (Character.isLetterOrDigit(ch)) return new int[]{0, 4};
        if (ch == ' ') return new int[]{0, 2};
        int[] rows = FONT[FONT_CHARS.indexOf(ch)];
        int lo = 5, hi = -1;
        for (int col = 0; col < 5; col++)
            for (int r : rows) if (((r >> (4 - col)) & 1) != 0) { lo = Math.min(lo, col); hi = Math.max(hi, col); }
        return hi < 0 ? new int[]{0, 2} : new int[]{lo, hi};
    }

    private static int lcdWidth(String s, int sc) {
        if (s.isEmpty()) return 0;
        int w = 0;
        for (char ch : s.toCharArray()) { int[] sp = span(ch); w += (sp[1] - sp[0] + 2) * sc; }
        return w - sc;
    }

    private static void lcdDraw(float[] ink, String s, int cx, int y, int sc) {
        int x = cx - lcdWidth(s, sc) / 2;
        for (char ch : s.toCharArray()) {
            int[] sp = span(ch);
            int[] rows = FONT[FONT_CHARS.indexOf(ch)];
            for (int r = 0; r < 7; r++)
                for (int col = sp[0]; col <= sp[1]; col++)
                    if (((rows[r] >> (4 - col)) & 1) != 0)
                        for (int dy = 0; dy < sc; dy++)
                            for (int dx = 0; dx < sc; dx++) {
                                int px = x + (col - sp[0]) * sc + dx, py = y + r * sc + dy;
                                if (px >= 0 && px < LW && py >= 0 && py < LH) ink[py * LW + px] = 0.9f;
                            }
            x += (sp[1] - sp[0] + 2) * sc;
        }
    }

    private static void lcdRect(float[] ink, int x0, int y0, int x1, int y1, float v) {
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) ink[y * LW + x] = v;
    }

    /**
     * Pantalla al estilo de los móviles de finales de los 90 (LCD verde lima retroiluminado), con una
     * fuente de puntos de 5x7 dibujada punto a punto para que se vea igual en cualquier móvil:
     * cobertura a la izquierda (cercanía de la estación), batería a la derecha (humedad),
     * calle arriba, temperatura grande en el centro y sobre abajo (parte reciente).
     */
    private static final String[] ICON_NAMES = {"clear_d","clear_n","partly_d","partly_n","cloud","fog","drizzle","rain","snow","storm"};
    private static final String[][] ICONS = {
            {"......#......",".#....#....#.","..#.......#..",".....###.....","....#####....","...#######...","##.#######.##","...#######...","....#####....",".....###.....","..#.......#..",".#....#....#.","......#......"},
            {".....###.....","...###.......","..###........",".###.........",".##..........","###..........","###..........","###..........",".###.......#.",".####....###.","..#########..","....#####....","............."},
            {"...#.........",".#...#.......","..###........","#.###.#......","..###........",".#...........","......####...","..###.#####..",".###########.","#############","#############",".###########.","............."},
            {"...###.......","..##.........",".##..........",".##..........",".##..........","..##.........","......####...","..###.#####..",".###########.","#############","#############",".###########.","............."},
            {".............",".............",".............",".............","......####...","..###.#####..",".###########.","#############","#############",".###########.",".............",".............","............."},
            {".............",".............",".##.####.###.",".............",".............",".####.####...",".............",".............","...####.####.",".............",".............",".###.####.##.","............."},
            {"......####...","..###.#####..",".###########.","#############","#############",".###########.",".............",".............","..#...#...#..",".............",".............","....#...#....","............."},
            {"......####...","..###.#####..",".###########.","#############","#############",".###########.",".............","...#...#...#.","..#...#...#..",".............",".....#...#...","....#...#....","............."},
            {"......####...","..###.#####..",".###########.","#############","#############",".###########.",".............",".............","..#...#...#..",".###.....###.","..#...#...#..","......#......",".....###....."},
            {"......####...","..###.#####..",".###########.","#############","#############",".###########.",".......#.....","......#......",".....####....",".......#.....","......#......",".....#.......","....#........"}};

    private static final String[] DIG3 = {
            "111101101101111", "010110010010111", "111001111100111", "111001111001111", "101101111001001",
            "111100111001111", "111100111101111", "111001001001001", "111101111101111", "111101111001111"};

    /** Números diminutos de 3x5 para las etiquetas de la gráfica. */
    private static void lcdTiny(float[] ink, String s, int x, int y) {
        for (char ch : s.toCharArray()) {
            String g = ch == '-' ? "000000111000000" : (ch >= '0' && ch <= '9' ? DIG3[ch - '0'] : null);
            if (g != null)
                for (int i = 0; i < 15; i++)
                    if (g.charAt(i) == '1') {
                        int px = x + i % 3, py = y + i / 3;
                        if (px >= 0 && px < LW && py >= 0 && py < LH) ink[py * LW + px] = 0.9f;
                    }
            x += 4;
        }
    }

    private static int tinyWidth(String s) { return s.length() * 4 - 1; }

    private static void lcdLine(float[] ink, int x0, int y0, int x1, int y1) {
        int dx = Math.abs(x1 - x0), dy = -Math.abs(y1 - y0), sx = x0 < x1 ? 1 : -1, sy = y0 < y1 ? 1 : -1, e = dx + dy;
        while (true) {
            if (x0 >= 0 && x0 < LW && y0 >= 0 && y0 < LH) ink[y0 * LW + x0] = 0.9f;
            if (x0 == x1 && y0 == y1) break;
            int e2 = 2 * e;
            if (e2 >= dy) { e += dy; x0 += sx; }
            if (e2 <= dx) { e += dx; y0 += sy; }
        }
    }

    /** Cobertura (cercanía de la estación) y batería (lo reciente del dato, 0-100), comunes a todas las pantallas. */
    private static void lcdBase(float[] ink, double humidity, float distance, boolean envelope) {
        int bars = Float.isNaN(distance) ? 0 : distance < 200 ? 5 : distance < 500 ? 4
                : distance < 1000 ? 3 : distance < 3000 ? 2 : 1;
        int lit = Math.round(bars * 7 / 5f);
        for (int i = 0; i < 7; i++) {
            if (i < 7 - lit) continue;
            int y = 8 + i * 3, w = 6 - i * 5 / 6;
            lcdRect(ink, 3, y, 3 + w - 1, y + 1, 0.9f);
        }
        // Batería como la del original: estrecha, de la misma altura que la columna de cobertura
        // (filas 8 a 27) y con el saliente arriba. Se rellena desde abajo (0-100).
        lcdRect(ink, 90, 10, 95, 10, 0.9f); lcdRect(ink, 90, 27, 95, 27, 0.9f);
        lcdRect(ink, 90, 10, 90, 27, 0.9f); lcdRect(ink, 95, 10, 95, 27, 0.9f);
        lcdRect(ink, 91, 8, 94, 9, 0.9f);
        // Relleno en 4 rayas, como las baterías de entonces (cada raya, un 25 %).
        if (!Double.isNaN(humidity)) {
            int segs = (int) Math.round(Math.max(0, Math.min(100, humidity)) / 25.0);
            for (int i = 0; i < segs; i++) lcdRect(ink, 92, 23 - i * 4, 93, 25 - i * 4, 0.9f);
        }
        if (envelope) {
            lcdRect(ink, 46, 33, 53, 33, 0.9f); lcdRect(ink, 46, 38, 53, 38, 0.9f);
            lcdRect(ink, 46, 33, 46, 38, 0.9f); lcdRect(ink, 53, 33, 53, 38, 0.9f);
            int[][] v = {{47, 34}, {48, 35}, {49, 36}, {50, 36}, {51, 35}, {52, 34}};
            for (int[] q : v) ink[q[1] * LW + q[0]] = 0.9f;
        }
    }

    private static void lcdTop(float[] ink, String top, int y) {
        String l1 = lcdText(top);
        while (!l1.isEmpty() && lcdWidth(l1, 1) > 72) l1 = l1.substring(0, l1.length() - 1);
        lcdDraw(ink, l1.trim(), LW / 2, y, 1);
    }

    /** Pantalla de dos líneas; si hay icono del tiempo, va a la izquierda del dato grande. */
    static Bitmap lcdBitmap(String top, String bigText, String icon, double humidity, float distance, boolean envelope) {
        float[] ink = new float[LW * LH];
        lcdBase(ink, humidity, distance, envelope);
        lcdTop(ink, top, 4);
        String l2 = lcdText(bigText.replace('.', ','));
        int idx = -1;
        for (int i = 0; icon != null && i < ICON_NAMES.length; i++) if (ICON_NAMES[i].equals(icon)) idx = i;
        int cx = LW / 2, maxW = 74;
        if (idx >= 0) {
            String[] g = ICONS[idx];
            for (int y = 0; y < g.length; y++)
                for (int x = 0; x < g[y].length(); x++)
                    if (g[y].charAt(x) == '#') ink[(14 + y) * LW + 13 + x] = 0.9f;
            cx = 57;
            maxW = 58;
        }
        int sc = lcdWidth(l2, 2) <= maxW ? 2 : 1;
        lcdDraw(ink, l2, cx, sc == 2 ? 14 : 18, sc);
        return lcdRender(ink);
    }

    /**
     * Pantalla del reloj: cobertura y batería como en el móvil; calle arriba, icono y temperatura
     * grande en el centro, y dos líneas abajo con humedad/presión y viento.
     */
    static Bitmap lcdWatch(String street, String temp, String icon, String l3, String l4,
                           double battery, float distance) {
        float[] ink = new float[LW * LH];
        lcdBase(ink, battery, distance, false);
        String t = lcdText(street).trim();
        while (!t.isEmpty() && lcdWidth(t, 1) > 72) t = t.substring(0, t.length() - 1);
        lcdDraw(ink, t.trim(), LW / 2, 1, 1);
        int idx = -1;
        for (int i = 0; icon != null && i < ICON_NAMES.length; i++) if (ICON_NAMES[i].equals(icon)) idx = i;
        int cx = LW / 2, maxW = 72;
        if (idx >= 0) {
            String[] g = ICONS[idx];
            for (int y = 0; y < g.length; y++)
                for (int x = 0; x < g[y].length(); x++)
                    if (g[y].charAt(x) == '#') ink[(9 + y) * LW + 14 + x] = 0.9f;
            cx = 57;
            maxW = 56;
        }
        String tt = lcdText(temp.replace('.', ','));
        int sc = lcdWidth(tt, 2) <= maxW ? 2 : 1;
        lcdDraw(ink, tt, cx, sc == 2 ? 9 : 13, sc);
        String[] low = {lcdText(l3), lcdText(l4)};
        for (int i = 0; i < 2; i++) {
            String s = low[i];
            while (!s.isEmpty() && lcdWidth(s, 1) > 72) s = s.substring(0, s.length() - 1);
            lcdDraw(ink, s.trim(), LW / 2, 24 + i * 8, 1);
        }
        return lcdRender(ink);
    }

    /** Pantalla de tres líneas (para el reloj): varios datos a la vez, con cobertura y batería. */
    static Bitmap lcdDash(String[] lines, double battery, float distance) {
        float[] ink = new float[LW * LH];
        lcdBase(ink, battery, distance, false);
        for (int i = 0; i < lines.length && i < 3; i++) {
            String t = lcdText(lines[i].replace('.', ','));
            if (lines[i].startsWith("HUM.")) t = lcdText(lines[i]); // conservar el punto de la abreviatura
            while (!t.isEmpty() && lcdWidth(t, 1) > 74) t = t.substring(0, t.length() - 1);
            lcdDraw(ink, t, LW / 2, 4 + i * 11, 1);
        }
        return lcdRender(ink);
    }

    /** Gráfica de previsión: temperatura por horas (línea) y probabilidad de lluvia (barras abajo). */
    static Bitmap lcdChart(WeatherClient.Forecast f, double humidity, float distance) {
        float[] ink = new float[LW * LH];
        lcdBase(ink, humidity, distance, false);
        lcdTop(ink, "PREVISION", 1);
        int n = Math.min(13, f.temps.length); // 12 h en la pantalla retro
        double tmin = Double.MAX_VALUE, tmax = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) { double t = f.temps[i]; if (!Double.isNaN(t)) { tmin = Math.min(tmin, t); tmax = Math.max(tmax, t); } }
        if (n < 2 || tmin > tmax) return lcdRender(ink);
        final int x0 = 24, x1 = 85, y0 = 10, y1 = 23;
        double span = Math.max(1, tmax - tmin);
        String smax = String.valueOf(Math.round(tmax)), smin = String.valueOf(Math.round(tmin));
        lcdTiny(ink, smax, 22 - tinyWidth(smax), y0);
        lcdTiny(ink, smin, 22 - tinyWidth(smin), y1 - 4);
        int[] px = new int[n], py = new int[n];
        for (int i = 0; i < n; i++) {
            double t = Double.isNaN(f.temps[i]) ? tmin : f.temps[i];
            px[i] = Math.round(x0 + i * (x1 - x0) / (float) (n - 1));
            py[i] = (int) Math.round(y1 - (t - tmin) / span * (y1 - y0));
            int h = Math.round(f.probs[i] / 100f * 5);
            for (int yy = 31 - h; yy < 31; yy++) for (int xx = px[i] - 1; xx <= px[i] + 1; xx++) ink[yy * LW + xx] = 0.9f;
        }
        for (int i = 0; i + 1 < n; i++) lcdLine(ink, px[i], py[i], px[i + 1], py[i + 1]);
        for (int i = 0; i < n; i += 3) lcdRect(ink, px[i], py[i], Math.min(LW - 1, px[i] + 1), Math.min(LH - 1, py[i] + 1), 0.9f);
        for (int xx = x0 - 1; xx <= x1 + 1; xx += 2) ink[30 * LW + xx] = 0.9f;
        for (int i = 0; i < n; i += 3) {
            String h = String.valueOf(f.hours[i]);
            lcdTiny(ink, h, px[i] - tinyWidth(h) / 2, 34);
        }
        return lcdRender(ink);
    }

    /** Amplía x3 con luz de fondo verde lima, sombra tenue y rejilla casi invisible. */
    private static Bitmap lcdRender(float[] ink) {
        final int W = LW, H = LH, K = 3; // x3: caben hasta 8 pantallas en la notificación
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
                if (x >= 4 && y >= 4 && ink[((y - 4) / K) * W + (x - 4) / K] >= 0.9f) {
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
                    // Categoría del destino para compartir de shortcuts.xml: requisito de las conversaciones.
                    .setCategories(java.util.Collections.singleton("com.tempcercana.category.TEMPERATURA"))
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
        try { getSystemService(AlarmManager.class).cancel(xAlarmIntent()); } catch (Exception ignored) {}
        try { lm.removeUpdates(listener); } catch (Exception ignored) {}
        try {
            getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(netCallback);
        } catch (Exception ignored) {}
        workerThread.quitSafely();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
