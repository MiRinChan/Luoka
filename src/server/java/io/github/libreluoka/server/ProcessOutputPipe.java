package io.github.libreluoka.server;

import android.os.ParcelFileDescriptor;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class ProcessOutputPipe implements Closeable {
    private final InputStream source;
    private ParcelFileDescriptor readSide;
    private ParcelFileDescriptor writeSide;
    private Thread relay;
    private boolean closed;

    ProcessOutputPipe(InputStream source) {
        if (source == null) throw new NullPointerException("source");
        this.source = source;
    }

    synchronized ParcelFileDescriptor open() throws IOException {
        if (closed) throw new IOException("output endpoint is closed");
        if (readSide == null) {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            readSide = pipe[0];
            writeSide = pipe[1];
            relay = new Thread(this::transfer, "remote-output-pipe");
            relay.setDaemon(true);
            relay.start();
        }
        return ParcelFileDescriptor.dup(readSide.getFileDescriptor());
    }

    private void transfer() {
        ParcelFileDescriptor output;
        synchronized (this) {
            output = writeSide;
        }
        try (InputStream input = source;
                OutputStream sink = new ParcelFileDescriptor.AutoCloseOutputStream(output)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                sink.write(buffer, 0, count);
                sink.flush();
            }
        } catch (IOException ignored) {
            // Client close and endpoint teardown are normal relay exits.
        } finally {
            synchronized (this) {
                writeSide = null;
            }
        }
    }

    @Override
    public void close() {
        Thread active;
        synchronized (this) {
            if (closed) return;
            closed = true;
            closeQuietly(readSide);
            readSide = null;
            closeQuietly(writeSide);
            writeSide = null;
            closeQuietly(source);
            active = relay;
        }
        awaitThread(active);
    }

    private static void awaitThread(Thread thread) {
        if (thread == null || thread == Thread.currentThread()) return;
        try {
            thread.join(2000);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }
}
