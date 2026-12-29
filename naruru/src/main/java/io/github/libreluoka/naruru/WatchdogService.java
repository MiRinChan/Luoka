package io.github.libreluoka.naruru;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import rikka.shizuku.Shizuku;

/**
 * Optional foreground watchdog that restarts the privileged server if it dies unexpectedly.
 * Exposes a direct "Turn off" action in its notification.
 */
public final class WatchdogService extends Service {
    private static final String TAG = "LuokaWatchdog";
    static final String ACTION_DISABLE = "io.github.libreluoka.naruru.WATCHDOG_DISABLE";
    private static final int NOTIFICATION_ID = 2110;
    private static final long CHECK_INTERVAL_MS = 10_000L;

    private static volatile boolean intentionalStop;
    private static volatile boolean serviceActive;

    private android.os.HandlerThread workerThread;
    private Handler handler;
    private final List<Long> recentRestarts = new ArrayList<>();
    private boolean restartScheduled;
    private final java.util.concurrent.atomic.AtomicBoolean restartInFlight =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private final Shizuku.OnBinderDeadListener deadListener = () -> {
        Handler h = handler;
        if (h != null) h.post(() -> handleServerGone("binder died"));
    };

    private final Shizuku.OnBinderReceivedListener receivedListener = () -> {
        intentionalStop = false;
        Handler h = handler;
        if (h != null) h.post(() -> restartScheduled = false);
    };

    private final Runnable periodicCheck = new Runnable() {
        @Override
        public void run() {
            if (!serviceActive) return;
            Context app = getApplicationContext();
            StartupConfigSnapshot config = StartupConfigStore.snapshot(app);
            if (!config.getWatchdogEnabled() || !SystemEnvironment.isPrimaryUser()) {
                stopSelf();
                return;
            }
            if (!safePing()) {
                handleServerGone("periodic check");
            }
            Handler h = handler;
            if (h != null) h.postDelayed(this, CHECK_INTERVAL_MS);
        }
    };

    static void markIntentionalStop() {
        intentionalStop = true;
    }

    static boolean isActive() {
        return serviceActive;
    }

    static void syncWithPreference(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        StartupConfigSnapshot config = StartupConfigStore.snapshot(app);
        Intent intent = new Intent(app, WatchdogService.class);
        if (config.getWatchdogEnabled() && SystemEnvironment.isPrimaryUser()) {
            try {
                ApiCompat.startForegroundServiceCompat(app, intent);
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not start watchdog foreground service", error);
            }
        } else {
            try {
                app.stopService(intent);
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager notifications = getSystemService(NotificationManager.class);
        if (notifications == null) {
            stopSelf();
            return;
        }
        try {
            ApiCompat.ensureNotificationChannel(
                    notifications,
                    SystemEnvironment.WATCHDOG_CHANNEL_ID,
                    getString(R.string.watchdog_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            ApiCompat.startForegroundCompat(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } catch (RuntimeException error) {
            Log.w(TAG, "Watchdog startForeground failed", error);
            stopSelf();
            return;
        }
        workerThread = new android.os.HandlerThread("luoka-watchdog");
        workerThread.start();
        handler = new Handler(workerThread.getLooper());
        serviceActive = true;
        Shizuku.addBinderDeadListener(deadListener);
        Shizuku.addBinderReceivedListener(receivedListener);
        handler.postDelayed(periodicCheck, CHECK_INTERVAL_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!serviceActive) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_DISABLE.equals(intent.getAction())) {
            StartupConfigStore.setWatchdogEnabled(this, false);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        StartupConfigSnapshot config = StartupConfigStore.snapshot(this);
        if (!config.getWatchdogEnabled() || !SystemEnvironment.isPrimaryUser()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private void handleServerGone(String reason) {
        if (!serviceActive || restartScheduled) return;
        StartupConfigSnapshot config = StartupConfigStore.snapshot(this);
        long now = SystemClock.elapsedRealtime();
        Long delayMs = WatchdogPolicy.INSTANCE.shouldAutoRestart(
                config.getWatchdogEnabled(),
                SystemEnvironment.isPrimaryUser(),
                intentionalStop,
                config.getLastStartMethod(),
                now,
                recentRestarts);
        if (delayMs == null) {
            Log.i(TAG, "Watchdog suppressed restart (" + reason + ")");
            return;
        }
        restartScheduled = true;
        recentRestarts.removeIf(ts -> now - ts >= WatchdogPolicy.WINDOW_MS);
        recentRestarts.add(now);
        Log.i(TAG, "Scheduling watchdog restart in " + delayMs + "ms (" + reason + ")");
        Handler h = handler;
        if (h != null) h.postDelayed(this::performRestart, delayMs);
    }

    private void performRestart() {
        restartScheduled = false;
        if (!serviceActive || intentionalStop || safePing()) return;
        Context app = getApplicationContext();
        StartupConfigSnapshot config = StartupConfigStore.snapshot(app);
        if (!config.getWatchdogEnabled() || !SystemEnvironment.isPrimaryUser()) return;
        if (!restartInFlight.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                if (config.getLastStartMethod() == LastStartMethod.Root) {
                    RootStartup.run(app, true);
                } else if (config.getLastStartMethod() == LastStartMethod.Adb) {
                    int port = SystemEnvironment.readAdbTcpPort();
                    if (port > 0) {
                        WirelessAdbController.startDirectTcp(app, port, true);
                    }
                }
            } catch (Exception error) {
                Log.w(TAG, "Watchdog restart failed", error);
            } finally {
                restartInFlight.set(false);
            }
        }, "luoka-watchdog-restart");
        try {
            worker.start();
        } catch (RuntimeException error) {
            restartInFlight.set(false);
            Log.w(TAG, "Could not start watchdog restart worker", error);
        }
    }

    private Notification buildNotification() {
        PendingIntent openApp = PendingIntent.getActivity(
                this, 2111,
                new Intent(this, NaruruActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent disable = PendingIntent.getService(
                this, 2112,
                new Intent(this, WatchdogService.class).setAction(ACTION_DISABLE),
                PendingIntent.FLAG_IMMUTABLE);
        return ApiCompat.newNotificationBuilder(this, SystemEnvironment.WATCHDOG_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.watchdog_notification_title))
                .setContentText(getString(R.string.watchdog_notification_text))
                .setContentIntent(openApp)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        null, getString(R.string.watchdog_action_turn_off), disable).build())
                .build();
    }

    private static boolean safePing() {
        try {
            return Shizuku.pingBinder();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    public void onDestroy() {
        serviceActive = false;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
            handler = null;
        }
        if (workerThread != null) {
            workerThread.quitSafely();
            workerThread = null;
        }
        Shizuku.removeBinderDeadListener(deadListener);
        Shizuku.removeBinderReceivedListener(receivedListener);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
