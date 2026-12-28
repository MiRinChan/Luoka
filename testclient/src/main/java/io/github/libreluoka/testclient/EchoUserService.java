package io.github.libreluoka.testclient;

import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

public final class EchoUserService extends Binder {
    private static final String TAG = "EchoUserService";
    private static final String DESCRIPTOR =
            "io.github.libreluoka.testclient.ILevel1UserService";
    private static final int CODE_DESTROY = 16777115;
    static final int CODE_ECHO = 1;

    public EchoUserService() {
        attachInterface(null, DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == CODE_DESTROY) {
            data.enforceInterface(DESCRIPTOR);
            Log.i(TAG, "destroy received");
            new Thread(() -> System.exit(0), "echo-user-service-exit").start();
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
        return super.onTransact(code, data, reply, flags);
    }
}
