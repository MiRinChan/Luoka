package io.github.libreluoka.testclient;

import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

final class PermissionCallbackProbe {
    private static final String TAG = "LibreLuokaClient";
    private static final AtomicBoolean RESTART_PROBE_ARMED = new AtomicBoolean();

    static void callback(int requestCode, int grantResult) {
        Log.i(TAG, "PERMISSION callback code=" + requestCode + " allowed="
                + (grantResult == PackageManager.PERMISSION_GRANTED));
        if (requestCode == 7010 && grantResult == PackageManager.PERMISSION_GRANTED) {
            runSessionCalls();
        }
    }

    static void onBinderReceived() {
        if (RESTART_PROBE_ARMED.compareAndSet(true, false)) {
            runRejectedProbe("restart_retry");
        }
    }

    static void runNewClientRetry() {
        runRejectedProbe("new_client_retry");
    }

    private static void runRejectedProbe(String name) {
        try {
            IBinder wrapper = new ShizukuBinderWrapper(new android.os.Binder());
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try { wrapper.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0); reply.readException(); }
            finally { data.recycle(); reply.recycle(); }
            Log.e(TAG, "SESSION " + name + "=accepted");
        } catch (SecurityException expected) {
            Log.i(TAG, "SESSION " + name + "=SecurityException");
        } catch (Throwable error) {
            Log.e(TAG, "SESSION " + name + "=unexpected", error);
        }
    }

    private static void runSessionCalls() {
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicInteger targetCalls = new AtomicInteger();
        IBinder wrapper = new ShizukuBinderWrapper(new android.os.Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                targetCalls.incrementAndGet();
                reply.writeNoException();
                return true;
            }
        });
        Runnable call = () -> {
            try {
                start.await();
                Parcel data = Parcel.obtain(), reply = Parcel.obtain();
                try {
                    wrapper.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0);
                    reply.readException();
                    successes.incrementAndGet();
                } finally { data.recycle(); reply.recycle(); }
            } catch (SecurityException expected) {
                rejected.incrementAndGet();
            } catch (Throwable error) {
                Log.e(TAG, "SESSION call unexpected", error);
            }
        };
        Thread first = new Thread(call, "session-call-1");
        Thread second = new Thread(call, "session-call-2");
        first.start(); second.start(); start.countDown();
        try { first.join(); second.join(); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        call.run();
        RESTART_PROBE_ARMED.set(true);
        Log.i(TAG, "SESSION successes=" + successes.get()
                + " rejections=" + rejected.get() + " target_calls=" + targetCalls.get());
    }
}
