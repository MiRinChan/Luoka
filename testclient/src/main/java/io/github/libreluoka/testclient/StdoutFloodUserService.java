package io.github.libreluoka.testclient;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/** Device fixture that writes 1 MiB through an inherited native stdout pipe. */
public final class StdoutFloodUserService extends Binder {
    private static final String DESCRIPTOR =
            "io.github.libreluoka.testclient.IStdoutFloodUserService";
    private static final int CODE_DESTROY = 16777115;

    public StdoutFloodUserService(Context context) {
        Process writer = null;
        try {
            writer = new ProcessBuilder(
                    "/system/bin/head", "-c", "1048576", "/dev/zero")
                    .redirectErrorStream(true)
                    .start();
            try (InputStream out = writer.getInputStream()) {
                byte[] buffer = new byte[16384];
                int read;
                while ((read = out.read(buffer)) != -1) {
                    System.out.write(buffer, 0, read);
                }
                System.out.flush();
            }
            if (!waitForExit(writer, 15, TimeUnit.SECONDS)) {
                writer.destroy();
                throw new IllegalStateException("native stdout writer timed out");
            }
            if (writer.exitValue() != 0) {
                throw new IllegalStateException(
                        "native stdout writer exited " + writer.exitValue());
            }
            Log.i("LibreLuokaUserServiceProbe",
                    "USERSERVICE stdout_flood=pass bytes=1048576");
        } catch (Exception error) {
            if (writer != null) writer.destroy();
            throw new IllegalStateException("native stdout fixture failed", error);
        }
        attachInterface(null, DESCRIPTOR);
    }

    private static boolean waitForExit(Process process, long timeout, TimeUnit unit)
            throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (true) {
            try {
                process.exitValue();
                return true;
            } catch (IllegalThreadStateException running) {
                if (System.nanoTime() >= deadline) return false;
                Thread.sleep(20L);
            }
        }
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
