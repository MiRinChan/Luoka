package io.github.libreluoka.server;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class ProcessGroup {
    private static final String LAUNCHER_PATH =
            "/data/local/tmp/libreluoka_process_launcher";
    private static final String HEADER_PREFIX = "LIBRELUOKA_PROCESS_GROUP ";
    private static final int MAX_HEADER_BYTES = 96;

    private final Process process;
    private final int id;
    private final InputStream stdout;
    private final InputStream stderr;

    private ProcessGroup(Process process, int id, InputStream stdout, InputStream stderr) {
        this.process = process;
        this.id = id;
        this.stdout = stdout;
        this.stderr = stderr;
    }

    static ProcessGroup start(String[] command, String[] environment, String directory)
            throws IOException {
        return start(command, environment, directory, false, false, null);
    }

    static ProcessGroup startWithInheritedEnvironment(String[] command, String[] environment,
            String directory) throws IOException {
        return start(command, environment, directory, true, true, null);
    }

    static ProcessGroup startWithInheritedEnvironment(String[] command, String[] environment,
            String directory, Consumer<ProcessGroup> beforeStart) throws IOException {
        return start(command, environment, directory, true, true, beforeStart);
    }

    static ProcessGroup startPty(String[] command, String[] environment, String directory,
            String ptyPath, int ttyMask) throws IOException {
        if (ptyPath == null || ptyPath.isEmpty() || ttyMask < 1 || ttyMask > 7) {
            throw new IllegalArgumentException("valid PTY path and TTY mask are required");
        }
        return start(command, environment, directory, false, false, null, ptyPath, ttyMask);
    }

    private static ProcessGroup start(String[] command, String[] environment, String directory,
            boolean inheritEnvironment, boolean requireReady,
            Consumer<ProcessGroup> beforeStart) throws IOException {
        return start(command, environment, directory, inheritEnvironment, requireReady,
                beforeStart, null, 0);
    }

    private static ProcessGroup start(String[] command, String[] environment, String directory,
            boolean inheritEnvironment, boolean requireReady,
            Consumer<ProcessGroup> beforeStart, String ptyPath, int ttyMask) throws IOException {
        if (command == null || command.length == 0) {
            throw new IllegalArgumentException("command is empty");
        }
        ProcessBuilder builder = new ProcessBuilder(
                launcherCommand(LAUNCHER_PATH, command, ptyPath, ttyMask));
        if (environment != null) {
            Map<String, String> target = builder.environment();
            if (!inheritEnvironment) target.clear();
            for (String entry : environment) {
                if (entry == null) continue;
                int equals = entry.indexOf('=');
                if (equals > 0) target.put(entry.substring(0, equals), entry.substring(equals + 1));
            }
        }
        if (requireReady) builder.environment().put("LIBRELUOKA_REQUIRE_READY", "1");
        if (directory != null && !directory.isEmpty()) builder.directory(new File(directory));
        builder.redirectErrorStream(false);

        Process process = builder.start();
        BufferedInputStream stderr = new BufferedInputStream(process.getErrorStream());
        try {
            int group = parseProcessGroup(readHeader(stderr));
            ProcessGroup processGroup = new ProcessGroup(
                    process, group, process.getInputStream(), stderr);
            if (beforeStart != null) beforeStart.accept(processGroup);
            if (requireReady) {
                process.getOutputStream().write(1);
                process.getOutputStream().flush();
                process.getOutputStream().close();
            }
            return processGroup;
        } catch (IOException | RuntimeException error) {
            closeQuietly(stderr);
            closeQuietly(process.getInputStream());
            closeQuietly(process.getOutputStream());
            process.destroy();
            try {
                if (!ProcessCompat.waitFor(process, 1, TimeUnit.SECONDS)) {
                    ProcessCompat.destroyForcibly(process);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                ProcessCompat.destroyForcibly(process);
            }
            throw error;
        }
    }

    static String[] launcherCommand(String launcher, String[] command) {
        return launcherCommand(launcher, command, null, 0);
    }

    static String[] launcherCommand(String launcher, String[] command,
            String ptyPath, int ttyMask) {
        if (launcher == null || command == null || command.length == 0) {
            throw new IllegalArgumentException("launcher and command are required");
        }
        boolean pty = ptyPath != null;
        if (pty && (ptyPath.isEmpty() || ttyMask < 1 || ttyMask > 7)) {
            throw new IllegalArgumentException("invalid PTY launch options");
        }
        if (!pty && ttyMask != 0) throw new IllegalArgumentException("PTY path is required");
        int prefix = pty ? 3 : 1;
        String[] result = new String[command.length + prefix];
        result[0] = launcher;
        if (pty) {
            result[1] = "--pty=" + ptyPath;
            result[2] = "--tty-mask=" + ttyMask;
        }
        System.arraycopy(command, 0, result, prefix, command.length);
        return result;
    }

    static int parseProcessGroup(String header) {
        if (header == null || !header.endsWith("\n") || !header.startsWith(HEADER_PREFIX)) {
            throw new IllegalArgumentException("invalid process launcher header");
        }
        String value = header.substring(HEADER_PREFIX.length(), header.length() - 1);
        if (value.isEmpty()) throw new IllegalArgumentException("missing process group");
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) < '0' || value.charAt(index) > '9') {
                throw new IllegalArgumentException("invalid process group");
            }
        }
        try {
            int result = Integer.parseInt(value);
            if (result <= 0) throw new IllegalArgumentException("invalid process group");
            return result;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("invalid process group", error);
        }
    }

    Process process() {
        return process;
    }

    int id() {
        return id;
    }

    InputStream stderr() {
        return stderr;
    }

    void discardStderr() {
        drainAsync(stderr, "user-service-stderr-" + id);
    }

    void discardOutput() {
        drainAsync(stdout, "user-service-stdout-" + id);
        discardStderr();
    }

    static Thread drainAsync(InputStream input, String threadName) {
        if (input == null) throw new NullPointerException("input");
        Thread thread = new Thread(() -> {
            try {
                byte[] buffer = new byte[8192];
                while (input.read(buffer) != -1) {
                    // User Service process output is diagnostic-only and must
                    // never apply pipe backpressure to Binder lifecycle work.
                }
            } catch (IOException ignored) {
                // Process-group teardown closes the stream.
            } finally {
                closeQuietly(input);
            }
        }, threadName);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    void terminate() {
        if (!ProcessCompat.isAlive(process)) {
            closeQuietly(stdout);
            closeQuietly(stderr);
            return;
        }
        try {
            NativeLibrary.ensureLoaded();
            nativelyTerminateProcessGroup(id);
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            // The native monitor also owns teardown when it receives destroy().
        }
        process.destroy();
        try {
            if (!ProcessCompat.waitFor(process, 1, TimeUnit.SECONDS)) {
                try {
                    nativelyTerminateProcessGroup(id);
                } catch (RuntimeException | UnsatisfiedLinkError ignored) {
                }
                ProcessCompat.destroyForcibly(process);
                ProcessCompat.waitFor(process, 1, TimeUnit.SECONDS);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            try {
                nativelyTerminateProcessGroup(id);
            } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            }
            ProcessCompat.destroyForcibly(process);
        }
        closeQuietly(stdout);
        closeQuietly(stderr);
    }

    private static String readHeader(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        while (bytes.size() < MAX_HEADER_BYTES) {
            int value = input.read();
            if (value == -1) throw new IOException("process launcher exited before handshake");
            bytes.write(value);
            if (value == '\n') {
                return new String(bytes.toByteArray(), StandardCharsets.US_ASCII);
            }
        }
        throw new IOException("process launcher handshake is too long");
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (IOException ignored) {
        }
    }

    private static native void nativelyTerminateProcessGroup(int processGroup);
}
