package io.github.libreluoka.testclient;

import android.os.SystemClock;
import android.util.Log;

import rikka.shizuku.Shizuku;

final class PermissionFlood {
    private static final String TAG = "LibreLuokaPermissionFlood";
    private static final int REQUEST_COUNT = 12;

    private PermissionFlood() {}

    static void runAsync(String label, int firstCode) {
        new Thread(() -> runBlocking(label, firstCode),
                "permission-flood-" + label).start();
    }

    static void runBlocking(String label, int firstCode) {
        long started = SystemClock.elapsedRealtime();
        try {
            for (int offset = 0; offset < REQUEST_COUNT; offset++) {
                Shizuku.requestPermission(firstCode + offset);
            }
            long elapsed = SystemClock.elapsedRealtime() - started;
            if (elapsed >= 2000) {
                throw new IllegalStateException("permission submission took " + elapsed + "ms");
            }
            Log.i(TAG, "PERMISSION_FLOOD submitted label=" + label
                    + " count=" + REQUEST_COUNT + " elapsed_ms=" + elapsed);
            // This must reach the server even when the public client caches its grant.
            int permission;
            try {
                permission = Shizuku.checkRemotePermission("android.permission.DUMP");
                throw new IllegalStateException("unauthorized remote query returned " + permission);
            } catch (SecurityException expected) {
                permission = -1;
            }
            Log.i(TAG, "PERMISSION_FLOOD responsive label=" + label
                    + " permission=" + permission);
        } catch (Throwable failure) {
            Log.e(TAG, "PERMISSION_FLOOD FAIL label=" + label, failure);
        }
    }
}
