package io.github.libreluoka.naruru;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RootStartupService extends Service {
    private final AtomicBoolean running = new AtomicBoolean();

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        String channel = "root-startup";
        notifications.createNotificationChannel(new NotificationChannel(channel,
                getString(R.string.root_startup_title), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, NaruruActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(2101, new Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.root_startup_title))
                .setContentText(getString(R.string.root_startup_notification))
                .setContentIntent(open).setOngoing(true).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        if (running.compareAndSet(false, true)) {
            try {
                new Thread(() -> {
                    try { RootStartup.run(this); }
                    finally { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
                }, "luoka-root-startup").start();
            } catch (RuntimeException error) {
                running.set(false);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
