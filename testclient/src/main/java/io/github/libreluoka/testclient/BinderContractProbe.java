package io.github.libreluoka.testclient;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.content.pm.PackageManager;
import android.util.Log;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

final class BinderContractProbe {
    private static final String TAG = "LibreLuokaClient";
    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";

    static void runDeniedAttach(String label) {
        try {
            IBinder server = Shizuku.getBinder();
            if (server == null || !server.pingBinder()) throw new AssertionError("no live Binder");
            int version = Shizuku.getVersion();
            int serverUid = Shizuku.getUid();
            if (version <= 0 || serverUid < 0) throw new AssertionError("invalid server identity");
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_DENIED) {
                throw new AssertionError("privilege was granted");
            }
            EchoBinder target = new EchoBinder();
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeString("denied-payload");
                try {
                    new ShizukuBinderWrapper(target).transact(IBinder.FIRST_CALL_TRANSACTION,
                            data, reply, 0);
                    reply.readException();
                    throw new AssertionError("privileged transaction was accepted");
                } catch (SecurityException expected) {
                    if (target.called) throw new AssertionError("denied target executed");
                }
            } finally { data.recycle(); reply.recycle(); }
            Log.i(TAG, "PROVIDER_ATTACH " + label + " PASS version=" + version
                    + " serverUid=" + serverUid + " clientUid=" + android.os.Process.myUid()
                    + " targetExecuted=false");
        } catch (Throwable error) {
            Log.e(TAG, "PROVIDER_ATTACH " + label + " FAIL", error);
        }
    }

    static void run() {
        IBinder server = Shizuku.getBinder();
        if (server == null) {
            Log.e(TAG, "BINDER_CONTRACT FAIL reason=no_binder");
            return;
        }
        try {
            EchoBinder target = new EchoBinder();
            IBinder wrapper = new ShizukuBinderWrapper(target);
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeString("echo-payload");
                wrapper.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0);
                reply.readException();
                String echoed = reply.readString();
                if (!"echo-payload".equals(echoed)) throw new AssertionError(echoed);
                Log.i(TAG, "REMOTE payload=" + echoed + " caller=" + target.callerUid);
            } finally { data.recycle(); reply.recycle(); }

            expectRejected(server, null, "missing_target");
            expectRejected(server, server, "internal_target");
            expectMissingRemoteHeader(server, false);
            expectMissingRemoteHeader(server, true);
            expectManagerRejected(server);
            Log.i(TAG, "BINDER_CONTRACT PASS");
        } catch (Throwable error) {
            Log.e(TAG, "BINDER_CONTRACT FAIL reason="
                    + error.getClass().getSimpleName(), error);
        }
    }

    private static void expectRejected(IBinder server, IBinder target, String label) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(target);
            if (target != null) {
                data.writeInt(IBinder.FIRST_CALL_TRANSACTION);
                data.writeInt(0);
            }
            boolean handled = server.transact(1, data, reply, 0);
            if (!handled) {
                Log.i(TAG, "REMOTE_NEGATIVE " + label + "=rejected");
                return;
            }
            reply.readException();
            throw new AssertionError(label + " accepted");
        } catch (SecurityException | IllegalArgumentException expected) {
            Log.i(TAG, "REMOTE_NEGATIVE " + label + "=rejected");
        } finally { data.recycle(); reply.recycle(); }
    }

    private static void expectManagerRejected(IBinder server) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(0);
            server.transact(103, data, reply, 0);
            reply.readException();
            throw new AssertionError("transaction 103 accepted");
        } catch (SecurityException expected) {
            Log.i(TAG, "MANAGER_NEGATIVE code103=rejected");
        } finally { data.recycle(); reply.recycle(); }
    }

    private static void expectMissingRemoteHeader(IBinder server, boolean includeCode) throws Exception {
        java.util.concurrent.atomic.AtomicBoolean executed = new java.util.concurrent.atomic.AtomicBoolean();
        Binder target = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                executed.set(true);
                reply.writeNoException();
                return true;
            }
        };
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(target);
            if (includeCode) data.writeInt(IBinder.FIRST_CALL_TRANSACTION);
            try {
                boolean handled = server.transact(1, data, reply, 0);
                if (handled) {
                    reply.readException();
                    throw new AssertionError("missing remote header accepted");
                }
            } catch (IllegalArgumentException expected) {
                // The server rejects the incomplete header before forwarding.
            }
            if (executed.get()) throw new AssertionError("malformed request executed its target");
            Log.i(TAG, "REMOTE_MISSING_HEADER rejected includeCode=" + includeCode);
        } finally { data.recycle(); reply.recycle(); }
    }

    private static final class EchoBinder extends Binder {
        int callerUid;
        volatile boolean called;
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags);
            called = true;
            callerUid = Binder.getCallingUid();
            String payload = data.readString();
            reply.writeNoException();
            reply.writeString(payload);
            return true;
        }
    }
}
