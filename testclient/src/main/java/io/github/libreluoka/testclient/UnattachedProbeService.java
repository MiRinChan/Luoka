package io.github.libreluoka.testclient;

public final class UnattachedProbeService extends android.app.Service {
    @Override public int onStartCommand(android.content.Intent intent, int flags, int startId) {
        android.os.IBinder server = intent.getExtras().getBinder("server");
        android.os.Parcel data = android.os.Parcel.obtain();
        android.os.Parcel reply = android.os.Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService");
            data.writeStrongBinder(new android.os.Binder());
            data.writeInt(android.os.IBinder.FIRST_CALL_TRANSACTION);
            data.writeInt(0);
            server.transact(1, data, reply, 0);
            reply.readException();
            android.util.Log.e("LibreLuokaClient", "UNATTACHED_REMOTE accepted");
        } catch (SecurityException expected) {
            android.util.Log.i("LibreLuokaClient",
                    "UNATTACHED_REMOTE rejected=SecurityException");
        } catch (Exception error) {
            android.util.Log.e("LibreLuokaClient", "UNATTACHED_REMOTE error", error);
        } finally {
            data.recycle(); reply.recycle(); stopSelf();
        }
        return START_NOT_STICKY;
    }
    @Override public android.os.IBinder onBind(android.content.Intent intent) { return null; }
}
