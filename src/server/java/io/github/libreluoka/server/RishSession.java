package io.github.libreluoka.server;

import android.os.ParcelFileDescriptor;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class RishSession implements OwnedChildController.Child {
    static final int EXIT_PENDING = Integer.MAX_VALUE;
    private static final int TTY_IN = 1;
    private static final int TTY_OUT = 2;
    private static final int TTY_ERR = 4;

    private final ProcessGroup processGroup;
    private final java.lang.Process process;
    private final RishPty pty;
    private final OutputStream clientInput;
    private final OutputStream clientOutput;
    private final OutputStream clientError;
    private final InputStream ptyInput;
    private final boolean terminalInput;
    private final AtomicBoolean cleaned = new AtomicBoolean();
    private final AtomicBoolean inputClosed = new AtomicBoolean();
    private final AtomicBoolean watching = new AtomicBoolean();
    private final AtomicBoolean terminationRequested = new AtomicBoolean();
    private final Consumer<RishSession> onExit;
    private volatile int exitCode = EXIT_PENDING;
    private Thread ptyPump;
    private Thread stdoutPump;
    private Thread stderrPump;
    private Thread watcher;

    static RishSession start(String[] command, String[] environment, String directory, int tty,
            OutputStream stdout, OutputStream stderr,
            Consumer<RishSession> onExit) throws IOException {
        if (tty < 0 || tty > 7 || stdout == null
                || ((tty & TTY_ERR) == 0 && stderr == null)) {
            closeQuietly(stdout);
            closeQuietly(stderr);
            throw new IllegalArgumentException("invalid rish streams or TTY mask");
        }
        RishPty pty = null;
        ProcessGroup group = null;
        InputStream ptyInput = null;
        OutputStream inputTarget = null;
        try {
            if (tty != 0) {
                pty = new RishPty();
                ptyInput = new ParcelFileDescriptor.AutoCloseInputStream(pty.duplicateMaster());
                inputTarget = new ParcelFileDescriptor.AutoCloseOutputStream(pty.duplicateMaster());
                group = ProcessGroup.startPty(command, environment, directory,
                        pty.slavePath(), tty);
            } else {
                group = ProcessGroup.start(command, environment, directory);
                inputTarget = group.process().getOutputStream();
            }
            RishSession session = new RishSession(group, pty, inputTarget, stdout, stderr,
                    ptyInput, (tty & TTY_IN) != 0, onExit);
            session.startThreads(tty);
            return session;
        } catch (IOException | RuntimeException error) {
            if (group != null) group.terminate();
            closeQuietly(ptyInput);
            closeQuietly(inputTarget);
            closeQuietly(pty);
            closeQuietly(stdout);
            closeQuietly(stderr);
            throw error;
        }
    }

    private RishSession(ProcessGroup processGroup, RishPty pty,
            OutputStream stdin, OutputStream stdout, OutputStream stderr,
            InputStream ptyInput, boolean terminalInput,
            Consumer<RishSession> onExit) {
        this.processGroup = processGroup;
        this.process = processGroup.process();
        this.pty = pty;
        this.clientInput = stdin;
        this.clientOutput = stdout;
        this.clientError = stderr;
        this.ptyInput = ptyInput;
        this.terminalInput = terminalInput;
        this.onExit = onExit;
    }

    private void startThreads(int tty) {
        if (tty != 0) {
            ptyPump = pump(ptyInput, clientOutput, false, false, true,
                    "rish-pty-" + processGroup.id());
        }
        if ((tty & TTY_OUT) == 0) {
            stdoutPump = pump(process.getInputStream(), clientOutput, false, false, false,
                    "rish-stdout-" + processGroup.id());
        }
        if ((tty & TTY_ERR) == 0) {
            stderrPump = pump(processGroup.stderr(), clientError, false, false, false,
                    "rish-stderr-" + processGroup.id());
        }
    }

    void startWatching() {
        if (!watching.compareAndSet(false, true)) return;
        watcher = new Thread(() -> {
            int result;
            try {
                result = process.waitFor();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                result = 128 + 15;
            }
            exitCode = result;
            cleanup(false);
            if (onExit != null) onExit.accept(this);
        }, "rish-exit-" + processGroup.id());
        watcher.setDaemon(true);
        watcher.start();
    }

    private Thread pump(InputStream input, OutputStream output, boolean closeOutputOnEof,
            boolean sendTerminalEof, boolean terminalReadErrorIsEof, String name) {
        Thread thread = new Thread(() -> {
            try {
                byte[] buffer = new byte[8192];
                int count;
                while (true) {
                    try {
                        count = input.read(buffer);
                    } catch (IOException error) {
                        if (terminalReadErrorIsEof) break;
                        throw error;
                    }
                    if (count == -1) break;
                    synchronized (output) {
                        output.write(buffer, 0, count);
                        output.flush();
                    }
                }
                if (sendTerminalEof) {
                    synchronized (output) {
                        output.write(4);
                        output.flush();
                    }
                }
                if (closeOutputOnEof) closeQuietly(output);
            } catch (IOException error) {
                if (!cleaned.get()) cleanup(true);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    int exitCode() { return exitCode; }
    boolean terminationRequested() { return terminationRequested.get(); }

    void writeInput(byte[] value) throws IOException {
        if (value == null || value.length == 0) {
            throw new IllegalArgumentException("empty rish input chunk");
        }
        if (cleaned.get() || inputClosed.get()) {
            throw new IOException("rish input is closed");
        }
        synchronized (clientInput) {
            if (cleaned.get() || inputClosed.get()) {
                throw new IOException("rish input is closed");
            }
            clientInput.write(value);
            clientInput.flush();
        }
    }

    void closeInput() throws IOException {
        if (!inputClosed.compareAndSet(false, true)) return;
        synchronized (clientInput) {
            if (terminalInput && !cleaned.get()) {
                clientInput.write(4);
                clientInput.flush();
            }
            clientInput.close();
        }
    }

    void resize(long packedSize) throws IOException {
        if (pty == null) return;
        if (cleaned.get()) throw new IOException("rish session already closed");
        pty.resize(packedSize);
    }

    @Override public void cleanup(boolean terminate) {
        if (!cleaned.compareAndSet(false, true)) return;
        boolean terminateRunningProcess = terminate && ProcessCompat.isAlive(process);
        if (terminateRunningProcess) {
            terminationRequested.set(true);
            processGroup.terminate();
        }
        inputClosed.set(true);
        closeQuietly(clientInput);
        await(stdoutPump);
        await(stderrPump);
        closeQuietly(ptyInput);
        closeQuietly(process.getInputStream());
        closeQuietly(processGroup.stderr());
        await(ptyPump);
        closeQuietly(clientOutput);
        closeQuietly(clientError);
        closeQuietly(pty);
    }

    private static void await(Thread thread) {
        if (thread == null || thread == Thread.currentThread()) return;
        try {
            thread.join(2000);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) return;
        try { closeable.close(); } catch (IOException ignored) {}
    }
}
