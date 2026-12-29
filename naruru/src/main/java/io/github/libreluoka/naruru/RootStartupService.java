package io.github.libreluoka.naruru;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

public final class RootStartupService extends Service {
    static final String ACTION_BOOT_START = "io.github.libreluoka.naruru.ACTION_BOOT_START";
    static final String EXTRA_LOCKED_BOOT = "locked_boot";

    static final class RunRequest {
        final int startId;
        final boolean isBootStart;
        final boolean isLockedBoot;

        RunRequest(int startId, boolean isBootStart, boolean isLockedBoot) {
            this.startId = startId;
            this.isBootStart = isBootStart;
            this.isLockedBoot = isLockedBoot;
        }
    }

    static final class RunQueue {
        private boolean workerRunning;
        private boolean rerunPending;
        private int latestStartId;
        private boolean latestBootStart;
        private boolean latestLockedBoot;

        synchronized boolean onRequest(int startId) {
            return onRequest(startId, false, false);
        }

        synchronized boolean onRequest(int startId, boolean isBootStart, boolean isLockedBoot) {
            latestStartId = startId;
            latestBootStart = isBootStart;
            latestLockedBoot = isLockedBoot;
            if (workerRunning) {
                rerunPending = true;
                return false;
            }
            workerRunning = true;
            rerunPending = false;
            return true;
        }

        synchronized RunRequest currentRequest() {
            return new RunRequest(latestStartId, latestBootStart, latestLockedBoot);
        }

        /** Returns -1 when another attempt should run, or the startId to pass to stopSelf(). */
        synchronized int onAttemptFinished(boolean succeeded) {
            if (rerunPending && !succeeded) {
                rerunPending = false;
                return -1;
            }
            rerunPending = false;
            workerRunning = false;
            return latestStartId;
        }

        synchronized int onStartFailed() {
            rerunPending = false;
            workerRunning = false;
            return latestStartId;
        }
    }

    private final RunQueue queue = new RunQueue();

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        if (notifications == null) {
            RootStartup.record(this, "Automatic root startup foreground service failed: notifications unavailable");
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        String channel = "root-startup";
        try {
            ApiCompat.ensureNotificationChannel(notifications, channel,
                    getString(R.string.root_startup_title), NotificationManager.IMPORTANCE_LOW);
            PendingIntent open = PendingIntent.getActivity(this, 0,
                    new Intent(this, NaruruActivity.class), PendingIntent.FLAG_IMMUTABLE);
            ApiCompat.startForegroundCompat(this, 2101,
                    ApiCompat.newNotificationBuilder(this, channel)
                            .setSmallIcon(android.R.drawable.ic_dialog_info)
                            .setContentTitle(getString(R.string.root_startup_title))
                            .setContentText(getString(R.string.root_startup_notification))
                            .setContentIntent(open).setOngoing(true).build(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } catch (RuntimeException error) {
            RootStartup.record(this, "Automatic root startup foreground service failed: "
                    + error.getMessage());
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean isBootStart = intent != null && ACTION_BOOT_START.equals(intent.getAction());
        boolean isLockedBoot = intent != null && intent.getBooleanExtra(EXTRA_LOCKED_BOOT, false);
        if (queue.onRequest(startId, isBootStart, isLockedBoot)) {
            try {
                new Thread(() -> {
                    int stopId = -1;
                    try {
                        while (true) {
                            RunRequest request = queue.currentRequest();
                            boolean succeeded = request.isBootStart
                                    ? BootStartupCoordinator.executeBootStart(
                                            this, true, request.isLockedBoot)
                                    : RootStartup.run(this);
                            int next = queue.onAttemptFinished(succeeded);
                            if (next >= 0) {
                                stopId = next;
                                break;
                            }
                        }
                    } finally {
                        if (stopId < 0) {
                            stopId = queue.onStartFailed();
                        }
                        stopSelf(stopId);
                    }
                }, "luoka-root-startup").start();
            } catch (RuntimeException error) {
                int stopId = queue.onStartFailed();
                stopSelf(stopId);
            }
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
