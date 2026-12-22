package kz.evrika.kaspilego;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.List;

/** Опрос Kaspi в фоне: работает при закрытом приложении и погашенном экране. */
public class RunService extends Service {
    static final String STOP = "kz.evrika.kaspilego.STOP";
    private static PowerManager.WakeLock wake;

    /** Захватывает процессор до старта сервиса, чтобы телефон не уснул между будильником и опросом. */
    static void start(Context c, List<String> cats, boolean scheduled) {
        lock(c);
        Intent i = new Intent(c, RunService.class).putExtra("scheduled", scheduled);
        if (cats != null) i.putStringArrayListExtra("cats", new ArrayList<>(cats));
        try { c.startForegroundService(i); }
        catch (RuntimeException e) { unlock(); throw e; }
    }

    private static synchronized void lock(Context c) {
        if (wake == null) {
            wake = ((PowerManager) c.getApplicationContext().getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kaspi:run");
            wake.setReferenceCounted(false);
        }
        wake.acquire(130 * 60_000L);
    }

    private static synchronized void unlock() { if (wake != null && wake.isHeld()) wake.release(); }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        try {
            Engine.channels(this);
            startForeground(Engine.N_RUN, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (RuntimeException e) {
            Engine.log("[!] Фоновый режим недоступен: " + e.getMessage());
            if (!Engine.running) { unlock(); stopSelf(); return START_NOT_STICKY; }
        }
        if (i != null && STOP.equals(i.getAction())) {
            if (Engine.running) Engine.stop(); else finish();
            return START_NOT_STICKY;
        }
        if (Engine.running) return START_NOT_STICKY;
        if (i == null) { finish(); return START_NOT_STICKY; }
        Engine.start(this, i.getStringArrayListExtra("cats"), i.getBooleanExtra("scheduled", false), this::finish);
        return START_NOT_STICKY;
    }

    private void finish() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        unlock();
    }

    private Notification notification() {
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, RunService.class).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, Engine.CH_RUN)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Обновление цен Kaspi")
                .setContentText("Опрос карточек, обычно 1–3 минуты")
                .setProgress(0, 0, true)
                .setOngoing(true)
                .setContentIntent(Engine.open(this, false))
                .addAction(new Notification.Action.Builder(null, "Остановить", stop).build())
                .build();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
