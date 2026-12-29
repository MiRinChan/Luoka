package io.github.libreluoka.server;

import android.os.Binder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Parcelable;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * {@code moe.shizuku.server.IRemoteProcess} Binder backed by a {@link ProcessGroup}.
 * Pump threads relay data between the child streams and ParcelFileDescriptor pipes.
 */
final class RemoteProcessBinder extends Binder implements OwnedChildController.Child {
    private static final String RP_DESCRIPTOR = "moe.shizuku.server.IRemoteProcess";
    private static final int RP_GET_OUTPUT_STREAM = 1;
    private static final int RP_GET_INPUT_STREAM = 2;
    private static final int RP_GET_ERROR_STREAM = 3;
    private static final int RP_WAIT_FOR = 4;
    private static final int RP_EXIT_VALUE = 5;
    private static final int RP_DESTROY = 6;
    private static final int RP_ALIVE = 7;
    private static final int RP_WAIT_FOR_TIMEOUT = 8;

    private final OwnedChildController controller;
    private final Consumer<String> logger;
    private final Process process;
    private final ProcessGroup processGroup;
    private final int childPid;
    private final ProcessOutputPipe stdoutPipe;
    private final ProcessOutputPipe stderrPipe;
    private final AtomicBoolean endpointCleaned = new AtomicBoolean();
    private final AtomicBoolean processFinished = new AtomicBoolean();
    private final AtomicBoolean watching = new AtomicBoolean();

    private ParcelFileDescriptor stdinWritePfd;
    private InputStream stdinPipeInput;
    private OutputStream processStdin;
    private Thread stdinPump;

    RemoteProcessBinder(OwnedChildController controller, Consumer<String> logger,
            String[] cmd, String[] env, String dir) throws Exception {
        this.controller = controller;
        this.logger = logger;
        attachInterface(null, RP_DESCRIPTOR);
        ProcessGroup launched = null;
        try {
            launched = ProcessGroup.start(cmd, env, dir);
            processGroup = launched;
            process = launched.process();
            childPid = launched.id();
            stdoutPipe = new ProcessOutputPipe(process.getInputStream());
            stderrPipe = new ProcessOutputPipe(launched.stderr());

            ParcelFileDescriptor[] stdinPipe = ParcelFileDescriptor.createPipe();
            stdinWritePfd = stdinPipe[1];
            stdinPipeInput = new ParcelFileDescriptor.AutoCloseInputStream(stdinPipe[0]);
            processStdin = process.getOutputStream();
            stdinPump = startStdinPump(stdinPipeInput, processStdin, "stdin-pump-" + childPid);
        } catch (Exception | Error error) {
            if (launched != null) launched.terminate();
            closeConstructionState();
            throw error;
        }
    }

    private static final int MAX_CONCURRENT_WAIT_CALLS = 8;
    private static final java.util.concurrent.Semaphore WAIT_PERMITS =
            new java.util.concurrent.Semaphore(MAX_CONCURRENT_WAIT_CALLS);

    private void closeConstructionState() {
        closeQuietly(takeStdinDescriptor());
        closeQuietly(stdinPipeInput);
        closeQuietly(processStdin);
        awaitThread(stdinPump);
        closeQuietly(stdoutPipe);
        closeQuietly(stderrPipe);
    }

    int getChildPid() {
        return childPid;
    }

    void startWatching() {
        if (!watching.compareAndSet(false, true)) return;
        Thread watcher = new Thread(() -> {
            try {
                process.waitFor();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return;
            }
            finishProcess();
        }, "process-exit-" + childPid);
        watcher.setDaemon(true);
        watcher.start();
    }

    private Thread startStdinPump(InputStream input, OutputStream output, String name) {
        Thread thread = new Thread(() -> {
            try {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                    output.flush();
                }
            } catch (IOException ignored) {
                // Closing either endpoint is the normal pump shutdown path.
            } finally {
                closeQuietly(input);
                closeQuietly(output);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws android.os.RemoteException {
        if (code == RP_GET_OUTPUT_STREAM || code == RP_GET_INPUT_STREAM
                || code == RP_GET_ERROR_STREAM) {
            data.enforceInterface(RP_DESCRIPTOR);
            if (reply != null) writeStreamReply(reply, code);
            return true;
        }
        if (code == RP_WAIT_FOR) {
            data.enforceInterface(RP_DESCRIPTOR);
            if (!WAIT_PERMITS.tryAcquire()) {
                if (reply != null) {
                    reply.writeException(new IllegalStateException(
                            "too many concurrent remote process waitFor calls"));
                }
                return true;
            }
            try {
                int exitCode = process.waitFor();
                finishProcess();
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(exitCode);
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                if (reply == null) throw new IllegalStateException("waitFor interrupted", error);
                reply.writeException(new IllegalStateException("waitFor interrupted", error));
            } finally {
                WAIT_PERMITS.release();
            }
            return true;
        }
        if (code == RP_EXIT_VALUE) {
            data.enforceInterface(RP_DESCRIPTOR);
            try {
                int exitCode = process.exitValue();
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(exitCode);
                }
            } catch (IllegalThreadStateException error) {
                if (reply == null) throw error;
                reply.writeException(error);
            }
            return true;
        }
        if (code == RP_DESTROY) {
            data.enforceInterface(RP_DESCRIPTOR);
            if (!controller.destroyChild(this)) cleanup(true);
            if (reply != null) reply.writeNoException();
            return true;
        }
        if (code == RP_ALIVE) {
            data.enforceInterface(RP_DESCRIPTOR);
            if (reply != null) {
                reply.writeNoException();
                reply.writeInt(ProcessCompat.isAlive(process) ? 1 : 0);
            }
            return true;
        }
        if (code == RP_WAIT_FOR_TIMEOUT) {
            data.enforceInterface(RP_DESCRIPTOR);
            long timeout = data.readLong();
            String unitName = data.readString();
            if (!WAIT_PERMITS.tryAcquire()) {
                if (reply != null) {
                    reply.writeException(new IllegalStateException(
                            "too many concurrent remote process waitFor calls"));
                }
                return true;
            }
            try {
                TimeUnit unit = TimeUnit.valueOf(unitName);
                boolean exited = ProcessCompat.waitFor(process, timeout, unit);
                if (exited) finishProcess();
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(exited ? 1 : 0);
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                if (reply == null) {
                    throw new IllegalStateException("waitForTimeout interrupted", error);
                }
                reply.writeException(new IllegalStateException("waitForTimeout interrupted", error));
            } catch (IllegalArgumentException | NullPointerException error) {
                if (reply == null) throw error;
                reply.writeException(error);
            } finally {
                WAIT_PERMITS.release();
            }
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    private void writeStreamReply(Parcel reply, int code) {
        ParcelFileDescriptor descriptor = null;
        try {
            descriptor = code == RP_GET_OUTPUT_STREAM
                    ? takeStdinDescriptor()
                    : (code == RP_GET_INPUT_STREAM
                            ? stdoutPipe.open() : stderrPipe.open());
            reply.writeNoException();
            if (descriptor == null) {
                reply.writeInt(0);
                return;
            }
            reply.writeInt(1);
            descriptor.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
        } catch (Exception error) {
            reply.setDataSize(0);
            reply.setDataPosition(0);
            reply.writeException(error instanceof RuntimeException
                    ? (RuntimeException) error : new IllegalStateException(error));
        } finally {
            closeQuietly(descriptor);
        }
    }

    private synchronized ParcelFileDescriptor takeStdinDescriptor() {
        ParcelFileDescriptor descriptor = stdinWritePfd;
        stdinWritePfd = null;
        return descriptor;
    }

    private void finishProcess() {
        if (!processFinished.compareAndSet(false, true)) return;
        closeQuietly(takeStdinDescriptor());
        closeQuietly(stdinPipeInput);
        closeQuietly(processStdin);
        awaitThread(stdinPump);
        boolean removed = controller.processExited(this);
        if (logger != null) {
            logger.accept("remote process cleanup reason=natural pid=" + childPid
                    + " tracked=" + controller.size()
                    + " completed=" + controller.completedSize()
                    + " removed=" + removed);
        }
    }

    @Override
    public void signalTerminate() {
        processGroup.process().destroy();
    }

    @Override
    public void cleanup(boolean terminate) {
        if (!endpointCleaned.compareAndSet(false, true)) return;
        // Forced teardown intentionally closes the underlying ProcessGroup streams so
        // stdout/stderr pump threads abort promptly on revoke or explicit destroy.
        if (terminate) processGroup.terminate();
        closeQuietly(takeStdinDescriptor());
        closeQuietly(stdinPipeInput);
        closeQuietly(processStdin);
        awaitThread(stdinPump);
        closeQuietly(stdoutPipe);
        closeQuietly(stderrPipe);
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
