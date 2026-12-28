package io.github.libreluoka.testclient;

import android.app.Application;
import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

public final class DemoUserService extends Binder {
    private static final String TAG = "DemoUserService";
    private static final String PROBE_TAG = "LibreLuokaUserServiceProbe";
    private static final String DESCRIPTOR =
            "io.github.libreluoka.testclient.IDemoUserService";
    private static final int CODE_DESTROY = 16777115;
    static final int CODE_ECHO = 1;
    static final int CODE_GET_PID = 2;

    private static native int nativePid();

    public DemoUserService(Context context) {
        if (!(context instanceof Application)) {
            throw new IllegalStateException("constructor did not receive an Application");
        }
        if (context instanceof TestApplication) {
            throw new IllegalStateException("manifest Application was not forced to default");
        }
        if (context.getApplicationContext() != context) {
            throw new IllegalStateException("Application context is not self");
        }
        if (!"io.github.libreluoka.testclient".equals(context.getPackageName())) {
            throw new IllegalStateException("unexpected package context: "
                    + context.getPackageName());
        }
        String marker = context.getString(R.string.user_service_context_marker);
        if (!"user-service-context-ready".equals(marker)) {
            throw new IllegalStateException("package resources are unavailable");
        }
        Context storage = context.createDeviceProtectedStorageContext();
        if (!storage.isDeviceProtectedStorage()
                || !marker.equals(storage.getString(R.string.user_service_context_marker))) {
            throw new IllegalStateException("device-protected context lost package resources");
        }
        if (DemoUserService.class.getClassLoader() != context.getClassLoader()) {
            throw new IllegalStateException("service class loaded outside package context");
        }
        System.loadLibrary("luoka_probe");
        if (nativePid() != android.os.Process.myPid()) {
            throw new IllegalStateException("native library returned the wrong process ID");
        }
        int contextUser = context.getApplicationInfo().uid / 100000;
        if (context.getApplicationInfo().splitSourceDirs != null) {
            for (String split : context.getApplicationInfo().splitSourceDirs) {
                Log.i(PROBE_TAG, "USERSERVICE apk user=" + contextUser + " path=" + split);
            }
        }
        Log.i(PROBE_TAG, "USERSERVICE apk user=" + contextUser
                + " path=" + context.getApplicationInfo().sourceDir);
        Log.i(PROBE_TAG, "USERSERVICE context=ready user=" + contextUser);
        attachInterface(null, DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == CODE_DESTROY) {
            data.enforceInterface(DESCRIPTOR);
            Log.i(TAG, "destroy received");
            Log.i(PROBE_TAG, "USERSERVICE destroy=observed pid="
                    + android.os.Process.myPid());
            new Thread(() -> {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
                System.exit(0);
            }, "demo-user-service-exit").start();
            return true;
        }
        if (code == CODE_ECHO) {
            int value = data.readInt();
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(value + 1);
            }
            return true;
        }
        if (code == CODE_GET_PID) {
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(android.os.Process.myPid());
            }
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }
}
