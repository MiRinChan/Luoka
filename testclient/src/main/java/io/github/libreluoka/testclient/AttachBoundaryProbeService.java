package io.github.libreluoka.testclient;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class AttachBoundaryProbeService extends Service {
    private static final String TAG = "LibreLuokaAttachProbe";
    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String APPLICATION = "moe.shizuku.server.IShizukuApplication";

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        IBinder server = intent.getExtras().getBinder("server");
        boolean legacy = intent.getBooleanExtra("legacy", false);
        boolean awaitDeath = intent.getBooleanExtra("await-death", false);
        new Thread(() -> run(server, legacy, awaitDeath), "attach-boundary-probe").start();
        return START_NOT_STICKY;
    }

    private void run(IBinder server, boolean legacy, boolean awaitDeath) {
        try {
            expectUnattached(server);
            Callback callback = new Callback();
            expectAttachRejected(server, callback, legacy, "moe.shizuku.privileged.api", 13);
            attach(server, callback, legacy, getPackageName(), 13);
            Bundle identity = callback.await();
            int expectedVersion = legacy ? 12 : 13;
            if (identity.getInt("shizuku:attach-reply-version", -1) != expectedVersion
                    || identity.getInt("shizuku:attach-reply-uid", -1) != 2000
                    || !identity.getBoolean("shizuku:attach-reply-permission-granted")
                    || identity.getString("shizuku:attach-reply-secontext", "").isEmpty()) {
                throw new AssertionError("attach identity reply mismatch: " + identity);
            }
            attach(server, callback, legacy, getPackageName(), 13);
            callback.await();
            expectAttachRejected(server, new Callback(), legacy, getPackageName(), 13);
            if (!legacy) expectAttachRejected(server, callback, false, getPackageName(), 14);
            checkRemote(server, legacy, false, false, false);
            checkRemote(server, legacy, true, false, false);
            checkRemote(server, legacy, false, true, false);
            checkRemote(server, legacy, false, false, true);
            checkTargetException(server, legacy);
            if (awaitDeath) checkServerDeath(server);
            Log.i(TAG, "ATTACH_BOUNDARY PASS legacy=" + legacy + " pid=" + Process.myPid()
                    + " version=" + expectedVersion + " serverUid=2000");
        } catch (Throwable error) {
            Log.e(TAG, "ATTACH_BOUNDARY FAIL legacy=" + legacy, error);
        } finally { stopSelf(); }
    }

    private static void checkServerDeath(IBinder server) throws Exception {
        CountDownLatch died = new CountDownLatch(1);
        server.linkToDeath(died::countDown, 0);
        Log.i(TAG, "ATTACH_SERVER_DEATH_READY pid=" + Process.myPid());
        if (!died.await(60, TimeUnit.SECONDS)) throw new AssertionError("server death notification missing");
        if (server.isBinderAlive() || server.pingBinder()) throw new AssertionError("dead server remains live");
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            try {
                server.transact(3, data, reply, 0);
                throw new AssertionError("dead server accepted transaction");
            } catch (android.os.DeadObjectException expected) {
                Log.i(TAG, "ATTACH_SERVER_DEATH PASS pid=" + Process.myPid());
            }
        } finally { data.recycle(); reply.recycle(); }
    }

    private static void attach(IBinder server, Callback callback, boolean legacy,
            String packageName, int apiVersion) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(callback);
            if (legacy) {
                data.writeString(packageName);
            } else {
                Bundle args = new Bundle();
                args.putString("shizuku:attach-package-name", packageName);
                args.putInt("shizuku:attach-api-version", apiVersion);
                data.writeInt(1);
                args.writeToParcel(data, 0);
            }
            if (!server.transact(legacy ? 14 : 18, data, reply, 0)) {
                throw new AssertionError("attach transaction was not handled");
            }
            reply.readException();
        } finally { data.recycle(); reply.recycle(); }
    }

    private static void expectAttachRejected(IBinder server, Callback callback, boolean legacy,
            String packageName, int apiVersion) throws Exception {
        try {
            attach(server, callback, legacy, packageName, apiVersion);
            throw new AssertionError("conflicting or foreign attach was accepted");
        } catch (SecurityException expected) {
            Log.i(TAG, "ATTACH_REJECTED legacy=" + legacy + " package=" + packageName);
        }
    }

    private static void expectUnattached(IBinder server) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(new Binder());
            data.writeInt(IBinder.FIRST_CALL_TRANSACTION);
            data.writeInt(0);
            server.transact(1, data, reply, 0);
            try {
                reply.readException();
                throw new AssertionError("unattached process was accepted");
            } catch (SecurityException expected) {
                Log.i(TAG, "ATTACH_UNATTACHED_REJECTED pid=" + Process.myPid());
            }
        } finally { data.recycle(); reply.recycle(); }
    }

    private static void checkRemote(IBinder server, boolean legacy, boolean oneway,
            boolean missing, boolean extra) throws Exception {
        Target target = new Target();
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(target);
            data.writeInt(IBinder.FIRST_CALL_TRANSACTION);
            if (!legacy) data.writeInt(oneway ? IBinder.FLAG_ONEWAY : 0);
            data.writeString("opaque-payload");
            if (!missing) data.writeLong(123456789L);
            if (extra) data.writeInt(99);
            if (!server.transact(1, data, reply, legacy && oneway ? IBinder.FLAG_ONEWAY : 0)) {
                throw new AssertionError("transactRemote was not handled");
            }
            if (legacy && oneway) {
                if (target.called.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("unattributed legacy transaction reached the target");
                }
                return;
            }
            if (!oneway) {
                try {
                    reply.readException();
                    if (missing || extra) throw new AssertionError("invalid target payload accepted");
                    if (!"opaque-payload".equals(reply.readString()) || reply.readLong() != 123456789L) {
                        throw new AssertionError("reply payload changed");
                    }
                } catch (IllegalArgumentException expected) {
                    if (!missing && !extra) throw expected;
                }
            }
            if (!target.called.await(5, TimeUnit.SECONDS)) throw new AssertionError("target not called");
            if (target.callerUid != 2000 || (target.flags & ~0x12) != (oneway ? IBinder.FLAG_ONEWAY : 0)) {
                throw new AssertionError("forwarded identity or flags changed uid=" + target.callerUid
                        + " flags=" + target.flags + " expectedOneway=" + oneway);
            }
            Log.i(TAG, "REMOTE_BOUNDARY PASS legacy=" + legacy + " oneway=" + oneway
                    + " missing=" + missing + " extra=" + extra + " rawFlags=" + target.flags);
        } finally { data.recycle(); reply.recycle(); }
    }

    private static void checkTargetException(IBinder server, boolean legacy) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(new Binder() {
                @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                    throw new IllegalStateException("BOUNDARY_TARGET_EXCEPTION");
                }
            });
            data.writeInt(IBinder.FIRST_CALL_TRANSACTION);
            if (!legacy) data.writeInt(0);
            server.transact(1, data, reply, 0);
            try {
                reply.readException();
                throw new AssertionError("target exception was lost");
            } catch (IllegalStateException expected) {
                if (!"BOUNDARY_TARGET_EXCEPTION".equals(expected.getMessage())) throw expected;
            }
        } finally { data.recycle(); reply.recycle(); }
    }

    private static final class Callback extends Binder {
        final java.util.concurrent.BlockingQueue<Bundle> replies = new java.util.concurrent.LinkedBlockingQueue<>();
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            data.enforceInterface(APPLICATION);
            if (code != 2 || data.readInt() != 1) throw new IllegalArgumentException("invalid attach callback");
            replies.add(Bundle.CREATOR.createFromParcel(data));
            return true;
        }
        Bundle await() throws Exception {
            Bundle reply = replies.poll(5, TimeUnit.SECONDS);
            if (reply == null) throw new AssertionError("attach callback missing");
            return reply;
        }
    }

    private static final class Target extends Binder {
        final CountDownLatch called = new CountDownLatch(1);
        volatile int callerUid, flags;
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            this.callerUid = Binder.getCallingUid();
            this.flags = flags;
            called.countDown();
            String value = data.readString();
            if (!"opaque-payload".equals(value) || data.dataAvail() < Long.BYTES) {
                throw new IllegalArgumentException("missing target payload");
            }
            long number = data.readLong();
            if (number != 123456789L || data.dataAvail() != 0) throw new IllegalArgumentException("extra target payload");
            if ((flags & IBinder.FLAG_ONEWAY) == 0) {
                reply.writeNoException(); reply.writeString(value); reply.writeLong(number);
            }
            return true;
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
