package io.github.libreluoka.identityfixture;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import moe.shizuku.api.BinderContainer;

/** Exercises manager transactions from a real application UID on an isolated device. */
public final class IdentityProvider extends ContentProvider {
    private volatile IBinder server;

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        int caller = Binder.getCallingUid();
        if (caller != 0 && caller != 2000) throw new SecurityException("shell only fixture");
        Bundle result = new Bundle();
        if ("sendBinder".equals(method)) {
            extras.setClassLoader(BinderContainer.class.getClassLoader());
            BinderContainer container = getBinderContainer(extras);
            server = container == null ? null : container.binder;
            result.putBoolean("received", server != null);
            return result;
        }
        if ("getBinder".equals(method)) {
            result.putParcelable("moe.shizuku.privileged.api.intent.extra.BINDER",
                    new BinderContainer(server));
            return result;
        }
        if ("installProbe".equals(method)) {
            long identity = Binder.clearCallingIdentity();
            try {
                java.io.File apk = new java.io.File(getContext().getCacheDir(), "install-test.apk");
                try (java.io.InputStream in = getContext().getAssets().open(
                        "upgrade".equals(arg) ? "upgrade-test.apk" : "install-test.apk");
                        java.io.OutputStream out = new java.io.FileOutputStream(apk)) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
                try {
                    result.putString("badVersion", install(server, apk, 2, apk.length(), false));
                    result.putString("badLength", install(server, apk, 1, apk.length() + 1, false));
                    result.putString("trailing", install(server, apk, 1, apk.length(), true));
                    result.putString("valid", install(server, apk, 1, apk.length(), false));
                } finally {
                    if (!apk.delete()) throw new IllegalStateException("fixture APK cleanup failed");
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
            return result;
        }
        if (!"probe".equals(method)) throw new IllegalArgumentException("unknown fixture method");
        IBinder current = server;
        if (current == null || !current.pingBinder()) throw new IllegalStateException("no live server");
        long identity = Binder.clearCallingIdentity();
        try {
            result.putInt("applicationUid", Process.myUid());
            result.putString("read", transact(current, 110));
            result.putString("write", transact(current, 107));
            result.putString("protocol", handshake(current, 1));
            result.putString("future", handshake(current, 2));
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
        return result;
    }

    private String transact(IBinder target, int code) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService");
            if (code == 107) {
                data.writeInt(Process.myUid());
                data.writeInt(14);
                // A positive control must not force-stop its own Provider.
                data.writeInt(2);
            }
            if (!target.transact(code, data, reply, 0)) return "unhandled";
            reply.readException();
            return "accepted";
        } catch (SecurityException expected) {
            return "denied";
        } catch (Exception error) {
            return "error:" + error.getClass().getSimpleName();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private String install(IBinder target, java.io.File apk, int version, long size,
            boolean trailing) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try (android.os.ParcelFileDescriptor fd = android.os.ParcelFileDescriptor.open(
                apk, android.os.ParcelFileDescriptor.MODE_READ_ONLY)) {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService");
            data.writeString(null);
            data.writeInt(version);
            fd.writeToParcel(data, 0);
            data.writeLong(size);
            if (trailing) data.writeInt(42);
            if (!target.transact(108, data, reply, 0)) return "unhandled";
            reply.readException();
            int exit = reply.readInt();
            return "exit:" + exit + ":" + reply.readString();
        } catch (IllegalArgumentException | android.os.BadParcelableException expected) {
            return "rejected";
        } catch (Exception e) {
            return "error:" + e.getClass().getSimpleName();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private String handshake(IBinder target, int version) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService");
            data.writeInt(version);
            if (!target.transact(112, data, reply, 0)) return "unhandled";
            reply.readException();
            if (!"libreluoka.manager".equals(reply.readString())
                    || reply.readInt() != 1 || reply.readInt() != 7
                    || reply.dataAvail() != 0) return "malformed";
            return "accepted";
        } catch (SecurityException expected) {
            return "denied";
        } catch (IllegalArgumentException expected) {
            return "unsupported";
        } catch (Exception error) {
            return "error:" + error.getClass().getSimpleName();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static final class Api33 {
        static BinderContainer getBinderContainer(Bundle extras) {
            return extras.getParcelable(
                    "moe.shizuku.privileged.api.intent.extra.BINDER", BinderContainer.class);
        }
    }

    @SuppressWarnings("deprecation")
    private static BinderContainer getBinderContainer(Bundle extras) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            return Api33.getBinderContainer(extras);
        }
        return extras.getParcelable("moe.shizuku.privileged.api.intent.extra.BINDER");
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
