package io.github.libreluoka.testclient;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuProvider;

/** Third independent client process used to fill the manager request queue. */
public class PermissionFloodProbeService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int firstCode = intent != null ? intent.getIntExtra("first-code", 7300) : 7300;
        String label = intent != null
                ? intent.getStringExtra("probe-label") : "service-b";
        if (label == null || label.isEmpty()) label = "service-b";
        final String probeLabel = label;
        ShizukuProvider.requestBinderForNonProviderProcess(this);
        new Thread(() -> {
            try {
                for (int attempt = 0; attempt < 50 && !Shizuku.pingBinder(); attempt++) {
                    Thread.sleep(100);
                }
                if (!Shizuku.pingBinder()) {
                    throw new IllegalStateException("server binder unavailable");
                }
                PermissionFlood.runBlocking(probeLabel, firstCode);
            } catch (Throwable failure) {
                Log.e("LibreLuokaPermissionFlood",
                        "PERMISSION_FLOOD FAIL label=" + probeLabel, failure);
            } finally {
                stopSelf();
            }
        }, "permission-flood-service-b").start();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
