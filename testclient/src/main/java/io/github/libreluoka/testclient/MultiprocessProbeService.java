package io.github.libreluoka.testclient;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.Process;
import android.content.pm.PackageManager;
import android.util.Log;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuProvider;

/** Exercises independent Shizuku API initialization in a secondary process. */
public final class MultiprocessProbeService extends Service {
    private static final String TAG = "LibreLuokaMultiprocessProbe";

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ShizukuProvider.requestBinderForNonProviderProcess(this);
        String mode = intent != null ? intent.getStringExtra("probe-mode") : null;
        int firstCode = intent != null ? intent.getIntExtra("first-code", 7200) : 7200;
        new Thread(() -> runProbe(mode, firstCode), "multiprocess-probe").start();
        return START_NOT_STICKY;
    }

    private void runProbe(String mode, int firstCode) {
        try {
            boolean received = false;
            for (int attempt = 0; attempt < 30; attempt++) {
                if (Shizuku.pingBinder()) {
                    received = true;
                    break;
                }
                Thread.sleep(200);
            }
            if (!received) {
                Log.e(TAG, "MULTIPROCESS FAIL reason=no_binder pid=" + Process.myPid());
                return;
            }
            if ("permission-flood".equals(mode)) {
                PermissionFlood.runBlocking("service-a", firstCode);
                return;
            }
            int version = Shizuku.getVersion();
            if (version < 0) {
                Log.e(TAG, "MULTIPROCESS FAIL reason=invalid_version pid=" + Process.myPid());
                return;
            }
            int serverUid = Shizuku.getUid();
            int permission = Shizuku.checkSelfPermission();
            if (serverUid < 0 || permission != PackageManager.PERMISSION_GRANTED) {
                Log.e(TAG, "MULTIPROCESS FAIL reason=not_attached pid=" + Process.myPid()
                        + " serverUid=" + serverUid + " permission=" + permission);
                return;
            }
            Log.i(TAG, "MULTIPROCESS PASS pid=" + Process.myPid()
                    + " version=" + version + " serverUid=" + serverUid
                    + " permission=granted package=" + getPackageName());
        } catch (Throwable error) {
            Log.e(TAG, "MULTIPROCESS FAIL pid=" + Process.myPid(), error);
        } finally {
            stopSelf();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
