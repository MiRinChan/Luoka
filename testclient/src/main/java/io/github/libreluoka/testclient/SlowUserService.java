package io.github.libreluoka.testclient;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;

public final class SlowUserService extends Binder {
    private static final String DESCRIPTOR =
            "io.github.libreluoka.testclient.ISlowUserService";
    private static final int CODE_DESTROY = 16777115;

    public SlowUserService(Context context) {
        try {
            Thread.sleep(2500);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("slow startup interrupted", error);
        }
        attachInterface(null, DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == CODE_DESTROY) {
            data.enforceInterface(DESCRIPTOR);
            new Thread(() -> {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
                System.exit(0);
            }, "slow-user-service-exit").start();
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }
}
