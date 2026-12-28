package io.github.libreluoka.server;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.io.IOException;
import java.io.OutputStream;

final class RishCallbackOutputStream extends OutputStream {
    static final int MAX_CHUNK = 8192;
    static final String CALLBACK_DESCRIPTOR = "io.github.libreluoka.rish.IStreamCallback";

    private final IBinder callback;
    private final int transaction;
    private boolean closed;

    RishCallbackOutputStream(IBinder callback, int transaction) {
        if (callback == null || !callback.isBinderAlive()) {
            throw new IllegalArgumentException("rish stream callback is not alive");
        }
        this.callback = callback;
        this.transaction = transaction;
    }

    @Override
    public synchronized void write(int value) throws IOException {
        byte[] single = {(byte) value};
        write(single, 0, 1);
    }

    @Override
    public synchronized void write(byte[] value, int offset, int length) throws IOException {
        if (value == null) throw new NullPointerException("value");
        if (offset < 0 || length < 0 || offset > value.length - length) {
            throw new IndexOutOfBoundsException();
        }
        if (closed) throw new IOException("rish stream callback is closed");
        int position = offset;
        int remaining = length;
        while (remaining > 0) {
            int count = Math.min(remaining, MAX_CHUNK);
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(CALLBACK_DESCRIPTOR);
                data.writeByteArray(value, position, count);
                if (!callback.transact(transaction, data, reply, 0)) {
                    throw new IOException("rish stream callback rejected transaction");
                }
                reply.readException();
            } catch (RemoteException | RuntimeException error) {
                throw new IOException("rish stream callback failed", error);
            } finally {
                data.recycle();
                reply.recycle();
            }
            position += count;
            remaining -= count;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(CALLBACK_DESCRIPTOR);
            if (!callback.transact(transaction + 2, data, reply, 0)) {
                throw new IOException("rish stream close callback rejected transaction");
            }
            reply.readException();
        } catch (RemoteException | RuntimeException error) {
            throw new IOException("rish stream close callback failed", error);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
