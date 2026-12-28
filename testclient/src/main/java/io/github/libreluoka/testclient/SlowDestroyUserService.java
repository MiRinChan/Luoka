package io.github.libreluoka.testclient;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

/** Device fixture proving that a normal remove lets the service finish cleanup. */
public final class SlowDestroyUserService extends Binder {
    private static final String DESCRIPTOR =
            "io.github.libreluoka.testclient.ISlowDestroyUserService";
    private static final int CODE_DESTROY = 16777115;

    public SlowDestroyUserService(Context context) {
        attachInterface(null, DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == CODE_DESTROY) {
            data.enforceInterface(DESCRIPTOR);
            new Thread(() -> {
                try {
                    Thread.sleep(3000);
                    Log.i("LibreLuokaUserServiceProbe",
                            "USERSERVICE slow_destroy_cleanup=complete");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                } finally {
                    System.exit(0);
                }
            }, "slow-destroy-cleanup").start();
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    /** Accepts destroy without exiting, as a service blocked on I/O would. */
    public static final class Stalled extends Binder {
        public Stalled(Context context) {
            attachInterface(null, DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != CODE_DESTROY) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            Log.i("LibreLuokaUserServiceProbe", "USERSERVICE stalled_destroy=received");
            return true;
        }
    }
}
