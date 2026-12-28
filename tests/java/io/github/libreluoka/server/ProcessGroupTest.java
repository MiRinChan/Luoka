package io.github.libreluoka.server;

import java.util.Arrays;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class ProcessGroupTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        buildsLauncherArgvWithoutShellInterpolation();
        parsesOnlyExactPositiveProcessGroupHeaders();
        asynchronousDrainPreventsPipeBackpressure();
    }

    private static void buildsLauncherArgvWithoutShellInterpolation() {
        String[] command = {"printf", "%s", "a b;$(ignored)"};
        String[] launched = ProcessGroup.launcherCommand("/tmp/launcher", command);
        check(Arrays.equals(launched,
                        new String[]{"/tmp/launcher", "printf", "%s", "a b;$(ignored)"}),
                "launcher argv must preserve every caller argument exactly");
        check(command != launched, "launcher command must not alias caller storage");
        String[] pty = ProcessGroup.launcherCommand("/tmp/launcher", command,
                "/dev/pts/12", 7);
        check(Arrays.equals(pty, new String[]{"/tmp/launcher", "--pty=/dev/pts/12",
                        "--tty-mask=7", "printf", "%s", "a b;$(ignored)"}),
                "PTY launcher argv must preserve path, mask and command arguments");
        expectPtyRejected(() -> ProcessGroup.launcherCommand(
                "/tmp/launcher", command, null, 1));
        expectPtyRejected(() -> ProcessGroup.launcherCommand(
                "/tmp/launcher", command, "/dev/pts/1", 8));
    }

    private static void expectPtyRejected(Runnable call) {
        boolean rejected = false;
        try {
            call.run();
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "invalid PTY launcher options must be rejected");
    }

    private static void parsesOnlyExactPositiveProcessGroupHeaders() {
        check(ProcessGroup.parseProcessGroup("LIBRELUOKA_PROCESS_GROUP 123\n") == 123,
                "valid process group header");
        expectRejected("LIBRELUOKA_PROCESS_GROUP 0\n");
        expectRejected("LIBRELUOKA_PROCESS_GROUP -1\n");
        expectRejected("LIBRELUOKA_PROCESS_GROUP 123 trailing\n");
        expectRejected("attacker 123\n");
    }

    private static void asynchronousDrainPreventsPipeBackpressure() throws Exception {
        PipedInputStream input = new PipedInputStream(1024);
        PipedOutputStream output = new PipedOutputStream(input);
        Thread drain = ProcessGroup.drainAsync(input, "process-group-drain-test");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            byte[] bytes = new byte[1024 * 1024];
            try (PipedOutputStream sink = output) {
                sink.write(bytes);
            } catch (Exception error) {
                failure.set(error);
            }
        }, "process-group-writer-test");
        writer.start();
        writer.join(TimeUnit.SECONDS.toMillis(2));
        check(!writer.isAlive(), "1 MiB writer blocked behind an undrained pipe");
        check(failure.get() == null, "writer failed: " + failure.get());
        drain.join(TimeUnit.SECONDS.toMillis(2));
        check(!drain.isAlive(), "drain did not finish after EOF");
    }

    private static void expectRejected(String value) {
        boolean rejected = false;
        try {
            ProcessGroup.parseProcessGroup(value);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "invalid launcher header must be rejected: " + value);
    }
}
