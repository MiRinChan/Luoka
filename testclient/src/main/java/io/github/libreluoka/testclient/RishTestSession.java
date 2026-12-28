package io.github.libreluoka.testclient;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class RishTestSession implements AutoCloseable {
    private static final String SERVICE_DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String STREAM_CALLBACK_DESCRIPTOR =
            "io.github.libreluoka.rish.IStreamCallback";
    private static final int CREATE = 113;
    private static final int WRITE_STDIN = 118;
    private static final int CLOSE_STDIN = 119;
    private static final int STREAM_TRANSPORT_MAGIC = 1280461139;
    private static final int STREAM_MAX_CHUNK = 8192;
    private static final int STREAM_STDOUT = IBinder.FIRST_CALL_TRANSACTION;
    private static final int STREAM_STDERR = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final int STREAM_STDOUT_CLOSE = IBinder.FIRST_CALL_TRANSACTION + 2;
    private static final int STREAM_STDERR_CLOSE = IBinder.FIRST_CALL_TRANSACTION + 3;

    final OutputStream stdin;
    final InputStream stdout;
    final InputStream stderr;
    private final StreamCallback callback;

    static RishTestSession create(IBinder server, int tty, String[] arguments,
            String[] environment) throws Exception {
        if (server == null) throw new IllegalArgumentException("missing server binder");
        StreamCallback callback = new StreamCallback((tty & 4) == 0);
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        boolean created = false;
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeByte((byte) tty);
            data.writeInt(STREAM_TRANSPORT_MAGIC);
            data.writeStrongBinder(callback);
            data.writeStringArray(arguments);
            data.writeStringArray(environment);
            data.writeString("/");
            if (!server.transact(CREATE, data, reply, 0)) {
                throw new RemoteException("rish create not handled");
            }
            reply.readException();
            created = true;
            return new RishTestSession(server, callback);
        } finally {
            data.recycle();
            reply.recycle();
            if (!created) callback.close();
        }
    }

    private RishTestSession(IBinder server, StreamCallback callback) {
        this.stdin = new BinderStdin(server);
        this.stdout = callback.stdout;
        this.stderr = callback.stderr;
        this.callback = callback;
    }

    @Override public void close() {
        closeQuietly(stdin);
        closeQuietly(callback);
    }

    private static final class BinderStdin extends OutputStream {
        private final IBinder server;
        private boolean closed;

        BinderStdin(IBinder server) {
            this.server = server;
        }

        @Override public synchronized void write(int value) throws IOException {
            byte[] single = {(byte) value};
            write(single, 0, 1);
        }

        @Override public synchronized void write(byte[] value, int offset, int length)
                throws IOException {
            if (value == null) throw new NullPointerException("value");
            if (offset < 0 || length < 0 || offset > value.length - length) {
                throw new IndexOutOfBoundsException();
            }
            if (closed) throw new IOException("rish stdin is closed");
            int position = offset;
            int remaining = length;
            while (remaining > 0) {
                int count = Math.min(remaining, STREAM_MAX_CHUNK);
                transactChunk(server, value, position, count);
                position += count;
                remaining -= count;
            }
        }

        @Override public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(SERVICE_DESCRIPTOR);
                if (!server.transact(CLOSE_STDIN, data, reply, 0)) {
                    throw new IOException("rish input close not handled");
                }
                reply.readException();
            } catch (RemoteException | RuntimeException error) {
                throw new IOException("rish input close failed", error);
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        private static void transactChunk(IBinder server, byte[] value, int offset, int count)
                throws IOException {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(SERVICE_DESCRIPTOR);
                data.writeByteArray(value, offset, count);
                if (!server.transact(WRITE_STDIN, data, reply, 0)) {
                    throw new IOException("rish input not handled");
                }
                reply.readException();
            } catch (RemoteException | RuntimeException error) {
                throw new IOException("rish input failed", error);
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
    }

    private static final class StreamCallback extends Binder implements AutoCloseable {
        final InputStream stdout;
        final InputStream stderr;
        private final OutputStream stdoutWriter;
        private final OutputStream stderrWriter;

        StreamCallback(boolean separateStderr) throws IOException {
            ParcelFileDescriptor[] stdoutPipe = ParcelFileDescriptor.createPipe();
            stdout = new ParcelFileDescriptor.AutoCloseInputStream(stdoutPipe[0]);
            stdoutWriter = new ParcelFileDescriptor.AutoCloseOutputStream(stdoutPipe[1]);
            if (separateStderr) {
                ParcelFileDescriptor[] stderrPipe = ParcelFileDescriptor.createPipe();
                stderr = new ParcelFileDescriptor.AutoCloseInputStream(stderrPipe[0]);
                stderrWriter = new ParcelFileDescriptor.AutoCloseOutputStream(stderrPipe[1]);
            } else {
                stderr = null;
                stderrWriter = null;
            }
            attachInterface(null, STREAM_CALLBACK_DESCRIPTOR);
        }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != STREAM_STDOUT && code != STREAM_STDERR
                    && code != STREAM_STDOUT_CLOSE && code != STREAM_STDERR_CLOSE) {
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(STREAM_CALLBACK_DESCRIPTOR);
            try {
                if (code == STREAM_STDOUT_CLOSE || code == STREAM_STDERR_CLOSE) {
                    if (data.dataAvail() != 0) {
                        throw new IllegalArgumentException("trailing rish stream close data");
                    }
                    closeQuietly(code == STREAM_STDOUT_CLOSE ? stdoutWriter : stderrWriter);
                } else {
                    byte[] value = data.createByteArray();
                    if (value == null || value.length == 0 || value.length > STREAM_MAX_CHUNK
                            || data.dataAvail() != 0) {
                        throw new IllegalArgumentException("invalid rish output chunk");
                    }
                    OutputStream output = code == STREAM_STDOUT ? stdoutWriter : stderrWriter;
                    if (output == null) throw new IllegalStateException("unexpected rish stderr");
                    synchronized (output) {
                        output.write(value);
                        output.flush();
                    }
                }
                if (reply != null) reply.writeNoException();
                return true;
            } catch (IOException error) {
                throw new RemoteException("rish test stream failed: " + error.getMessage());
            }
        }

        @Override public void close() {
            closeQuietly(stdoutWriter);
            closeQuietly(stderrWriter);
            closeQuietly(stdout);
            closeQuietly(stderr);
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try { closeable.close(); } catch (Exception ignored) {}
    }
}
