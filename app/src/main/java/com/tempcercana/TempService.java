package com.tempcercana;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

/** Servicio en primer plano que mantiene la temperatura en la barra de notificaciones. */
public class TempService extends Service {

    static final String CHANNEL = "temp";
    static final int NOTIF_ID = 1;
    static final String ACTION_REFRESH = "com.tempcercana.REFRESH";

    private Handler main;
    private HandlerThread workerThread;
    private Handler worker;
    private LocationManager lm;
    private volatile Location lastLocation;
    private String lastTempText = "--";

    private final LocationListener listener = loc -> lastLocation = loc;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            worker.post(TempService.this::update);
            main.postDelayed(this, intervalMs());
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        workerThread = new HandlerThread("netatmo");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);

        NotificationChannel ch = new NotificationChannel(CHANNEL, "Temperatura", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = build("--", "Buscando estación…", null);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            // Sin permiso de ubicación o arranque no permitido en segundo plano.
            stopSelf();
            return START_NOT_STICKY;
        }

        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            worker.post(this::update);
            return START_STICKY;
        }

        startLocationUpdates();
        main.removeCallbacks(tick);
        main.post(tick);
        return START_STICKY;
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
        String[] providers = {LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
        boolean any = false;
        for (String prov : providers) {
            try {
                if (lm.getAllProviders().contains(prov)) {
                    lm.requestLocationUpdates(prov, 5 * 60_000L, 300f, listener, Looper.getMainLooper());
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

    @SuppressWarnings("MissingPermission")
    private Location bestLocation() {
        Location best = lastLocation;
        if (!hasLocationPermission()) return best;
        for (String prov : lm.getAllProviders()) {
            try {
                Location l = lm.getLastKnownLocation(prov);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (Exception ignored) {}
        }
        return best;
    }

    private void update() {
        try {
            Location loc = bestLocation();
            if (loc == null) {
                show(lastTempText, "Esperando ubicación…", null);
                return;
            }
            NetatmoClient.Station s = NetatmoClient.nearest(this, loc.getLatitude(), loc.getLongitude());
            if (s == null) {
                show("--", "No hay estaciones Netatmo cerca", null);
                return;
            }
            lastTempText = String.format(Locale.getDefault(), "%.0f°", s.temp);
            String title = String.format(Locale.getDefault(), "%.1f °C", s.temp);
            String place = !s.street.isEmpty() ? s.street : s.city;
            String dist = s.distanceM < 1000
                    ? String.format(Locale.getDefault(), "%.0f m", s.distanceM)
                    : String.format(Locale.getDefault(), "%.1f km", s.distanceM / 1000f);
            String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(s.timestamp * 1000));
            String text = "Estación a " + dist + (place.isEmpty() ? "" : " · " + place) + " · " + time;
            show(lastTempText, title, text);
        } catch (Exception e) {
            show(lastTempText, "Error al actualizar", e.getMessage());
        }
    }

    private void show(String iconText, String title, String text) {
        Notification n = build(iconText, title, text);
        main.post(() -> getSystemService(NotificationManager.class).notify(NOTIF_ID, n));
    }

    private Notification build(String iconText, String title, String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent refresh = PendingIntent.getService(this, 1,
                new Intent(this, TempService.class).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(Icon.createWithBitmap(textIcon(iconText)))
                .setContentTitle(title)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder((Icon) null, "Actualizar", refresh).build());
        if (text != null) b.setContentText(text);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    /** Dibuja la temperatura como icono para que se vea directamente en la barra de estado. */
    private static Bitmap textIcon(String s) {
        int size = 128;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(size);
        float w = p.measureText(s);
        if (w > size * 0.98f) p.setTextSize(size * size * 0.98f / w);
        Paint.FontMetrics fm = p.getFontMetrics();
        float y = size / 2f - (fm.ascent + fm.descent) / 2f;
        c.drawText(s, size / 2f, y, p);
        return bmp;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(tick);
        try { lm.removeUpdates(listener); } catch (Exception ignored) {}
        workerThread.quitSafely();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
