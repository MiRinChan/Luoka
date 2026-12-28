package io.github.libreluoka.testclient;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import java.util.concurrent.TimeUnit;

/** Device fixture that writes 1 MiB through an inherited native stdout pipe. */
public final class StdoutFloodUserService extends Binder {
    private static final String DESCRIPTOR =
            "io.github.libreluoka.testclient.IStdoutFloodUserService";
    private static final int CODE_DESTROY = 16777115;

    public StdoutFloodUserService(Context context) {
        try {
            Process writer = new ProcessBuilder(
                    "/system/bin/head", "-c", "1048576", "/dev/zero")
                    .inheritIO()
                    .start();
            if (!writer.waitFor(15, TimeUnit.SECONDS)) {
                writer.destroyForcibly();
                throw new IllegalStateException("native stdout writer timed out");
            }
            if (writer.exitValue() != 0) {
                throw new IllegalStateException(
                        "native stdout writer exited " + writer.exitValue());
            }
            Log.i("LibreLuokaUserServiceProbe",
                    "USERSERVICE stdout_flood=pass bytes=1048576");
        } catch (Exception error) {
            throw new IllegalStateException("native stdout fixture failed", error);
        }
        attachInterface(null, DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == CODE_DESTROY) {
            data.enforceInterface(DESCRIPTOR);
            System.exit(0);
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }
}
